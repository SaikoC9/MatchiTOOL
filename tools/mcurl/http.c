#include "mcurl.h"
#include <nghttp2/nghttp2.h>

typedef struct {
    const Req *q;
    const Url *u;
    Buf *capture;
    int code, got, done, final, reset;
    size_t sent;
} Ex;

static struct { unsigned char b[16384]; size_t n, pos; } rd;
static nghttp2_session *session;

static void header(Ex *x, const char *line, size_t n) {
    x->got = 1;
    if (!x->capture) sink_header_line(line, n);
    else if (!strncmp(line, "HTTP/", 5)) sscanf(line, "HTTP/%*s %d", &x->code);
}

static void headers_done(Ex *x) {
    x->final = 1;
    if (!x->capture) sink_headers_done(x->u);
    else if (x->code != 200) die(6, "DoH server returned %d", x->code);
}

static void body(Ex *x, const void *p, size_t n) {
    if (x->capture) buf_add(x->capture, p, n);
    else sink_body(p, n);
}

static int fill(void) {
    if (rd.pos < rd.n) return 1;
    int k = net_read(rd.b, sizeof rd.b);
    if (k <= 0) return k < 0 ? -1 : 0;
    rd.n = k;
    rd.pos = 0;
    return 1;
}

static int line(char *out, size_t cap, size_t *len) {
    size_t n = 0;
    while (fill() > 0) {
        char ch = rd.b[rd.pos++];
        if (ch == '\n') {
            if (n && out[n - 1] == '\r') n--;
            out[n] = 0;
            if (len) *len = n;
            return 1;
        }
        if (n + 1 >= cap) die(56, "Response line too long");
        out[n++] = ch;
    }
    return 0;
}

static void copy(Ex *x, long long left) {
    while (left) {
        int r = fill();
        if (r <= 0) {
            if (left > 0) die(18, "Transfer closed with data remaining");
            if (r < 0) die(56, "Failure when receiving data from the peer");
            return;
        }
        size_t k = rd.n - rd.pos;
        if (left > 0 && (long long)k > left) k = left;
        body(x, rd.b + rd.pos, k);
        rd.pos += k;
        if (left > 0) left -= k;
    }
}

static int h1(Ex *x, const Proxy *px, int reused) {
    static char ln[65536];
    const Req *q = x->q;
    const Url *u = x->u;
    Buf out = {0};
    int plain = px && !strcmp(px->type, "http") && !u->tls;
    buf_str(&out, q->method);
    buf_str(&out, " ");
    if (plain) {
        buf_str(&out, "http://");
        buf_str(&out, u->host);
        buf_str(&out, ":");
        buf_str(&out, u->port);
    }
    buf_str(&out, u->path);
    buf_str(&out, " HTTP/1.1\r\n");
    for (int i = 0; i < q->hdr.n; i++) {
        buf_str(&out, q->hdr.v[i]);
        buf_str(&out, "\r\n");
    }
    if (q->body) {
        char cl[48];
        snprintf(cl, sizeof cl, "Content-Length: %zu\r\n", q->blen);
        buf_str(&out, cl);
    }
    if (plain && px->user[0]) {
        buf_str(&out, "Proxy-Authorization: Basic ");
        base64(&out, px->user, strlen(px->user));
        buf_str(&out, "\r\n");
    }
    buf_str(&out, "\r\n");
    if (opt.verbose && !x->capture) fprintf(stderr, "> %.*s", (int)out.n, out.p);
    rd.n = rd.pos = 0;
    net_write(out.p, out.n);
    free(out.p);
    if (q->body) net_write(q->body, q->blen);
    int code, close, chunked, minor;
    long long len;
    size_t n;
    do {
        if (!line(ln, sizeof ln, &n)) {
            if (reused) return 0;
            die(52, "Empty reply from server");
        }
        if (sscanf(ln, "HTTP/1.%d %d", &minor, &code) != 2) die(1, "Unsupported reply");
        close = minor == 0;
        chunked = 0;
        len = -1;
        do {
            if (!strncasecmp(ln, "content-length:", 15)) len = atoll(ln + 15);
            if (!strncasecmp(ln, "transfer-encoding:", 18) && strcasestr(ln + 18, "chunked")) chunked = 1;
            if (!strncasecmp(ln, "connection:", 11)) close = strcasestr(ln + 11, "close") ? 1 : strcasestr(ln + 11, "keep-alive") ? 0 : close;
            header(x, ln, n);
            if (!line(ln, sizeof ln, &n)) die(56, "Connection closed in headers");
        } while (n);
        header(x, "", 0);
    } while (code >= 100 && code < 200);
    headers_done(x);
    if (strcmp(q->method, "HEAD") && code != 204 && code != 304) {
        if (chunked) {
            for (;;) {
                if (!line(ln, sizeof ln, NULL)) die(18, "Transfer closed with data remaining");
                size_t digits = strspn(ln, "0123456789abcdefABCDEF");
                const char *rest = ln + digits + strspn(ln + digits, " \t");
                long long size = strtoll(ln, NULL, 16);
                if (!digits || (*rest && *rest != ';') || size < 0) die(56, "Bad chunk size");
                if (!size) break;
                copy(x, size);
                if (!line(ln, sizeof ln, NULL)) die(18, "Transfer closed with data remaining");
                if (*ln) die(56, "Bad chunk ending");
            }
            int more;
            while ((more = line(ln, sizeof ln, &n)) && n) {}
            if (!more) die(18, "Transfer closed with data remaining");
        } else {
            if (len < 0) close = 1;
            copy(x, len);
        }
    }
    if (close) net_drop();
    return 1;
}

static int on_header(nghttp2_session *s, const nghttp2_frame *f, const uint8_t *name, size_t nl,
                     const uint8_t *value, size_t vl, uint8_t flags, void *data) {
    (void)s; (void)flags;
    Ex *x = data;
    if (f->hd.type != NGHTTP2_HEADERS || x->final) return 0;
    Buf b = {0};
    if (nl == 7 && !memcmp(name, ":status", 7)) {
        buf_str(&b, "HTTP/2 ");
        buf_add(&b, value, vl);
        buf_str(&b, " ");
        x->code = atoi((const char *)value);
    } else {
        buf_add(&b, name, nl);
        buf_str(&b, ": ");
        buf_add(&b, value, vl);
    }
    header(x, b.p, b.n);
    free(b.p);
    return 0;
}

static int on_frame(nghttp2_session *s, const nghttp2_frame *f, void *data) {
    (void)s;
    Ex *x = data;
    if (f->hd.type == NGHTTP2_HEADERS && !x->final) {
        header(x, "", 0);
        if (x->code >= 200) headers_done(x);
    }
    return 0;
}

static int on_data(nghttp2_session *s, uint8_t flags, int32_t id, const uint8_t *p, size_t n, void *data) {
    (void)s; (void)flags; (void)id;
    body(data, p, n);
    return 0;
}

static int on_close(nghttp2_session *s, int32_t id, uint32_t error, void *data) {
    (void)s; (void)id;
    Ex *x = data;
    x->done = 1;
    x->reset = error != NGHTTP2_NO_ERROR;
    return 0;
}

static nghttp2_ssize on_send(nghttp2_session *s, int32_t id, uint8_t *buf, size_t cap, uint32_t *flags,
                             nghttp2_data_source *src, void *data) {
    (void)s; (void)id; (void)src;
    Ex *x = data;
    size_t n = x->q->blen - x->sent;
    if (n > cap) n = cap;
    memcpy(buf, (const char *)x->q->body + x->sent, n);
    x->sent += n;
    if (x->sent == x->q->blen) *flags |= NGHTTP2_DATA_FLAG_EOF;
    return n;
}

static void add(nghttp2_nv *nv, int *n, const char *name, const char *value) {
    nv[(*n)++] = (nghttp2_nv){ (uint8_t *)strdup(name), (uint8_t *)strdup(value), strlen(name), strlen(value), 0 };
}

static int h2(Ex *x, int reused) {
    const Req *q = x->q;
    const Url *u = x->u;
    if (!reused) {
        nghttp2_session_callbacks *cb;
        nghttp2_session_callbacks_new(&cb);
        nghttp2_session_callbacks_set_on_header_callback(cb, on_header);
        nghttp2_session_callbacks_set_on_frame_recv_callback(cb, on_frame);
        nghttp2_session_callbacks_set_on_data_chunk_recv_callback(cb, on_data);
        nghttp2_session_callbacks_set_on_stream_close_callback(cb, on_close);
        if (session) nghttp2_session_del(session);
        nghttp2_session_client_new(&session, cb, x);
        nghttp2_session_callbacks_del(cb);
        nghttp2_settings_entry set = { NGHTTP2_SETTINGS_INITIAL_WINDOW_SIZE, 1 << 22 };
        nghttp2_submit_settings(session, NGHTTP2_FLAG_NONE, &set, 1);
        nghttp2_session_set_local_window_size(session, NGHTTP2_FLAG_NONE, 0, 1 << 23);
    }
    nghttp2_session_set_user_data(session, x);
    nghttp2_nv nv[160];
    int n = 0;
    const char *authority = u->host;
    for (int i = 0; i < q->hdr.n; i++)
        if (!strncasecmp(q->hdr.v[i], "host:", 5)) authority = q->hdr.v[i] + 5 + strspn(q->hdr.v[i] + 5, " ");
    add(nv, &n, ":method", q->method);
    add(nv, &n, ":scheme", "https");
    add(nv, &n, ":authority", authority);
    add(nv, &n, ":path", u->path);
    for (int i = 0; i < q->hdr.n && n < 158; i++) {
        char *h = strdup(q->hdr.v[i]), *v = strchr(h, ':');
        if (v) {
            *v++ = 0;
            v += strspn(v, " \t");
            for (char *p = h; *p; p++)
                if (*p >= 'A' && *p <= 'Z') *p += 32;
            if (strcmp(h, "host") && strcmp(h, "connection") && strcmp(h, "transfer-encoding") &&
                strcmp(h, "keep-alive") && strcmp(h, "upgrade") && strcmp(h, "proxy-connection"))
                add(nv, &n, h, v);
        }
        free(h);
    }
    char cl[24];
    snprintf(cl, sizeof cl, "%zu", q->blen);
    if (q->body) add(nv, &n, "content-length", cl);
    if (opt.verbose && !x->capture)
        for (int i = 0; i < n; i++) fprintf(stderr, "> %s: %s\n", nv[i].name, nv[i].value);
    nghttp2_data_provider2 dp = { .read_callback = on_send };
    int id = nghttp2_submit_request2(session, NULL, nv, n, q->body && q->blen ? &dp : NULL, x);
    for (int i = 0; i < n; i++) {
        free(nv[i].name);
        free(nv[i].value);
    }
    if (id < 0) die(92, "HTTP/2 request failed");
    unsigned char in[16384];
    while (!x->done) {
        const uint8_t *out;
        nghttp2_ssize k;
        while ((k = nghttp2_session_mem_send2(session, &out)) > 0) net_write(out, k);
        if (k < 0) die(92, "HTTP/2 framing error");
        if (x->done) break;
        int got = net_read(in, sizeof in);
        if (got <= 0) {
            if (reused && !x->got) return 0;
            die(56, "Failure when receiving data from the peer");
        }
        if (nghttp2_session_mem_recv2(session, in, got) < 0) die(92, "HTTP/2 framing error");
        if (!nghttp2_session_want_read(session) && !x->done) die(92, "HTTP/2 connection closed");
    }
    if (x->reset || !x->final) {
        if (reused && !x->got) return 0;
        die(92, "HTTP/2 stream was not closed cleanly");
    }
    return 1;
}

void http_send(const Url *u, const Proxy *px, const Req *q, int main_req, Buf *capture) {
    Req r = *q;
    List hdr = {0};
    int host = 0;
    for (int i = 0; i < q->hdr.n; i++) host |= !strncasecmp(q->hdr.v[i], "host:", 5);
    if (!host) {
        int v6 = strchr(u->host, ':') != NULL, def = !strcmp(u->port, u->tls ? "443" : "80");
        list_addf(&hdr, "Host: %s%s%s%s%s", v6 ? "[" : "", u->host, v6 ? "]" : "", def ? "" : ":", def ? "" : u->port);
    }
    for (int i = 0; i < q->hdr.n; i++) list_add(&hdr, q->hdr.v[i]);
    r.hdr = hdr;
    for (;;) {
        Ex x = { .q = &r, .u = u, .capture = capture };
        int reused = net_open(u, px, main_req);
        net_timer(0);
        if (net_h2() ? h2(&x, reused) : h1(&x, px, reused)) break;
        net_drop();
    }
    list_free(&hdr);
}
