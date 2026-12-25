#include "mcurl.h"

double now(void) {
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return t.tv_sec + t.tv_nsec / 1e9;
}

void die(int code, const char *fmt, ...) {
    va_list a;
    va_start(a, fmt);
    vsnprintf(fail_text, sizeof fail_text, fmt, a);
    va_end(a);
    fail_code = code;
    siglongjmp(on_fail, 1);
}

void buf_add(Buf *b, const void *p, size_t n) {
    char *q = realloc(b->p, b->n + n + 1);
    if (!q) die(27, "Out of memory");
    b->p = q;
    if (n) memcpy(q + b->n, p, n);
    b->n += n;
    q[b->n] = 0;
}

void buf_str(Buf *b, const char *s) { buf_add(b, s, strlen(s)); }

void list_add(List *l, const char *s) {
    char **v = realloc(l->v, (l->n + 1) * sizeof *v);
    char *c = strdup(s);
    if (!v || !c) die(27, "Out of memory");
    l->v = v;
    l->v[l->n++] = c;
}

void list_addf(List *l, const char *fmt, ...) {
    char *s;
    va_list a;
    va_start(a, fmt);
    if (vasprintf(&s, fmt, a) < 0) die(27, "Out of memory");
    va_end(a);
    list_add(l, s);
    free(s);
}

void list_free(List *l) {
    for (int i = 0; i < l->n; i++) free(l->v[i]);
    free(l->v);
    l->v = NULL;
    l->n = 0;
}

void base64(Buf *out, const void *p, size_t n) {
    static const char t[] = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    const unsigned char *s = p;
    for (size_t i = 0; i < n; i += 3) {
        unsigned v = s[i] << 16 | (i + 1 < n ? s[i + 1] << 8 : 0) | (i + 2 < n ? s[i + 2] : 0);
        char c[4] = { t[v >> 18], t[v >> 12 & 63], i + 1 < n ? t[v >> 6 & 63] : '=', i + 2 < n ? t[v & 63] : '=' };
        buf_add(out, c, 4);
    }
}

void url_decode(char *s) {
    char *o = s;
    for (; *s; s++) {
        unsigned v;
        if (*s == '%' && s[1] && s[2] && sscanf(s + 1, "%2x", &v) == 1) {
            *o++ = v;
            s += 2;
        } else *o++ = *s;
    }
    *o = 0;
}

void url_encode(Buf *out, const char *s, size_t n) {
    for (size_t i = 0; i < n; i++) {
        unsigned char c = s[i];
        if (c && strchr("abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789-._~", c)) buf_add(out, &c, 1);
        else if (c == ' ') buf_str(out, "+");
        else {
            char h[4];
            snprintf(h, sizeof h, "%%%02X", c);
            buf_add(out, h, 3);
        }
    }
}

void parse_url(const char *s, Url *u) {
    memset(u, 0, sizeof *u);
    if (!strncasecmp(s, "https://", 8)) { u->tls = 1; s += 8; }
    else if (!strncasecmp(s, "http://", 7)) s += 7;
    else if (strstr(s, "://")) die(1, "Protocol not supported");
    size_t n = strcspn(s, "/?#");
    char auth[600];
    if (!n || n >= sizeof auth) die(3, "URL rejected: bad hostname");
    memcpy(auth, s, n);
    auth[n] = 0;
    char *h = auth, *at = strrchr(auth, '@'), *port = NULL;
    if (at) {
        *at = 0;
        h = at + 1;
        url_decode(auth);
        snprintf(u->user, sizeof u->user, "%.254s%s", auth, strchr(auth, ':') ? "" : ":");
    }
    if (*h == '[') {
        char *e = strchr(++h, ']');
        if (!e) die(3, "URL rejected: bad IPv6 address");
        *e = 0;
        if (e[1] == ':') port = e + 2;
    } else if ((port = strchr(h, ':'))) *port++ = 0;
    if (!*h || strlen(h) >= sizeof u->host || (port && strlen(port) >= sizeof u->port)) die(3, "URL rejected: bad hostname");
    strcpy(u->host, h);
    strcpy(u->port, port && *port ? port : u->tls ? "443" : "80");
    const char *p = s + n;
    int len = (int)strcspn(p, "#");
    if (snprintf(u->path, sizeof u->path, "%s%.*s", *p == '/' ? "" : "/", len, p) >= (int)sizeof u->path) die(3, "URL rejected: too long");
    for (const char *c = s; *c && *c != '#'; c++)
        if ((unsigned char)*c <= ' ') die(3, "URL rejected: space or control character");
}

void join_url(const char *base, const char *to, char *out, size_t cap) {
    const char *auth = strstr(base, "://");
    auth = auth ? auth + 3 : base;
    int scheme = (int)(auth - base);
    int host = (int)(scheme + strcspn(auth, "/?#"));
    int path = (int)(host + strcspn(base + host, "?#"));
    size_t colon = strcspn(to, ":/?#");
    int n;
    if (to[colon] == ':' && colon) n = snprintf(out, cap, "%s", to);
    else if (to[0] == '/' && to[1] == '/') n = snprintf(out, cap, "%.*s%s", scheme ? scheme - 2 : 0, base, to);
    else if (to[0] == '/') n = snprintf(out, cap, "%.*s%s", host, base, to);
    else if (to[0] == '?') n = snprintf(out, cap, "%.*s%s%s", path, base, path == host ? "/" : "", to);
    else {
        int dir = path;
        while (dir > host && base[dir - 1] != '/') dir--;
        while (!strncmp(to, "./", 2)) to += 2;
        while (!strncmp(to, "../", 3)) {
            to += 3;
            if (dir > host + 1) dir--;
            while (dir > host + 1 && base[dir - 1] != '/') dir--;
        }
        n = snprintf(out, cap, "%.*s%s%s", dir, base, dir == host ? "/" : "", to);
    }
    if (n < 0 || n >= (int)cap) die(3, "URL rejected: too long");
}

char *read_file(const char *path, size_t *n) {
    FILE *f = strcmp(path, "-") ? fopen(path, "rb") : stdin;
    if (!f) die(26, "cannot read %s", path);
    Buf b = {0};
    char tmp[8192];
    size_t k;
    buf_add(&b, "", 0);
    while ((k = fread(tmp, 1, sizeof tmp, f))) buf_add(&b, tmp, k);
    if (f != stdin) fclose(f);
    if (n) *n = b.n;
    return b.p;
}

typedef struct { int slot, done; char *p; size_t n; } Input;
static Input *inputs;
static int ninputs;

/* the caller frees what a file gives, not what stdin gives */
char *read_input(const char *path, int slot, size_t *n) {
    if (strcmp(path, "-")) return read_file(path, n);
    int i = 0;
    while (i < ninputs && inputs[i].slot != slot) i++;
    if (i == ninputs) {
        Input *more = realloc(inputs, (ninputs + 1) * sizeof *inputs);
        if (!more) die(27, "Out of memory");
        inputs = more;
        inputs[ninputs++] = (Input){ slot, 0, NULL, 0 };
        inputs[i].p = read_file(path, &inputs[i].n);
        inputs[i].done = 1;
    }
    /* a timeout cut the read short: what is left is not the whole upload */
    if (!inputs[i].done) die(26, "cannot read the upload again");
    *n = inputs[i].n;
    return inputs[i].p;
}

void forget_input(void) {
    for (int i = 0; i < ninputs; i++) free(inputs[i].p);
    free(inputs);
    inputs = NULL;
    ninputs = 0;
}
