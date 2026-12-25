#include "mcurl.h"

Opt opt = { .max_redirs = 50 };
Resp resp;
sigjmp_buf on_fail;
int fail_code;
char fail_text[512];
const char *cur_url, *cur_out;
const Url *cur_parsed;
int cur_remote, can_retry;
char out_name[4096];

typedef struct { const char *name; int remote; } Out;
static List urls;
static Out *outs;
static int nouts;
static double t_start, t_first_redirect;
static char effective[9000];

static void usage(const char *fmt, ...) {
    va_list a;
    va_start(a, fmt);
    fprintf(stderr, "curl: (2) ");
    vfprintf(stderr, fmt, a);
    fputc('\n', stderr);
    va_end(a);
    exit(2);
}

static void add_out(const char *name, int remote) {
    outs = realloc(outs, (nouts + 1) * sizeof *outs);
    if (!outs) die(27, "Out of memory");
    outs[nouts++] = (Out){ name, remote };
}

static void add_data(const char *v, int mode) {
    if (opt.has_data && !opt.json) buf_str(&opt.data, "&");
    opt.has_data = 1;
    if (mode == 1 || *v != '@') {
        buf_str(&opt.data, v);
        return;
    }
    size_t n, k = 0;
    char *d = read_file(v + 1, &n);
    if (mode == 0) {
        for (size_t i = 0; i < n; i++)
            if (d[i] != '\r' && d[i] != '\n' && d[i]) d[k++] = d[i];
        n = k;
    }
    buf_add(&opt.data, d, n);
    free(d);
}

static void add_urlencode(const char *v) {
    if (opt.has_data) buf_str(&opt.data, "&");
    opt.has_data = 1;
    const char *sep = strpbrk(v, "=@");
    if (!sep) {
        url_encode(&opt.data, v, strlen(v));
        return;
    }
    if (sep > v) {
        buf_add(&opt.data, v, sep - v);
        buf_str(&opt.data, "=");
    }
    if (*sep == '=') url_encode(&opt.data, sep + 1, strlen(sep + 1));
    else {
        size_t n;
        char *d = read_file(sep + 1, &n);
        url_encode(&opt.data, d, n);
        free(d);
    }
}

static void add_header(const char *v) {
    if (*v != '@') {
        list_add(&opt.hdr, v);
        return;
    }
    char *d = read_file(v + 1, NULL), *p = d, *l;
    while ((l = strsep(&p, "\n"))) {
        l[strcspn(l, "\r")] = 0;
        if (*l) list_add(&opt.hdr, l);
    }
    free(d);
}

static void add_form(const char *v, int literal) {
    list_addf(&opt.form, "%c%s", literal ? 's' : 'f', v);
}

static const struct { char s; const char *l; int arg; } flags[] = {
    {'s',"silent",0},{'S',"show-error",0},{'v',"verbose",0},{'I',"head",0},{'i',"include",0},{'k',"insecure",0},
    {'L',"location",0},{'f',"fail",0},{'G',"get",0},{'O',"remote-name",0},{'J',"remote-header-name",0},
    {'4',"ipv4",0},{'6',"ipv6",0},{'N',"no-buffer",0},{'g',"globoff",0},{'q',"disable",0},{'#',"progress-bar",0},
    {'V',"version",0},{0,"compressed",0},{0,"location-trusted",0},{0,"fail-with-body",0},{0,"create-dirs",0},
    {0,"http1.1",0},{0,"http2",0},{0,"tlsv1.2",0},{0,"no-progress-meter",0},{0,"retry-connrefused",0},
    {0,"retry-all-errors",0},
    {'o',"output",1},{'w',"write-out",1},{'X',"request",1},{'H',"header",1},{'d',"data",1},{0,"data-ascii",1},
    {0,"data-raw",1},{0,"data-binary",1},{0,"data-urlencode",1},{0,"json",1},{'F',"form",1},{0,"form-string",1},
    {'T',"upload-file",1},{'A',"user-agent",1},{'e',"referer",1},{'u',"user",1},{'x',"proxy",1},{'U',"proxy-user",1},
    {0,"noproxy",1},{'b',"cookie",1},{'c',"cookie-jar",1},{'C',"continue-at",1},{'r',"range",1},{'D',"dump-header",1},
    {'K',"config",1},{'E',"cert",1},{0,"key",1},{0,"pass",1},{0,"cacert",1},{0,"resolve",1},
    {0,"interface",1},{0,"output-dir",1},{0,"url",1},{0,"doh-url",1},{'m',"max-time",1},{0,"connect-timeout",1},
    {0,"max-redirs",1},{0,"retry",1},{0,"retry-delay",1},{0,"retry-max-time",1},
};
#define NFLAGS (int)(sizeof flags / sizeof *flags)

static void parse_args(int argc, char **argv, int depth);

static void config(const char *path, int depth) {
    if (depth > 4) usage("config files nested too deep");
    char *d = read_file(path, NULL), *p = d, *l;
    while ((l = strsep(&p, "\n"))) {
        l[strcspn(l, "\r")] = 0;
        l += strspn(l, " \t");
        if (!*l || *l == '#') continue;
        size_t n = strcspn(l, *l == '-' ? " \t" : " \t=:");
        char *rest = l + n;
        int has = *rest != 0;
        if (has) *rest++ = 0;
        rest += strspn(rest, " \t");
        if (*l != '-' && (*rest == '=' || *rest == ':')) rest += 1 + strspn(rest + 1, " \t");
        if (*rest == '"') {
            char *o = ++rest, *i = rest;
            for (; *i && *i != '"'; i++) {
                if (*i == '\\' && i[1]) {
                    i++;
                    *o++ = *i == 'n' ? '\n' : *i == 't' ? '\t' : *i == 'r' ? '\r' : *i;
                } else *o++ = *i;
            }
            *o = 0;
        } else rest[strcspn(rest, " \t")] = 0;
        char *av[3] = { "curl", NULL, NULL };
        if (*l == '-') av[1] = strdup(l);
        else if (asprintf(&av[1], "--%s", l) < 0) die(27, "Out of memory");
        int count = 2;
        if (has) av[count++] = strdup(rest);
        parse_args(count, av, depth + 1);
    }
    free(d);
}

static void apply(int f, const char *v, int depth) {
    const char *o = flags[f].l;
#define IS(s) (!strcmp(o, s))
    if (IS("silent")) opt.silent = 1;
    else if (IS("show-error")) opt.show_err = 1;
    else if (IS("verbose")) opt.verbose = 1;
    else if (IS("head")) opt.head = 1;
    else if (IS("include")) opt.include = 1;
    else if (IS("insecure")) opt.insecure = 1;
    else if (IS("location")) opt.follow = 1;
    else if (IS("location-trusted")) opt.follow = opt.trusted = 1;
    else if (IS("fail")) opt.fail = 1;
    else if (IS("fail-with-body")) opt.fail = opt.fail_body = 1;
    else if (IS("compressed")) opt.compressed = 1;
    else if (IS("get")) opt.get = 1;
    else if (IS("remote-name")) add_out(NULL, 1);
    else if (IS("remote-header-name")) opt.header_name = 1;
    else if (IS("create-dirs")) opt.create_dirs = 1;
    else if (IS("ipv4")) opt.family = AF_INET;
    else if (IS("ipv6")) opt.family = AF_INET6;
    else if (IS("no-buffer")) opt.no_buffer = 1;
    else if (IS("http1.1")) opt.h1 = 1;
    else if (IS("retry-connrefused")) opt.retry_refused = 1;
    else if (IS("retry-all-errors")) opt.retry_all = 1;
    else if (IS("version")) { fputs(VERSION, stdout); exit(0); }
    else if (IS("output")) add_out(v, 0);
    else if (IS("write-out")) opt.wfmt = v[0] == '@' ? read_file(v + 1, NULL) : v;
    else if (IS("request")) opt.method = v;
    else if (IS("header")) add_header(v);
    else if (IS("data") || IS("data-ascii")) add_data(v, 0);
    else if (IS("data-raw")) add_data(v, 1);
    else if (IS("data-binary")) add_data(v, 2);
    else if (IS("json")) { opt.json = 1; add_data(v, 2); }
    else if (IS("data-urlencode")) add_urlencode(v);
    else if (IS("form")) add_form(v, 0);
    else if (IS("form-string")) add_form(v, 1);
    else if (IS("upload-file")) opt.upload = v;
    else if (IS("user-agent")) opt.agent = v;
    else if (IS("referer")) opt.referer = v;
    else if (IS("user")) opt.user = v;
    else if (IS("proxy")) opt.proxy = v;
    else if (IS("proxy-user")) opt.proxy_user = v;
    else if (IS("noproxy")) opt.noproxy = v;
    else if (IS("cookie")) cookie_load(v);
    else if (IS("cookie-jar")) opt.jar = v;
    else if (IS("continue-at")) {
        opt.resume_set = 1;
        if (!strcmp(v, "-")) opt.resume_auto = 1;
        else opt.resume = atoll(v);
    } else if (IS("range")) opt.range = v;
    else if (IS("dump-header")) opt.dump = v;
    else if (IS("config")) config(v, depth);
    else if (IS("cert")) opt.cert = v;
    else if (IS("key")) opt.key = v;
    else if (IS("pass")) opt.pass = v;
    else if (IS("cacert")) opt.cacert = v;
    else if (IS("resolve")) list_add(&opt.resolve, v);
    else if (IS("interface")) opt.iface = v;
    else if (IS("output-dir")) opt.out_dir = v;
    else if (IS("url")) list_add(&urls, v);
    else if (IS("doh-url")) opt.doh = v;
    else if (IS("max-time")) opt.max_to = atof(v);
    else if (IS("connect-timeout")) opt.connect_to = atof(v);
    else if (IS("max-redirs")) opt.max_redirs = atoi(v);
    else if (IS("retry")) opt.retry = atoi(v);
    else if (IS("retry-delay")) opt.retry_delay = atof(v);
    else if (IS("retry-max-time")) opt.retry_max = atof(v);
}

static void parse_args(int argc, char **argv, int depth) {
    for (int i = 1; i < argc; i++) {
        char *a = argv[i];
        if (a[0] != '-' || !a[1]) {
            list_add(&urls, a);
            continue;
        }
        if (a[1] == '-') {
            int f = 0;
            while (f < NFLAGS && strcmp(flags[f].l, a + 2)) f++;
            if (f == NFLAGS) usage("option %s is not supported", a);
            if (flags[f].arg && i + 1 >= argc) usage("option %s requires a value", a);
            apply(f, flags[f].arg ? argv[++i] : NULL, depth);
            continue;
        }
        for (char *p = a + 1; *p; p++) {
            int f = 0;
            while (f < NFLAGS && flags[f].s != *p) f++;
            if (f == NFLAGS) usage("option -%c is not supported", *p);
            if (!flags[f].arg) {
                apply(f, NULL, depth);
                continue;
            }
            if (!p[1] && i + 1 >= argc) usage("option -%c requires a value", *p);
            apply(f, p[1] ? p + 1 : argv[++i], depth);
            break;
        }
    }
}

static int no_proxy(const char *host) {
    const char *list = opt.noproxy ? opt.noproxy : getenv("no_proxy") ? getenv("no_proxy") : getenv("NO_PROXY");
    if (!list) return 0;
    if (!strcmp(list, "*")) return 1;
    char *s = strdup(list), *p = s, *t;
    int hit = 0;
    while (!hit && (t = strsep(&p, ", "))) {
        if (*t == '.') t++;
        size_t h = strlen(host), n = strlen(t);
        if (n && h >= n && !strcasecmp(host + h - n, t) && (h == n || host[h - n - 1] == '.')) hit = 1;
    }
    free(s);
    return hit;
}

static int find_proxy(const Url *u, Proxy *px) {
    const char *s = opt.proxy;
    if (!s) s = u->tls ? getenv("https_proxy") : getenv("http_proxy");
    if (!s && u->tls) s = getenv("HTTPS_PROXY");
    if (!s) s = getenv("all_proxy");
    if (!s) s = getenv("ALL_PROXY");
    if (!s || !*s || no_proxy(u->host)) return 0;
    memset(px, 0, sizeof *px);
    const char *sep = strstr(s, "://");
    snprintf(px->type, sizeof px->type, "%.*s", sep ? (int)(sep - s) : 4, sep ? s : "http");
    if (strcmp(px->type, "http") && strcmp(px->type, "socks5") && strcmp(px->type, "socks5h"))
        die(7, "Unsupported proxy scheme: %s", px->type);
    char tmp[900];
    snprintf(tmp, sizeof tmp, "http://%s", sep ? sep + 3 : s);
    Url p;
    parse_url(tmp, &p);
    const char *after = strstr(tmp + 7, p.host);
    int has_port = after && strchr(after + strlen(p.host), ':');
    strcpy(px->host, p.host);
    strcpy(px->port, has_port ? p.port : "1080");
    snprintf(px->user, sizeof px->user, "%s", opt.proxy_user ? opt.proxy_user : p.user);
    return 1;
}

static int custom(const char *name) {
    size_t n = strlen(name);
    for (int i = 0; i < opt.hdr.n; i++)
        if (!strncasecmp(opt.hdr.v[i], name, n) && (opt.hdr.v[i][n] == ':' || opt.hdr.v[i][n] == ';')) return 1;
    return 0;
}

static void standard(List *h, const char *name, const char *value) {
    if (!custom(name)) list_addf(h, "%s: %s", name, value);
}

static void headers(List *h, const Url *u, const char *user, const char *ctype, const char *referer, int foreign) {
    standard(h, "User-Agent", opt.agent ? opt.agent : AGENT);
    standard(h, "Accept", opt.json ? "application/json" : "*/*");
    if (ctype) standard(h, "Content-Type", ctype);
    if (opt.compressed) standard(h, "Accept-Encoding", "deflate, gzip, br, zstd");
    if (*referer) standard(h, "Referer", referer);
    if (user && !custom("Authorization")) {
        Buf b = {0};
        char pair[600];
        snprintf(pair, sizeof pair, "%s%s", user, strchr(user, ':') ? "" : ":");
        buf_str(&b, "Authorization: Basic ");
        base64(&b, pair, strlen(pair));
        list_add(h, b.p);
        free(b.p);
    }
    char range[128];
    if (opt.range) {
        snprintf(range, sizeof range, "bytes=%s", opt.range);
        standard(h, "Range", range);
    } else if (opt.resume > 0) {
        snprintf(range, sizeof range, "bytes=%lld-", opt.resume);
        standard(h, "Range", range);
    }
    if (!custom("Cookie")) {
        Buf b = {0};
        cookie_header(&b, u, foreign);
        if (b.n) list_addf(h, "Cookie: %s", b.p);
        free(b.p);
    }
    for (int i = 0; i < opt.hdr.n; i++) {
        const char *s = opt.hdr.v[i];
        size_t n = strcspn(s, ":;");
        if (!n || !s[n] || strpbrk(s, "\r\n")) continue;
        if (foreign && (!strncasecmp(s, "authorization:", 14) || !strncasecmp(s, "cookie:", 7) || !strncasecmp(s, "host:", 5))) continue;
        if (s[n] == ';') list_addf(h, "%.*s:", (int)n, s);
        else if (s[n + 1 + strspn(s + n + 1, " \t")]) list_add(h, s);
    }
}

/* servers send raw spaces in Location: %20 in the path, + in the query */
static const char *escape_spaces(const char *s) {
    static char out[3 * sizeof resp.location];
    size_t n = strlen(s), k = 0;
    int query = 0;
    while (n && (s[n - 1] == ' ' || s[n - 1] == '\t')) n--;
    for (size_t i = 0; i < n; i++) {
        if (s[i] == '?') query = 1;
        if (s[i] != ' ') out[k++] = s[i];
        else if (query) out[k++] = '+';
        else { memcpy(out + k, "%20", 3); k += 3; }
    }
    out[k] = 0;
    return out;
}

static void transfer(const char *target) {
    static char url[9000], next[9000], user[600], referer[9000];
    static Url u, first;
    static Buf body;
    if (snprintf(url, sizeof url, "%s%s", strstr(target, "://") ? "" : "http://", target) >= (int)sizeof url) die(3, "URL rejected: too long");
    if (opt.upload && url[strlen(url) - 1] == '/' && strcmp(opt.upload, "-")) {
        const char *base = strrchr(opt.upload, '/');
        strncat(url, base ? base + 1 : opt.upload, sizeof url - strlen(url) - 1);
    }
    char ctype[160] = "";
    free(body.p);
    body = (Buf){0};
    int has_body = 0;
    if (opt.upload) {
        size_t n;
        char *d = read_input(opt.upload, -1, &n);
        buf_add(&body, d, n);
        if (strcmp(opt.upload, "-")) free(d);
        has_body = 1;
    } else if (opt.form.n) {
        build_form(&body, ctype, sizeof ctype);
        has_body = 1;
    } else if (opt.has_data && !opt.get) {
        buf_add(&body, opt.data.p ? opt.data.p : "", opt.data.n);
        snprintf(ctype, sizeof ctype, "%s", opt.json ? "application/json" : "application/x-www-form-urlencoded");
        has_body = 1;
    }
    if (opt.has_data && opt.get) {
        size_t n = strcspn(url, "#");
        url[n] = 0;
        snprintf(url + n, sizeof url - n, "%c%s", strchr(url, '?') ? '&' : '?', opt.data.p ? opt.data.p : "");
    }
    snprintf(effective, sizeof effective, "%s", url);
    cur_url = effective;
    parse_url(url, &u);
    first = u;
    snprintf(referer, sizeof referer, "%s", opt.referer ? opt.referer : "");
    char *autoref = strstr(referer, ";auto");
    if (autoref) *autoref = 0;
    int redirects = 0;
    for (;;) {
        cur_parsed = &u;
        int foreign = !opt.trusted && (strcasecmp(u.host, first.host) || strcmp(u.port, first.port) || u.tls != first.tls);
        const char *who = NULL;
        if (*u.user) who = strcpy(user, u.user);
        else if (opt.user && !foreign) who = opt.user;
        Proxy px;
        int proxied = find_proxy(&u, &px);
        const char *method = opt.method ? opt.method : opt.head ? "HEAD" : opt.upload && has_body ? "PUT" : has_body ? "POST" : "GET";
        Req q = { .method = method, .body = has_body ? (body.p ? body.p : "") : NULL, .blen = body.n };
        headers(&q.hdr, &u, who, has_body && *ctype ? ctype : NULL, referer, foreign);
        resp.redirect = resp.discard = 0;
        resp.up = q.body ? (long long)q.blen : 0;
        http_send(&u, proxied ? &px : NULL, &q, 1, NULL);
        list_free(&q.hdr);
        if (!resp.redirect) break;
        if (opt.max_redirs >= 0 && redirects >= opt.max_redirs) die(47, "Maximum redirects followed");
        resp.done = ++redirects + 1;
        if (autoref) snprintf(referer, sizeof referer, "%s", url);
        join_url(url, escape_spaces(resp.location), next, sizeof next);
        memcpy(url, next, sizeof url);
        memcpy(effective, url, sizeof url);
        t_first_redirect = now() - t_start;
        parse_url(url, &u);
        if (resp.code == 303 || ((resp.code == 301 || resp.code == 302) && has_body && !opt.upload)) {
            has_body = 0;
            body.n = 0;
        }
        if (opt.verbose) fprintf(stderr, "* Redirect to %s\n", url);
    }
    resp.done = redirects + 1;
    if (!opt.head && !resp.discard) sink_touch();
    if (opt.fail_body && resp.code >= 400 && !resp.retry) die(22, "The requested URL returned error: %d", resp.code);
}

static void write_out(int code) {
    double total = now() - t_start;
    for (const char *p = opt.wfmt; p && *p; p++) {
        const char *e;
        if (p[0] == '%' && p[1] == '%') { putchar('%'); p++; continue; }
        if (p[0] == '\\' && p[1] && strchr("nrt", p[1])) { putchar(p[1] == 'n' ? '\n' : p[1] == 'r' ? '\r' : '\t'); p++; continue; }
        if (p[0] != '%' || p[1] != '{' || !(e = strchr(p, '}'))) { putchar(*p); continue; }
        char k[64];
        snprintf(k, sizeof k, "%.*s", (int)(e - p - 2), p + 2);
        p = e;
#define W(name, ...) else if (!strcmp(k, name)) printf(__VA_ARGS__)
#define SINCE(x) ((x) ? (x) - t_start : 0)
        if (!strcmp(k, "http_code") || !strcmp(k, "response_code")) printf("%03d", resp.code);
        W("http_version", "%s", resp.version == 2 ? "2" : resp.version == 10 ? "1.0" : resp.version ? "1.1" : "0");
        W("time_namelookup", "%.6f", SINCE(net.dns));
        W("time_connect", "%.6f", SINCE(net.tcp));
        W("time_appconnect", "%.6f", SINCE(net.tls));
        W("time_pretransfer", "%.6f", SINCE(net.tls ? net.tls : net.tcp));
        W("time_redirect", "%.6f", t_first_redirect);
        W("time_total", "%.6f", total);
        W("url_effective", "%s", effective);
        W("num_redirects", "%d", resp.done ? resp.done - 1 : 0);
        W("num_connects", "%d", net.connects);
        W("size_download", "%lld", resp.down);
        W("size_upload", "%lld", resp.up);
        W("size_header", "%lld", resp.head_bytes);
        W("speed_download", "%.0f", total > 0 ? resp.down / total : 0);
        W("speed_upload", "%.0f", total > 0 ? resp.up / total : 0);
        W("content_type", "%s", resp.type);
        W("redirect_url", "%s", !opt.follow ? resp.location : "");
        W("scheme", "%s", !strncasecmp(effective, "https", 5) ? "https" : "http");
        W("remote_ip", "%s", net.ip);
        W("remote_port", "%d", net.port);
        W("local_ip", "%s", net.local);
        W("local_port", "%d", net.local_port);
        W("ssl_verify_result", "%d", net.verify);
        W("exitcode", "%d", code);
        W("errormsg", "%s", code ? fail_text : "");
        W("filename_effective", "%s", out_name);
        else fprintf(stderr, "curl: unknown --write-out variable: '%s'\n", k);
    }
}

static void alarm_hit(int s) {
    (void)s;
    fail_code = 28;
    snprintf(fail_text, sizeof fail_text, "Operation timed out");
    siglongjmp(on_fail, 1);
}

static void pause_for(double secs) {
    struct timespec t = { (time_t)secs, (long)((secs - (time_t)secs) * 1e9) };
    while (nanosleep(&t, &t) && errno == EINTR) {}
}

static int run(const char *target) {
    volatile int tries = 0, code;
    volatile double began = now();
    for (;;) {
        memset(&resp, 0, sizeof resp);
        memset(&net, 0, sizeof net);
        *out_name = *effective = *fail_text = 0;
        t_start = now();
        t_first_redirect = 0;
        code = 0;
        if (!sigsetjmp(on_fail, 1)) {
            if (opt.resume_auto) {
                struct stat st;
                char path[4096], base[1024];
                const char *name = cur_out;
                if (cur_remote) {
                    url_file_name(target, base, sizeof base);
                    name = *base ? base : NULL;
                }
                opt.resume = 0;
                if (name && snprintf(path, sizeof path, "%s%s%s", opt.out_dir ? opt.out_dir : "", opt.out_dir ? "/" : "", name) > 0 && !stat(path, &st))
                    opt.resume = st.st_size;
            }
            can_retry = tries < opt.retry;
            net_timer(2);
            net_timer(1);
            transfer(target);
        } else {
            code = fail_code;
            net_drop();
        }
        struct itimerval off = {0};
        setitimer(ITIMER_REAL, &off, NULL);
        sink_end();
        int again = resp.retry || (code && (opt.retry_all || code == 28 || code == 6 || code == 5 || (code == 7 && opt.retry_refused)));
        if (code && (!opt.silent || opt.show_err)) fprintf(stderr, "curl: (%d) %s\n", code, fail_text);
        if (!again || tries >= opt.retry) break;
        double wait = opt.retry_delay > 0 ? opt.retry_delay : resp.retry && atoi(resp.retry_after) > 0 ? atoi(resp.retry_after)
                      : tries < 10 ? 1 << tries : 600;
        if (opt.retry_max > 0 && now() - began + wait > opt.retry_max) break;
        if (!opt.silent) fprintf(stderr, "Warning: retrying in %.0f s\n", wait);
        pause_for(wait);
        tries++;
    }
    write_out(code);
    fflush(stdout);
    return code;
}

int main(int argc, char **argv) {
    signal(SIGPIPE, SIG_IGN);
    struct sigaction sa = {0};
    sa.sa_handler = alarm_hit;
    sigaction(SIGALRM, &sa, NULL);
    if (sigsetjmp(on_fail, 1)) {
        fprintf(stderr, "curl: (%d) %s\n", fail_code, fail_text);
        return fail_code;
    }
    parse_args(argc, argv, 0);
    if (!urls.n) usage("no URL specified");
    if (opt.header_name && opt.resume_set) usage("-C and -J cannot be combined");
    int code = 0;
    for (int i = 0; i < urls.n; i++) {
        cur_out = i < nouts ? outs[i].name : NULL;
        cur_remote = i < nouts && outs[i].remote;
        forget_input();
        code = run(urls.v[i]);
    }
    if (opt.jar) cookie_save(opt.jar);
    return code;
}
