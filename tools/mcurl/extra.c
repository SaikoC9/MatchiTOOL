#include "mcurl.h"

typedef struct { char *domain, *path, *name, *value; int sub, secure, httponly; long long expires; } Cookie;
static Cookie *jar;
static int njar;
static List given;

static void store(const char *domain, int sub, const char *path, int secure, long long expires, const char *name, const char *value, int httponly) {
    int i = 0;
    while (i < njar && (strcmp(jar[i].name, name) || strcasecmp(jar[i].domain, domain) || strcmp(jar[i].path, path))) i++;
    if (i == njar) {
        jar = realloc(jar, (njar + 1) * sizeof *jar);
        if (!jar) die(27, "Out of memory");
        njar++;
    } else {
        free(jar[i].domain);
        free(jar[i].path);
        free(jar[i].name);
        free(jar[i].value);
    }
    jar[i] = (Cookie){ strdup(domain), strdup(path), strdup(name), strdup(value), sub, secure, httponly, expires };
}

void cookie_load(const char *arg) {
    if (strchr(arg, '=')) {
        list_add(&given, arg);
        return;
    }
    FILE *f = strcmp(arg, "-") ? fopen(arg, "r") : stdin;
    if (!f) return;
    char ln[8192];
    while (fgets(ln, sizeof ln, f)) {
        char *p = ln, *col[7] = {0};
        int httponly = !strncmp(p, "#HttpOnly_", 10), n = 0;
        ln[strcspn(ln, "\r\n")] = 0;
        if (httponly) p += 10;
        else if (*p == '#') continue;
        while (n < 7 && p) col[n++] = strsep(&p, "\t");
        if (n >= 6) store(col[0], !strcmp(col[1], "TRUE"), col[2], !strcmp(col[3], "TRUE"), atoll(col[4]), col[5], n > 6 ? col[6] : "", httponly);
    }
    if (f != stdin) fclose(f);
}

static int domain_ok(const char *host, const char *domain, int sub) {
    if (*domain == '.') domain++;
    size_t h = strlen(host), d = strlen(domain);
    if (!strcasecmp(host, domain)) return 1;
    return sub && h > d && host[h - d - 1] == '.' && !strcasecmp(host + h - d, domain);
}

static int path_ok(const char *req, const char *path) {
    size_t n = strlen(path);
    return !strncmp(req, path, n) && (!req[n] || req[n] == '/' || req[n] == '?' || (n && path[n - 1] == '/'));
}

void cookie_header(Buf *out, const Url *u, int foreign) {
    for (int i = 0; !foreign && i < given.n; i++) {
        if (out->n) buf_str(out, "; ");
        buf_str(out, given.v[i]);
    }
    long long t = time(NULL);
    for (int i = 0; i < njar; i++) {
        Cookie *k = &jar[i];
        if ((k->expires && k->expires <= t) || (k->secure && !u->tls) || !domain_ok(u->host, k->domain, k->sub) || !path_ok(u->path, k->path)) continue;
        if (out->n) buf_str(out, "; ");
        buf_str(out, k->name);
        buf_str(out, "=");
        buf_str(out, k->value);
    }
}

static char *trim(char *s) {
    s += strspn(s, " \t");
    size_t n = strlen(s);
    while (n && (s[n - 1] == ' ' || s[n - 1] == '\t')) s[--n] = 0;
    return s;
}

void cookie_set(const Url *u, const char *text) {
    char *s = strdup(text), *p = s, *pair = strsep(&p, ";"), *eq = strchr(pair, '=');
    if (!eq) { free(s); return; }
    *eq = 0;
    char *name = trim(pair), *value = trim(eq + 1);
    char domain[300], path[1024];
    snprintf(domain, sizeof domain, "%s", u->host);
    int len = (int)strcspn(u->path, "?");
    while (len > 1 && u->path[len - 1] != '/') len--;
    if (len > 1) len--;
    snprintf(path, sizeof path, "%.*s", len, u->path);
    int sub = 0, secure = 0, httponly = 0, max_age = 0;
    long long expires = 0;
    while (p) {
        char *attr = strsep(&p, ";"), *v = strchr(attr, '=');
        if (v) *v++ = 0;
        attr = trim(attr);
        v = v ? trim(v) : "";
        if (!strcasecmp(attr, "domain") && *v) {
            if (*v == '.') v++;
            if (!strchr(v, '.') || !domain_ok(u->host, v, 1)) { free(s); return; }
            snprintf(domain, sizeof domain, ".%s", v);
            sub = 1;
        } else if (!strcasecmp(attr, "path") && *v == '/') snprintf(path, sizeof path, "%s", v);
        else if (!strcasecmp(attr, "secure")) secure = 1;
        else if (!strcasecmp(attr, "httponly")) httponly = 1;
        else if (!strcasecmp(attr, "max-age")) {
            long long a = atoll(v);
            expires = a > 0 ? time(NULL) + a : 1;
            max_age = 1;
        } else if (!strcasecmp(attr, "expires") && !max_age) {
            struct tm tm = {0};
            for (char *c = v; *c; c++)
                if (*c == '-') *c = ' ';
            if (strptime(v, "%a, %d %b %Y %H:%M:%S", &tm)) expires = timegm(&tm);
        }
    }
    if (*name) store(domain, sub, path, secure, expires, name, value, httponly);
    free(s);
}

void cookie_save(const char *file) {
    FILE *f = strcmp(file, "-") ? fopen(file, "w") : stdout;
    if (!f) return;
    fputs("# Netscape HTTP Cookie File\n\n", f);
    for (int i = 0; i < njar; i++) {
        Cookie *k = &jar[i];
        fprintf(f, "%s%s\t%s\t%s\t%s\t%lld\t%s\t%s\n", k->httponly ? "#HttpOnly_" : "", k->domain, k->sub ? "TRUE" : "FALSE",
                k->path, k->secure ? "TRUE" : "FALSE", k->expires, k->name, k->value);
    }
    if (f != stdout) fclose(f);
}

static const char *guess_type(const char *name) {
    static const char *map[][2] = {
        { ".txt", "text/plain" }, { ".html", "text/html" }, { ".json", "application/json" }, { ".jpg", "image/jpeg" },
        { ".jpeg", "image/jpeg" }, { ".png", "image/png" }, { ".gif", "image/gif" }, { ".svg", "image/svg+xml" },
        { ".pdf", "application/pdf" }, { ".xml", "application/xml" }
    };
    const char *dot = strrchr(name, '.');
    for (size_t i = 0; dot && i < sizeof map / sizeof *map; i++)
        if (!strcasecmp(dot, map[i][0])) return map[i][1];
    return "application/octet-stream";
}

void build_form(Buf *body, char *type, size_t cap) {
    char mark[64];
    snprintf(mark, sizeof mark, "------------------------%08x%08x", (unsigned)time(NULL), (unsigned)(getpid() ^ (long)(now() * 1e6)));
    snprintf(type, cap, "multipart/form-data; boundary=%s", mark);
    for (int i = 0; i < opt.form.n; i++) {
        int literal = opt.form.v[i][0] == 's';
        char *s = strdup(opt.form.v[i] + 1), *v = strchr(s, '=');
        if (!v) die(2, "-F needs name=value");
        *v++ = 0;
        const char *ctype = NULL, *filename = NULL;
        int kind = !literal && (*v == '@' || *v == '<') ? *v++ : 0;
        if (!literal) {
            char *p;
            while ((p = strrchr(v, ';'))) {
                if (!strncmp(p + 1, "type=", 5)) ctype = p + 6;
                else if (!strncmp(p + 1, "filename=", 9)) filename = p + 10;
                else break;
                *p = 0;
            }
        }
        char *data = v;
        size_t n = strlen(v);
        if (kind) data = read_input(v, i, &n);
        if (kind == '@') {
            if (!filename) filename = strrchr(v, '/') ? strrchr(v, '/') + 1 : v;
            if (!ctype) ctype = guess_type(filename);
        }
        buf_str(body, "--");
        buf_str(body, mark);
        buf_str(body, "\r\nContent-Disposition: form-data; name=\"");
        buf_str(body, s);
        buf_str(body, "\"");
        if (filename) {
            buf_str(body, "; filename=\"");
            buf_str(body, filename);
            buf_str(body, "\"");
        }
        if (ctype) {
            buf_str(body, "\r\nContent-Type: ");
            buf_str(body, ctype);
        }
        buf_str(body, "\r\n\r\n");
        buf_add(body, data, n);
        buf_str(body, "\r\n");
        if (kind && strcmp(v, "-")) free(data);
        free(s);
    }
    buf_str(body, "--");
    buf_str(body, mark);
    buf_str(body, "--\r\n");
}
