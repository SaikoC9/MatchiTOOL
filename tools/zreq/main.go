// zreq: a small HTTP client for the router's goform API (ZTE style), written for MatchiTOOL.
//
//	zreq [-ip 192.168.0.1] -params 'cmd=LD&multi_data=1'                  GET  /goform/goform_get_cmd_process
//	zreq [-ip 192.168.0.1] -body 'goformId=X&isTest=false'                POST /goform/goform_set_cmd_process
//
// Add -pwd / -pwd-file / env ZREQ_PWD to sign in first (goformId=LOGIN), then send the request with the session cookie.
// The password goes as SHA256(SHA256(pw)+LD) when the router gives an LD challenge (the F50), else as base64 (-enc auto).
//
// This is NOT a copy of the UFI-TOOLS binary and does not promise byte-identical output. It keeps the flag names
// (-ip -method -params -body -pwd -json) and the usual calls. Differences, on purpose:
//   - there is no built-in default password: without a password it sends the request unauthenticated;
//   - only a private, loopback or link-local IPv4 address is accepted as the router, so a plugin cannot aim it elsewhere;
//   - the password can come from a file or ZREQ_PWD, so it need not appear in the process list;
//   - a wrong password is tried once and never retried (routers lock the login after a few failures);
//   - -v prints only method, path and status: never a query, body, password or cookie.
//
// It speaks HTTP/1.1 itself (plain HTTP, one request per connection) instead of using net/http, which linked about 4 MB of TLS and
// HTTP/2 code that a request to a private address never uses.
// Source is in this repository, stdlib only, built by .github/workflows/build-zreq.yml.
package main

import (
	"bufio"
	"bytes"
	"compress/gzip"
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"flag"
	"fmt"
	"io"
	"net"
	"net/url"
	"os"
	"strconv"
	"strings"
	"time"
)

const (
	exitOK      = 0 // request done, HTTP 2xx (and valid JSON when -json was given)
	exitUsage   = 1 // bad flags or arguments
	exitNet     = 2 // could not reach the router or read the reply
	exitLogin   = 3 // the router refused the sign-in
	exitHTTP    = 4 // the router answered with a status other than 2xx
	exitNotJSON = 5 // -json was given and the reply is not JSON

	methodGet  = "GET"
	methodPost = "POST"

	getPath = "/goform/goform_get_cmd_process"
	setPath = "/goform/goform_set_cmd_process"
	maxBody = 4 << 20
	version = "zreq 1.2 (MatchiTOOL)"
)

type exitErr struct {
	code int
	msg  string
}

type options struct {
	ip, method, params, body string
	pwd, pwdFile, enc        string
	cookie, path             string
	asJSON, verbose          bool
	timeout                  time.Duration
}

// header holds reply headers by lower-case name.
type header map[string][]string

type reply struct {
	status int
	header header
	body   []byte
}

func main() { os.Exit(run(os.Args[1:], os.Stdout, os.Stderr)) }

func run(args []string, stdout, stderr io.Writer) int {
	e := execute(args, stdout, stderr)
	if e == nil {
		return exitOK
	}
	if e.msg != "" {
		fmt.Fprintln(stderr, "zreq:", e.msg)
	}
	return e.code
}

func execute(args []string, stdout, stderr io.Writer) *exitErr {
	fs := flag.NewFlagSet("zreq", flag.ContinueOnError)
	fs.SetOutput(stderr)
	var o options
	fs.StringVar(&o.ip, "ip", "192.168.0.1", "router address: IPv4, optionally with :port (private/loopback only); without a port it tries 8080, then 80")
	fs.StringVar(&o.method, "method", "", "GET or POST (default: POST when -body is given, otherwise GET)")
	fs.StringVar(&o.params, "params", "", "GET query, e.g. cmd=LD&multi_data=1 (isTest=false is added when missing)")
	fs.StringVar(&o.body, "body", "", "POST body, e.g. goformId=SET_X&isTest=false")
	fs.StringVar(&o.pwd, "pwd", "", "router password (visible in the process list; prefer -pwd-file or env ZREQ_PWD)")
	fs.StringVar(&o.pwdFile, "pwd-file", "", "read the router password from this file (trailing newline removed)")
	fs.StringVar(&o.enc, "enc", "auto", "how the password is sent: auto (ask the router for its LD challenge: SHA256(SHA256(pw)+LD) when it gives one, else base64), ld (challenge only), b64 (base64 of the password) or raw (exactly as given)")
	fs.StringVar(&o.cookie, "cookie", "", "session cookie to send, e.g. zsid=abc (or env ZREQ_COOKIE); replaced by the cookie from -pwd sign-in")
	fs.StringVar(&o.path, "path", "", "override the endpoint path (default: the get or set goform path)")
	fs.BoolVar(&o.asJSON, "json", false, "print the reply as indented JSON (exit 5 if it is not JSON)")
	fs.BoolVar(&o.verbose, "v", false, "print method, path and status to stderr (never query, body, password or cookie)")
	secs := fs.Int("t", 10, "timeout in seconds for each request")
	showVersion := fs.Bool("version", false, "print the version and exit")
	fs.Usage = func() {
		fmt.Fprintln(stderr, "Usage: zreq [flags]\n\nSends one request to the router's goform API and prints the reply.\n\nFlags:")
		fs.PrintDefaults()
		fmt.Fprintln(stderr, "\nExit codes: 0 ok, 1 usage, 2 network, 3 sign-in refused, 4 HTTP status not 2xx, 5 reply not JSON (-json).")
	}
	if err := fs.Parse(args); err != nil {
		if errors.Is(err, flag.ErrHelp) {
			return &exitErr{code: exitOK}
		}
		return &exitErr{code: exitUsage}
	}
	if *showVersion {
		fmt.Fprintln(stdout, version)
		return nil
	}
	if fs.NArg() > 0 {
		return &exitErr{code: exitUsage, msg: "unexpected argument: " + fs.Arg(0)}
	}
	if *secs < 1 || *secs > 120 {
		return &exitErr{code: exitUsage, msg: "-t must be 1 to 120 seconds"}
	}
	o.timeout = time.Duration(*secs) * time.Second

	base, bad := baseURL(o.ip)
	if bad != nil {
		return bad
	}
	if _, _, err := net.SplitHostPort(o.ip); err != nil {
		base = pickPort(o.ip, defaultPorts, 3*time.Second) // no port given: use the one the router answers on (the F50: 8080)
	}
	method := strings.ToUpper(strings.TrimSpace(o.method))
	if method == "" {
		if o.body != "" {
			method = methodPost
		} else {
			method = methodGet
		}
	}
	if method != methodGet && method != methodPost {
		return &exitErr{code: exitUsage, msg: "-method must be GET or POST"}
	}
	if method == methodGet && o.body != "" {
		return &exitErr{code: exitUsage, msg: "-body needs -method POST (use -params for GET)"}
	}
	if method == methodPost && o.body == "" {
		return &exitErr{code: exitUsage, msg: "POST needs -body"}
	}
	path := getPath
	if method == methodPost {
		path = setPath
	}
	if o.path != "" {
		p, ok := safePath(o.path)
		if !ok {
			return &exitErr{code: exitUsage, msg: "-path is not a plain path on the router"}
		}
		path = p
	}
	query := ""
	if method == methodGet {
		q, err := getQuery(o.params)
		if err != nil {
			return &exitErr{code: exitUsage, msg: err.Error()}
		}
		query = q
	}
	pwd, err := resolvePwd(o.pwd, o.pwdFile, os.Getenv)
	if err != nil {
		return &exitErr{code: exitUsage, msg: "cannot read password file: " + cleanErr(err).Error()}
	}
	switch o.enc {
	case "auto", "ld", "b64", "raw":
	default:
		return &exitErr{code: exitUsage, msg: "-enc must be auto, ld, b64 or raw"}
	}
	cookie := o.cookie
	if cookie == "" {
		cookie = os.Getenv("ZREQ_COOKIE")
	}
	if strings.ContainsAny(cookie, "\r\n") {
		return &exitErr{code: exitUsage, msg: "cookie must not contain line breaks"}
	}

	logf := func(format string, a ...any) {
		if o.verbose {
			fmt.Fprintf(stderr, format+"\n", a...)
		}
	}
	cl := newClient(o.timeout)

	if pwd != "" {
		c, e := login(cl, base, pwd, o.enc)
		if e != nil {
			return e
		}
		logf("sign-in ok")
		if c != "" {
			cookie = c
		}
	}

	logf("> %s %s", method, path)
	rp, err := doRequest(cl, method, base, path, query, o.body, cookie)
	if err != nil {
		return &exitErr{code: exitNet, msg: "request failed: " + cleanErr(err).Error()}
	}
	logf("< %d", rp.status)

	notJSON := false
	if o.asJSON {
		var buf bytes.Buffer
		if json.Indent(&buf, bytes.TrimSpace(rp.body), "", "  ") != nil {
			notJSON = true
			stdout.Write(rp.body)
		} else {
			buf.WriteByte('\n')
			stdout.Write(buf.Bytes())
		}
	} else {
		stdout.Write(rp.body)
	}
	if rp.status < 200 || rp.status > 299 {
		return &exitErr{code: exitHTTP, msg: fmt.Sprintf("HTTP %d", rp.status)}
	}
	if notJSON {
		return &exitErr{code: exitNotJSON, msg: "reply is not JSON"}
	}
	return nil
}

// baseURL checks the router address and returns "http://<address>". Only IPv4 addresses that are private,
// loopback or link-local are accepted, with an optional :port.
func baseURL(addr string) (string, *exitErr) {
	host := addr
	if h, p, err := net.SplitHostPort(addr); err == nil {
		n, perr := strconv.Atoi(p)
		if perr != nil || n < 1 || n > 65535 {
			return "", &exitErr{code: exitUsage, msg: "invalid port in -ip"}
		}
		host = h
	}
	ip := net.ParseIP(host)
	if ip == nil || ip.To4() == nil {
		return "", &exitErr{code: exitUsage, msg: "-ip must be an IPv4 address such as 192.168.0.1"}
	}
	if !(ip.IsPrivate() || ip.IsLoopback() || ip.IsLinkLocalUnicast()) {
		return "", &exitErr{code: exitUsage, msg: "-ip must be a private, loopback or link-local address"}
	}
	return "http://" + addr, nil
}

// defaultPorts are tried in this order when -ip has no port. The F50 web server is on 8080 and refuses 80.
var defaultPorts = []string{"8080", "80"}

// pickPort returns the base URL for ip on the first port that answers HTTP (any status). When none answers it returns the
// plain address (port 80), so the request then fails with the usual network error.
func pickPort(ip string, ports []string, timeout time.Duration) string {
	c := newClient(timeout)
	for _, p := range ports {
		b := "http://" + ip + ":" + p
		if _, err := doRequest(c, methodGet, b, getPath, "isTest=false&cmd=LD", "", ""); err == nil {
			return b
		}
	}
	return "http://" + ip
}

// safePath accepts a plain path: one leading slash, 1 to 200 of [A-Za-z0-9._/-] after it, no "..", no "//".
func safePath(p string) (string, bool) {
	if len(p) < 2 || len(p) > 201 || p[0] != '/' {
		return "", false
	}
	for i := 1; i < len(p); i++ {
		c := p[i]
		if !(c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9' || c == '.' || c == '_' || c == '/' || c == '-') {
			return "", false
		}
	}
	if strings.Contains(p, "..") || strings.Contains(p, "//") {
		return "", false
	}
	return p, true
}

// getQuery returns the GET query. The router's get endpoint expects isTest=false, so it is put in front when the
// caller did not name isTest. The rest is sent exactly as given.
func getQuery(params string) (string, error) {
	params = strings.TrimPrefix(strings.TrimSpace(params), "?")
	vals, err := url.ParseQuery(params)
	if err != nil {
		return "", errors.New("-params is not a valid query string")
	}
	if _, ok := vals["isTest"]; ok {
		return params, nil
	}
	if params == "" {
		return "isTest=false", nil
	}
	return "isTest=false&" + params, nil
}

// sha256Upper is SHA-256 of s as upper-case hex (the form the router's login uses).
func sha256Upper(s string) string {
	h := sha256.Sum256([]byte(s))
	return strings.ToUpper(hex.EncodeToString(h[:]))
}

// ldSecret is the newer-firmware login value: SHA256(SHA256(password) + LD), upper-case hex both times.
func ldSecret(pwd, ld string) string { return sha256Upper(sha256Upper(pwd) + ld) }

// fetchLD asks the router for its login challenge (GET cmd=LD). It returns "" when the router answers without one (older
// firmware). A network error or an HTTP 5xx is an error, NOT "older firmware", so the weak base64 form is never posted
// because of a transient failure.
func fetchLD(c *client, base string) (string, *exitErr) {
	rp, err := doRequest(c, methodGet, base, getPath, "isTest=false&cmd=LD", "", "")
	if err != nil {
		return "", &exitErr{code: exitNet, msg: "sign-in challenge request failed: " + cleanErr(err).Error()}
	}
	if rp.status >= 500 {
		return "", &exitErr{code: exitNet, msg: fmt.Sprintf("router error HTTP %d on the sign-in challenge", rp.status)}
	}
	var m map[string]any
	if json.Unmarshal(rp.body, &m) != nil {
		return "", nil
	}
	if v, ok := m["LD"].(string); ok {
		return v, nil
	}
	return "", nil
}

// encodePwd turns the password into what the login form field carries (b64 and raw only; ld needs the router, see login).
func encodePwd(enc, pwd string) (string, error) {
	switch enc {
	case "b64":
		return base64.StdEncoding.EncodeToString([]byte(pwd)), nil
	case "raw":
		return pwd, nil
	}
	return "", errors.New("-enc must be auto, ld, b64 or raw")
}

// resolvePwd: -pwd, then -pwd-file, then env ZREQ_PWD. Empty means "do not sign in".
func resolvePwd(flagVal, file string, getenv func(string) string) (string, error) {
	if flagVal != "" {
		return flagVal, nil
	}
	if file != "" {
		b, err := os.ReadFile(file)
		if err != nil {
			return "", err
		}
		return strings.TrimRight(string(b), "\r\n"), nil
	}
	return getenv("ZREQ_PWD"), nil
}

// client sends plain HTTP/1.1 requests to the router: one connection per request, no redirects, no proxy, no TLS.
type client struct{ timeout time.Duration }

func newClient(timeout time.Duration) *client { return &client{timeout: timeout} }

// cleanErr drops the URL from an error (a GET query can hold private values). The errors of this client never carry one; this also
// covers a *url.Error from anywhere else.
func cleanErr(err error) error {
	var ue *url.Error
	if errors.As(err, &ue) {
		return ue.Err
	}
	return err
}

const maxHead = 64 << 10 // the status line and all headers together

// plain reports whether s holds only printable ASCII without spaces: safe in a request line.
func plain(s string) bool {
	for i := 0; i < len(s); i++ {
		if s[i] <= ' ' || s[i] >= 0x7f {
			return false
		}
	}
	return true
}

func doRequest(c *client, method, base, path, query, body, cookie string) (*reply, error) {
	target := path
	if query != "" {
		target += "?" + query
	}
	if !plain(target) || strings.ContainsAny(cookie, "\r\n") {
		return nil, errors.New("invalid request")
	}
	hostport := strings.TrimPrefix(base, "http://")
	dial := hostport
	if _, _, err := net.SplitHostPort(hostport); err != nil {
		dial = net.JoinHostPort(hostport, "80")
	}
	conn, err := net.DialTimeout("tcp", dial, c.timeout)
	if err != nil {
		return nil, err
	}
	defer conn.Close()
	conn.SetDeadline(time.Now().Add(c.timeout)) // one limit for the whole exchange, like http.Client.Timeout

	var req bytes.Buffer
	req.WriteString(method + " " + target + " HTTP/1.1\r\n")
	req.WriteString("Host: " + hostport + "\r\n")
	req.WriteString("User-Agent: zreq/1.0\r\n")
	req.WriteString("Accept: application/json, text/javascript, */*; q=0.01\r\n")
	req.WriteString("Accept-Encoding: gzip\r\n")
	req.WriteString("X-Requested-With: XMLHttpRequest\r\n")
	req.WriteString("Origin: " + base + "\r\n")
	req.WriteString("Referer: " + base + "/index.html\r\n")
	if method == methodPost {
		req.WriteString("Content-Type: application/x-www-form-urlencoded; charset=UTF-8\r\n")
		req.WriteString("Content-Length: " + strconv.Itoa(len(body)) + "\r\n")
	}
	if cookie != "" {
		req.WriteString("Cookie: " + cookie + "\r\n")
	}
	req.WriteString("Connection: close\r\n\r\n")
	if method == methodPost {
		req.WriteString(body)
	}
	if _, err := conn.Write(req.Bytes()); err != nil {
		return nil, err
	}
	return readReply(bufio.NewReaderSize(conn, 16<<10))
}

var errTooBig = errors.New("reply is larger than 4 MiB")

// readLine returns one line without its line break. A line that does not fit the reader's buffer is an error.
func readLine(br *bufio.Reader) (string, error) {
	b, err := br.ReadSlice('\n')
	if err != nil {
		if err == bufio.ErrBufferFull {
			return "", errors.New("reply header line too long")
		}
		return "", err
	}
	return strings.TrimRight(string(b), "\r\n"), nil
}

func hasToken(vals []string, tok string) bool {
	for _, v := range vals {
		if strings.Contains(strings.ToLower(v), tok) {
			return true
		}
	}
	return false
}

// readReply reads one HTTP/1.1 reply: status line, headers, then the body by chunks, by Content-Length, or until the router closes.
func readReply(br *bufio.Reader) (*reply, error) {
	var status int
	var h header
	for { // an interim 1xx reply (not 101) is skipped
		line, err := readLine(br)
		if err != nil {
			return nil, err
		}
		f := strings.SplitN(line, " ", 3)
		if len(f) < 2 || !strings.HasPrefix(f[0], "HTTP/") {
			return nil, errors.New("reply is not HTTP")
		}
		code, err := strconv.Atoi(f[1])
		if err != nil || code < 100 || code > 999 {
			return nil, errors.New("bad status line")
		}
		h = header{}
		total := len(line)
		for {
			l, err := readLine(br)
			if err != nil {
				return nil, err
			}
			if l == "" {
				break
			}
			if total += len(l); total > maxHead {
				return nil, errors.New("reply headers too large")
			}
			if i := strings.IndexByte(l, ':'); i > 0 {
				k := strings.ToLower(strings.TrimSpace(l[:i]))
				h[k] = append(h[k], strings.TrimSpace(l[i+1:]))
			}
		}
		status = code
		if code >= 100 && code < 200 && code != 101 {
			continue
		}
		break
	}
	var body []byte
	if !(status < 200 || status == 204 || status == 304) {
		var err error
		switch {
		case hasToken(h["transfer-encoding"], "chunked"):
			body, err = readChunked(br)
		case len(h["content-length"]) > 0:
			n, perr := strconv.ParseInt(h["content-length"][0], 10, 64)
			if perr != nil || n < 0 {
				return nil, errors.New("bad Content-Length")
			}
			if n > maxBody {
				return nil, errTooBig
			}
			body = make([]byte, n)
			_, err = io.ReadFull(br, body)
		default: // the router closes the connection at the end of the body
			body, err = io.ReadAll(io.LimitReader(br, maxBody+1))
			if err == nil && len(body) > maxBody {
				err = errTooBig
			}
		}
		if err != nil {
			return nil, err
		}
		if hasToken(h["content-encoding"], "gzip") {
			zr, err := gzip.NewReader(bytes.NewReader(body))
			if err != nil {
				return nil, err
			}
			if body, err = io.ReadAll(io.LimitReader(zr, maxBody+1)); err != nil {
				return nil, err
			}
			if len(body) > maxBody {
				return nil, errTooBig
			}
		}
	}
	return &reply{status: status, header: h, body: body}, nil
}

// readChunked reads a chunked body up to its last chunk and the trailer after it.
func readChunked(br *bufio.Reader) ([]byte, error) {
	var out []byte
	for {
		line, err := readLine(br)
		if err != nil {
			return nil, err
		}
		if i := strings.IndexByte(line, ';'); i >= 0 {
			line = line[:i]
		}
		n, err := strconv.ParseUint(strings.TrimSpace(line), 16, 32)
		if err != nil {
			return nil, errors.New("bad chunk size")
		}
		if n == 0 {
			for { // trailer lines, then an empty line (a router that closes right after the last chunk is accepted)
				l, err := readLine(br)
				if err == io.EOF {
					return out, nil
				}
				if err != nil {
					return nil, err
				}
				if l == "" {
					return out, nil
				}
			}
		}
		if uint64(len(out))+n > maxBody {
			return nil, errTooBig
		}
		start := len(out)
		out = append(out, make([]byte, n)...)
		if _, err := io.ReadFull(br, out[start:]); err != nil {
			return nil, err
		}
		if _, err := readLine(br); err != nil { // the line break after the chunk
			return nil, err
		}
	}
}

// login signs in once (goformId=LOGIN) and returns the session cookie the router set ("" when it set none).
func login(c *client, base, pwd, enc string) (string, *exitErr) {
	var encoded string
	switch enc {
	case "auto", "ld":
		ld, e := fetchLD(c, base)
		if e != nil {
			return "", e
		}
		switch {
		case ld != "":
			encoded = ldSecret(pwd, ld)
		case enc == "ld":
			return "", &exitErr{code: exitLogin, msg: "the router gave no LD challenge (use -enc b64 for older firmware)"}
		default:
			encoded = base64.StdEncoding.EncodeToString([]byte(pwd))
		}
	default:
		var err error
		if encoded, err = encodePwd(enc, pwd); err != nil {
			return "", &exitErr{code: exitUsage, msg: err.Error()}
		}
	}
	body := "goformId=LOGIN&isTest=false&password=" + url.QueryEscape(encoded)
	rp, err := doRequest(c, methodPost, base, setPath, "", body, "")
	if err != nil {
		return "", &exitErr{code: exitNet, msg: "sign-in request failed: " + cleanErr(err).Error()}
	}
	if rp.status < 200 || rp.status > 299 {
		return "", &exitErr{code: exitLogin, msg: fmt.Sprintf("sign-in: HTTP %d", rp.status)}
	}
	var m map[string]any
	if json.Unmarshal(rp.body, &m) != nil {
		return "", &exitErr{code: exitLogin, msg: "sign-in: reply is not JSON"}
	}
	if res := fmt.Sprint(m["result"]); res != "0" {
		return "", &exitErr{code: exitLogin, msg: "sign-in refused (result=" + res + ")"}
	}
	return cookieHeader(rp.header), nil
}

// cookieHeader builds a Cookie header value from the Set-Cookie lines of a reply: name=value of each, attributes dropped, empty values skipped.
func cookieHeader(h header) string {
	var parts []string
	for _, line := range h["set-cookie"] {
		nv := line
		if i := strings.IndexByte(nv, ';'); i >= 0 {
			nv = nv[:i]
		}
		i := strings.IndexByte(nv, '=')
		if i < 1 {
			continue
		}
		name, val := strings.TrimSpace(nv[:i]), strings.TrimSpace(nv[i+1:])
		if len(val) > 1 && val[0] == '"' && val[len(val)-1] == '"' {
			val = val[1 : len(val)-1]
		}
		if name != "" && val != "" {
			parts = append(parts, name+"="+val)
		}
	}
	return strings.Join(parts, "; ")
}
