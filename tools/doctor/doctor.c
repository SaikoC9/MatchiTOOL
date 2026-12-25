/* matchi-doctor: read-only diagnostics, prints JSON. */
#define _GNU_SOURCE
#include <ctype.h>
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <fnmatch.h>
#include <netdb.h>
#include <arpa/inet.h>
#include <netinet/in.h>
#include <poll.h>
#include <signal.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <sys/types.h>
#include <sys/vfs.h>
#include <sys/wait.h>
#include <time.h>
#include <unistd.h>

#define VERSION "matchi-doctor 2.0 (MatchiTOOL)"
#define COPYRIGHT "Copyright (c) 2026 SaikoC9"
#ifdef __aarch64__
#define ARCH "arm64"
#else
#define ARCH "amd64"
#endif
#define GETPROP "/system/bin/getprop"
#define WANT_PLATFORM "ums9620"
#define DEFAULT_PORTS "8080,80,9090,9999"
#define MIN_CERTS 20
#define MAX_REGULATORS 64

static void *xrealloc(void *p, size_t n) {
    p = realloc(p, n ? n : 1);
    if (!p) { fputs("matchi-doctor: out of memory\n", stderr); exit(1); }
    return p;
}
static char *xstrdup(const char *s) {
    size_t n = strlen(s) + 1;
    return memcpy(xrealloc(NULL, n), s, n);
}
static char *fmt(const char *f, ...) {
    va_list a;
    char *s;
    va_start(a, f);
    if (vasprintf(&s, f, a) < 0) exit(1);
    va_end(a);
    return s;
}
#define APPEND(s, ...) ((s) = fmt("%s%s", (s), fmt(__VA_ARGS__)))

typedef struct { char **v; int n; } List;
static void push(List *l, const char *s) {
    l->v = xrealloc(l->v, (l->n + 1) * sizeof *l->v);
    l->v[l->n++] = xstrdup(s);
}
static int cmp_str(const void *a, const void *b) { return strcmp(*(char *const *)a, *(char *const *)b); }
static void sort(List *l) { if (l->n) qsort(l->v, l->n, sizeof *l->v, cmp_str); }
static char *join(const List *l, const char *sep) {
    char *s = "";
    for (int i = 0; i < l->n; i++) APPEND(s, "%s%s", i ? sep : "", l->v[i]);
    return s;
}

typedef enum { J_NULL, J_BOOL, J_INT, J_STR, J_ARR, J_OBJ } Kind;
typedef struct J { Kind k; long long i; const char *s, *key; struct J **v; int n; } J;
static J *jnew(Kind k) {
    J *j = xrealloc(NULL, sizeof *j);
    memset(j, 0, sizeof *j);
    j->k = k;
    return j;
}
static J *jint(long long i) { J *j = jnew(J_INT); j->i = i; return j; }
static J *jbool(int b) { J *j = jnew(J_BOOL); j->i = b; return j; }
static J *jstr(const char *s) { J *j = jnew(J_STR); j->s = xstrdup(s); return j; }
static J *jadd(J *to, const char *key, J *x) {
    x->key = key ? xstrdup(key) : NULL;
    to->v = xrealloc(to->v, (to->n + 1) * sizeof *to->v);
    to->v[to->n++] = x;
    return to;
}
static int cmp_key(const void *a, const void *b) { return strcmp((*(J *const *)a)->key, (*(J *const *)b)->key); }
static void jsort(J *o) { if (o->n) qsort(o->v, o->n, sizeof *o->v, cmp_key); }

static int utf8_len(const unsigned char *s) {
    if (s[0] < 0x80) return 1;
    int n = s[0] >= 0xC2 && s[0] <= 0xDF ? 2 : s[0] >= 0xE0 && s[0] <= 0xEF ? 3 : s[0] >= 0xF0 && s[0] <= 0xF4 ? 4 : 0;
    for (int i = 1; i < n; i++)
        if ((s[i] & 0xC0) != 0x80) return 0;
    if ((s[0] == 0xE0 && s[1] < 0xA0) || (s[0] == 0xED && s[1] > 0x9F) ||
        (s[0] == 0xF0 && s[1] < 0x90) || (s[0] == 0xF4 && s[1] > 0x8F)) return 0;
    return n;
}
static void put_string(FILE *o, const char *str) {
    const unsigned char *s = (const unsigned char *)str;
    fputc('"', o);
    while (*s) {
        int n = utf8_len(s);
        if (!n) { fputs("\\ufffd", o); s++; continue; }
        if (n == 3 && s[0] == 0xE2 && s[1] == 0x80 && (s[2] == 0xA8 || s[2] == 0xA9)) {
            fprintf(o, "\\u202%c", s[2] == 0xA8 ? '8' : '9');
        } else if (n > 1) fwrite(s, 1, n, o);
        else if (*s == '"' || *s == '\\') fprintf(o, "\\%c", *s);
        else if (*s == '\n') fputs("\\n", o);
        else if (*s == '\r') fputs("\\r", o);
        else if (*s == '\t') fputs("\\t", o);
        else if (*s == '\b') fputs("\\b", o);
        else if (*s == '\f') fputs("\\f", o);
        else if (*s < 0x20 || *s == '<' || *s == '>' || *s == '&') fprintf(o, "\\u%04x", *s);
        else fputc(*s, o);
        s += n;
    }
    fputc('"', o);
}
static void newline(FILE *o, int depth) {
    fputc('\n', o);
    while (depth--) fputs("  ", o);
}
static void put_json(FILE *o, const J *j, int pretty, int depth) {
    switch (j->k) {
    case J_NULL: fputs("null", o); break;
    case J_BOOL: fputs(j->i ? "true" : "false", o); break;
    case J_INT: fprintf(o, "%lld", j->i); break;
    case J_STR: put_string(o, j->s); break;
    default:
        fputc(j->k == J_ARR ? '[' : '{', o);
        for (int i = 0; i < j->n; i++) {
            if (i) fputc(',', o);
            if (pretty) newline(o, depth + 1);
            if (j->k == J_OBJ) {
                put_string(o, j->v[i]->key);
                fputs(pretty ? ": " : ":", o);
            }
            put_json(o, j->v[i], pretty, depth + 1);
        }
        if (pretty && j->n) newline(o, depth);
        fputc(j->k == J_ARR ? ']' : '}', o);
    }
}

static struct {
    const char *root, *files, *conf, *sendat, *router, *tls;
    int ports[64], nports, at_secs, net_secs;
    List hash_names, hash_sums, skip;
} cfg;

static const char *P(const char *path) { return fmt("%s%s", cfg.root, path); }

static char *err_text(const char *op, const char *path, int e) {
    char *m = xstrdup(strerror(e));
    m[0] = tolower((unsigned char)m[0]);
    return fmt("%s %s: %s", op, path, m);
}

static char *read_file(const char *path, size_t *len, char **err) {
    int fd = open(path, O_RDONLY | O_CLOEXEC);
    if (fd < 0) {
        if (err) *err = err_text("open", path, errno);
        return NULL;
    }
    char *b = NULL;
    size_t n = 0, cap = 0;
    for (;;) {
        if (cap - n < 4096) b = xrealloc(b, (cap = cap * 2 + 8192) + 1);
        ssize_t r = read(fd, b + n, cap - n);
        if (r < 0 && errno == EINTR) continue;
        if (r < 0) {
            int e = errno;
            if (err) *err = err_text("read", path, e);
            close(fd);
            free(b);
            errno = e;
            return NULL;
        }
        if (!r) break;
        n += r;
    }
    close(fd);
    b[n] = 0;
    if (len) *len = n;
    return b;
}

static char *trim(char *s) {
    while (isspace((unsigned char)*s)) s++;
    size_t n = strlen(s);
    while (n && isspace((unsigned char)s[n - 1])) s[--n] = 0;
    return s;
}

static char *read_text(const char *path, int *missing) {
    errno = 0;
    char *b = read_file(path, NULL, NULL);
    if (missing) *missing = !b && errno == ENOENT;
    return b ? trim(b) : NULL;
}

static int parse_int(const char *s, long long *out) {
    char *end;
    if (!*s || isspace((unsigned char)*s)) return 0;
    errno = 0;
    *out = strtoll(s, &end, 10);
    return !*end && !errno;
}
static int read_int(const char *path, long long *out) {
    char *s = read_text(path, NULL);
    return s && parse_int(s, out);
}

static List list_dir(const char *dir, int *err) {
    List l = {0};
    DIR *d = opendir(dir);
    if (err) *err = d ? 0 : errno;
    if (!d) return l;
    struct dirent *e;
    while ((e = readdir(d)))
        if (strcmp(e->d_name, ".") && strcmp(e->d_name, "..")) push(&l, e->d_name);
    closedir(d);
    sort(&l);
    return l;
}
static List glob_dir(const char *dir, const char *pattern) {
    List all = list_dir(dir, NULL), l = {0};
    for (int i = 0; i < all.n; i++)
        if (!fnmatch(pattern, all.v[i], 0)) push(&l, fmt("%s/%s", dir, all.v[i]));
    return l;
}
static const char *base(const char *p) {
    const char *s = strrchr(p, '/');
    return s ? s + 1 : p;
}
static long trailing_num(const char *p) {
    size_t n = strlen(p), i = n;
    while (i && isdigit((unsigned char)p[i - 1])) i--;
    return i < n ? strtol(p + i, NULL, 10) : -1;
}
static int cmp_num(const void *a, const void *b) {
    const char *x = *(char *const *)a, *y = *(char *const *)b;
    long i = trailing_num(base(x)), j = trailing_num(base(y));
    return i != j ? (i < j ? -1 : 1) : strcmp(x, y);
}
static List glob_by_number(const char *dir, const char *pattern) {
    List l = glob_dir(dir, pattern);
    if (l.n) qsort(l.v, l.n, sizeof *l.v, cmp_num);
    return l;
}

static long long now_ms(void) {
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return t.tv_sec * 1000LL + t.tv_nsec / 1000000;
}

typedef struct { int code, timed_out, exec_errno; size_t n; char out[16384]; } Run;

/* streams: 1 stdout, 2 stderr, 3 both; keep_fd stays open in the child */
static void run_cmd(Run *r, char *const argv[], int timeout_ms, int streams, int keep_fd) {
    int out[2], err[2];
    memset(r, 0, sizeof *r);
    r->code = -1;
    if (pipe2(out, O_CLOEXEC)) { r->exec_errno = errno; return; }
    if (pipe2(err, O_CLOEXEC)) { r->exec_errno = errno; close(out[0]); close(out[1]); return; }
    pid_t pid = fork();
    if (pid == 0) {
        int null = open("/dev/null", O_RDWR);
        setpgid(0, 0);
        dup2(null, 0);
        dup2(streams & 1 ? out[1] : null, 1);
        dup2(streams & 2 ? out[1] : null, 2);
        if (keep_fd >= 0) fcntl(keep_fd, F_SETFD, 0);
        execv(argv[0], argv);
        int e = errno;
        if (write(err[1], &e, sizeof e) < 0) _exit(126);
        _exit(127);
    }
    close(out[1]);
    close(err[1]);
    if (pid < 0) {
        r->exec_errno = errno;
    } else {
        long long end = now_ms() + timeout_ms;
        for (;;) {
            long long left = end - now_ms();
            struct pollfd p = { out[0], POLLIN, 0 };
            if (left <= 0) { r->timed_out = 1; break; }
            int k = poll(&p, 1, (int)left);
            if (k < 0 && errno == EINTR) continue;
            if (k <= 0) continue;
            char tmp[4096];
            ssize_t got = read(out[0], tmp, sizeof tmp);
            if (got <= 0) break;
            size_t room = sizeof r->out - 1 - r->n;
            size_t take = (size_t)got < room ? (size_t)got : room;
            memcpy(r->out + r->n, tmp, take);
            r->n += take;
        }
        int status = 0;
        while (!r->timed_out && waitpid(pid, &status, WNOHANG) == 0) {
            if (now_ms() >= end) r->timed_out = 1;
            else usleep(2000);
        }
        if (r->timed_out) {
            kill(-pid, SIGKILL);
            kill(pid, SIGKILL);
            waitpid(pid, &status, 0);
        } else if (WIFEXITED(status)) {
            r->code = WEXITSTATUS(status);
        }
        int e;
        if (read(err[0], &e, sizeof e) == sizeof e) r->exec_errno = e;
    }
    close(out[0]);
    close(err[0]);
}

static char *getprop(const char *key) {
    char *argv[] = { GETPROP, (char *)key, NULL };
    static Run r;
    run_cmd(&r, argv, 2000, 1, -1);
    if (r.exec_errno || r.timed_out || r.code) return NULL;
    return xstrdup(trim(r.out));
}
static const char *prop(const char *key) {
    char *v = getprop(key);
    return v ? v : "";
}

typedef struct { const char *id, *title, *status, *detail, *hint; J *data; } Check;
#define OK "ok"
#define WARN "warn"
#define FAIL "fail"
#define SKIP "skip"
#define SET(st, ...) (c->status = (st), c->detail = fmt(__VA_ARGS__))

static void check_root(Check *c) {
    unsigned uid = geteuid();
    c->data = jadd(jnew(J_OBJ), "uid", jint(uid));
    if (!uid) { SET(OK, "running as uid 0"); return; }
    SET(FAIL, "running as uid %u, not root", uid);
    c->hint = "Start matchi-doctor through su, and allow MatchiTOOL in your root manager.";
}

static void check_selinux(Check *c) {
    char *err = NULL;
    char *b = read_file(P("/sys/fs/selinux/enforce"), NULL, &err);
    if (!b) {
        struct stat st;
        if (stat(P("/sys/fs/selinux"), &st)) SET(SKIP, "SELinux is not enabled in this kernel");
        else SET(WARN, "could not read the SELinux mode: %s", err);
        return;
    }
    char *v = trim(b);
    if (!strcmp(v, "0")) {
        SET(OK, "Permissive (nothing blocks a root program; this can change after a firmware update)");
        c->data = jadd(jnew(J_OBJ), "mode", jstr("permissive"));
    } else if (!strcmp(v, "1")) {
        SET(OK, "Enforcing");
        c->hint = "With SELinux enforcing a root program can be denied; watch the log for avc lines.";
        c->data = jadd(jnew(J_OBJ), "mode", jstr("enforcing"));
    } else SET(WARN, "unexpected value \"%s\" in /sys/fs/selinux/enforce", v);
}

static int meminfo_kb(const char *text, const char *key, long long *out) {
    size_t k = strlen(key);
    for (const char *p = text; p; p = strchr(p, '\n'), p = p ? p + 1 : NULL) {
        while (*p == ' ' || *p == '\t') p++;
        if (strncmp(p, key, k)) continue;
        const char *q = p + k;
        while (*q == ' ' || *q == '\t') q++;
        if (*q++ != ':') continue;
        while (*q == ' ' || *q == '\t') q++;
        size_t n = strcspn(q, " \t\r\n");
        return parse_int(strndup(q, n), out);
    }
    return 0;
}

static void check_memory(Check *c) {
    char *err = NULL;
    char *b = read_file(P("/proc/meminfo"), NULL, &err);
    if (!b) { SET(WARN, "could not read /proc/meminfo: %s", err); return; }
    long long total = 0, avail = 0;
    if (!meminfo_kb(b, "MemTotal", &total) || !meminfo_kb(b, "MemAvailable", &avail) || total <= 0) {
        SET(WARN, "MemTotal or MemAvailable is missing from /proc/meminfo");
        return;
    }
    double pct = (double)avail * 100 / (double)total;
    c->data = jnew(J_OBJ);
    jadd(c->data, "available_kb", jint(avail));
    jadd(c->data, "free_percent", jint((long long)(pct + 0.5)));
    jadd(c->data, "total_kb", jint(total));
    c->detail = fmt("free memory %.0f%% (%lld MB of %lld MB)", pct, avail / 1024, total / 1024);
    if (pct < 5) {
        c->status = FAIL;
        APPEND(c->detail, " - memory exhausted");
        c->hint = "Stop unused tools and reboot; the kernel will kill apps.";
    } else if (pct < 10) {
        c->status = WARN;
        APPEND(c->detail, " - system under pressure");
        c->hint = "Close extra tools and plugins.";
    } else c->status = OK;
}

static int pct_used(uint64_t used, uint64_t avail) {
    uint64_t t = used + avail;
    return t ? (int)((used * 100 + t - 1) / t) : 0;
}

/* splits line on blanks in place */
static int fields(char *line, char **f, int max) {
    int n = 0;
    char *save;
    for (char *t = strtok_r(line, " \t\r", &save); t && n < max; t = strtok_r(NULL, " \t\r", &save)) f[n++] = t;
    return n;
}

static void check_storage(Check *c) {
    const char *path = P("/data");
    struct statfs st;
    if (statfs(path, &st)) {
        char *m = xstrdup(strerror(errno));
        m[0] = tolower((unsigned char)m[0]);
        SET(WARN, "could not read /data: %s", m);
        return;
    }
    uint64_t blocks = st.f_blocks, bfree = st.f_bfree, files = st.f_files, ffree = st.f_ffree;
    int space = pct_used(blocks > bfree ? blocks - bfree : 0, st.f_bavail);
    int inodes = pct_used(files > ffree ? files - ffree : 0, ffree);
    uint64_t free_mb = (uint64_t)st.f_bavail * (uint64_t)st.f_bsize / (1024 * 1024);
    const char *opts = "";
    char *m = read_file(P("/proc/mounts"), NULL, NULL), *save;
    for (char *l = m ? strtok_r(m, "\n", &save) : NULL; l && !*opts; l = strtok_r(NULL, "\n", &save)) {
        char *f[4];
        if (fields(l, f, 4) == 4 && !strcmp(f[1], "/data")) opts = f[3];
    }
    int ro = 0;
    char *copy = xstrdup(opts), *s2;
    for (char *o = strtok_r(copy, ",", &s2); o; o = strtok_r(NULL, ",", &s2))
        if (!strcmp(o, "ro")) ro = 1;
    c->data = jnew(J_OBJ);
    jadd(c->data, "free_mb", jint(free_mb));
    jadd(c->data, "inodes_used_percent", jint(inodes));
    jadd(c->data, "read_only", jbool(ro));
    jadd(c->data, "space_used_percent", jint(space));
    c->detail = fmt("/data options %s; space %d%% used (%llu MB free); inodes %d%% used",
                    *opts ? opts : "?", space, (unsigned long long)free_mb, inodes);
    if (ro) {
        c->status = FAIL;
        APPEND(c->detail, " - /data is READ-ONLY");
        c->hint = "A filesystem error remounted /data read-only: reboot. Settings, plugins and boot.sh cannot be saved until it is writable.";
    } else if (space >= 95 || inodes >= 95) {
        c->status = WARN;
        APPEND(c->detail, " - almost full");
        c->hint = "Free space (logs, old files); a full /data breaks settings and root.";
    } else c->status = OK;
}

static char *bundle;
static size_t bundle_len;

static void bundle_add(const char *p, size_t n) {
    bundle = xrealloc(bundle, bundle_len + n + 1);
    memcpy(bundle + bundle_len, p, n);
    bundle_len += n;
}

static int der_ok(const unsigned char *d, size_t n) {
    if (n < 4 || d[0] != 0x30) return 0;
    size_t len = d[1], head = 2;
    if (len & 0x80) {
        int k = len & 0x7f;
        if (k < 1 || k > 3 || n < (size_t)2 + k) return 0;
        len = 0;
        for (int i = 0; i < k; i++) len = len << 8 | d[2 + i];
        head += k;
    }
    return len > 64 && head + len == n;
}

static int b64val(int c) {
    static const char *t = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    const char *p = c ? strchr(t, c) : NULL;
    return p ? (int)(p - t) : -1;
}

static int add_pem(const char *b) {
    static const char *BEG = "-----BEGIN CERTIFICATE-----", *END = "-----END CERTIFICATE-----";
    int added = 0;
    while ((b = strstr(b, BEG))) {
        const char *body = b + strlen(BEG), *end = strstr(body, END);
        if (!end) break;
        unsigned char *d = xrealloc(NULL, end - body + 4);
        size_t n = 0;
        unsigned acc = 0;
        int bits = 0, bad = 0;
        for (const char *p = body; p < end; p++) {
            if (isspace((unsigned char)*p) || *p == '=') continue;
            int v = b64val(*p);
            if (v < 0) { bad = 1; break; }
            acc = acc << 6 | v;
            if ((bits += 6) >= 8) d[n++] = acc >> (bits -= 8);
        }
        if (!bad && der_ok(d, n)) {
            bundle_add(b, end + strlen(END) - b);
            bundle_add("\n", 1);
            added = 1;
        }
        free(d);
        b = end;
    }
    return added;
}

static void add_der(const unsigned char *d, size_t n) {
    static const char *t = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    bundle_add("-----BEGIN CERTIFICATE-----\n", 28);
    for (size_t i = 0, col = 0; i < n; i += 3) {
        unsigned v = d[i] << 16 | (i + 1 < n ? d[i + 1] << 8 : 0) | (i + 2 < n ? d[i + 2] : 0);
        char q[4] = { t[v >> 18], t[v >> 12 & 63], i + 1 < n ? t[v >> 6 & 63] : '=', i + 2 < n ? t[v & 63] : '=' };
        bundle_add(q, 4);
        if ((col += 4) == 64 || i + 3 >= n) { bundle_add("\n", 1); col = 0; }
    }
    bundle_add("-----END CERTIFICATE-----\n", 26);
}

static int ca_usable;

static void check_ca(Check *c) {
    static const char *dirs[] = { "/apex/com.android.conscrypt/cacerts", "/system/etc/security/cacerts" };
    const char *dir = NULL;
    List names = {0};
    for (int i = 0; i < 2 && !dir; i++) {
        List all = list_dir(P(dirs[i]), NULL), files = {0};
        for (int k = 0; k < all.n; k++) {
            struct stat st;
            if (!lstat(P(fmt("%s/%s", dirs[i], all.v[k])), &st) && !S_ISDIR(st.st_mode)) push(&files, all.v[k]);
        }
        if (files.n) { dir = dirs[i]; names = files; }
    }
    if (!dir) {
        SET(FAIL, "no CA certificate folder found (/apex/com.android.conscrypt/cacerts or /system/etc/security/cacerts)");
        c->hint = "Without a CA store, https from curl and from programs run by plugins fails with an unknown-CA error.";
        return;
    }
    int good = 0, bad = 0;
    for (int i = 0; i < names.n; i++) {
        size_t n = 0;
        char *b = read_file(P(fmt("%s/%s", dir, names.v[i])), &n, NULL);
        if (!b) bad++;
        else if (add_pem(b)) good++;
        else if (der_ok((unsigned char *)b, n)) { add_der((unsigned char *)b, n); good++; }
        else bad++;
        free(b);
    }
    c->data = jnew(J_OBJ);
    jadd(c->data, "dir", jstr(dir));
    jadd(c->data, "read", jint(good));
    jadd(c->data, "unreadable", jint(bad));
    c->detail = fmt("%d certificates read from %s", good, dir);
    if (bad) APPEND(c->detail, " (%d files could not be read)", bad);
    if (!good) {
        c->status = FAIL;
        c->hint = "The folder exists but no certificate in it could be read.";
        return;
    }
    ca_usable = 1;
    if (good < MIN_CERTS) {
        c->status = WARN;
        c->hint = fmt("Only %d certificates: the store looks cut down, and https to some sites will fail.", good);
    } else c->status = OK;
}

static char *curl_path(void) {
    if (*cfg.files) return fmt("%s/curl", cfg.files);
    char self[4096];
    ssize_t n = readlink("/proc/self/exe", self, sizeof self - 1);
    if (n <= 0) return "./curl";
    self[n] = 0;
    char *s = strrchr(self, '/');
    if (s) *s = 0;
    return fmt("%s/curl", self);
}

static int memfd(const char *p, size_t n) {
    int fd = syscall(SYS_memfd_create, "cacert", 1u /* MFD_CLOEXEC */);
    if (fd < 0) return -1;
    while (n) {
        ssize_t w = write(fd, p, n);
        if (w <= 0) { close(fd); return -1; }
        p += w;
        n -= w;
    }
    return fd;
}

/* last "curl:" line, or the whole output squeezed */
static const char *curl_error(char *out) {
    char *e = NULL;
    for (char *p = out; (p = strstr(p, "curl: (")); p++) e = p;
    if (!e) return "no error text";
    e[strcspn(e, "\r\n")] = 0;
    return e;
}

static void check_tls(Check *c) {
    if (!ca_usable) { SET(SKIP, "no CA store was read, so there is nothing to test with"); return; }
    char *curl = curl_path();
    if (access(curl, X_OK)) {
        SET(SKIP, "curl is missing or not executable (%s)", curl);
        c->hint = "Restart the MatchiTOOL host so the app copies curl again.";
        return;
    }
    int fd = memfd(bundle, bundle_len);
    if (fd < 0) { SET(WARN, "could not hold the CA bundle in memory: %s", strerror(errno)); return; }
    char *argv[] = { curl, "-q", "-sS", "-v", "-I", "-g", "--noproxy", "*", "--tlsv1.2",
                     "--cacert", fmt("/proc/self/fd/%d", fd),
                     "--connect-timeout", fmt("%d", cfg.net_secs), "--max-time", fmt("%d", cfg.net_secs * 2),
                     "-o", "/dev/null", fmt("https://%s/", cfg.tls), NULL };
    unsetenv("SSL_CERT_DIR");
    static Run r;
    run_cmd(&r, argv, cfg.net_secs * 2000 + 2000, 2, fd);
    close(fd);
    if (r.exec_errno) { SET(WARN, "could not run curl: %s", strerror(r.exec_errno)); return; }
    char *used = strstr(r.out, "SSL connection using TLSv");
    if (r.code == 60) {
        int dates = strstr(r.out, "expired") || strstr(r.out, "not yet valid");
        SET(FAIL, "the server certificate was not accepted by the device's CA store: %s", curl_error(r.out));
        c->hint = dates ? "The certificate is outside its dates. Set the correct date and time on the device."
                        : "The device store does not know this issuer, or the name does not match.";
    } else if (r.code == 77) {
        SET(WARN, "curl could not read the CA bundle: %s", curl_error(r.out));
    } else if (used) {
        used += strlen("SSL connection using TLSv");
        char *ver = fmt("TLS %.*s", (int)strspn(used, "0123456789."), used);
        SET(OK, "%s handshake with %s verified against the device's CA store", ver, cfg.tls);
        c->data = jnew(J_OBJ);
        jadd(c->data, "addr", jstr(cfg.tls));
        jadd(c->data, "version", jstr(ver));
    } else {
        SET(WARN, "could not connect to %s: %s", cfg.tls, r.timed_out ? "timed out" : curl_error(r.out));
        c->hint = "No route, no DNS or no mobile data. Not a CA problem.";
    }
}

static int wait_fd(int fd, short ev, long long end) {
    for (;;) {
        long long left = end - now_ms();
        struct pollfd p = { fd, ev, 0 };
        if (left <= 0) return 0;
        int k = poll(&p, 1, (int)left);
        if (k > 0) return 1;
        if (k < 0 && errno != EINTR) return 0;
    }
}

/* status code, 0 if nothing connected, -1 if the port is open without HTTP */
static int http_status(const char *host, int port) {
    struct addrinfo hint = { .ai_socktype = SOCK_STREAM }, *list, *a;
    long long end = now_ms() + cfg.net_secs * 1000LL;
    if (getaddrinfo(host, fmt("%d", port), &hint, &list)) return 0;
    int fd = -1;
    for (a = list; a && fd < 0; a = a->ai_next) {
        int s = socket(a->ai_family, a->ai_socktype | SOCK_NONBLOCK | SOCK_CLOEXEC, a->ai_protocol);
        if (s < 0) continue;
        int ok = !connect(s, a->ai_addr, a->ai_addrlen);
        if (!ok && errno == EINPROGRESS && wait_fd(s, POLLOUT, end)) {
            int e = 0;
            socklen_t len = sizeof e;
            ok = !getsockopt(s, SOL_SOCKET, SO_ERROR, &e, &len) && !e;
        }
        if (ok) fd = s; else close(s);
    }
    freeaddrinfo(list);
    if (fd < 0) return 0;
    end = now_ms() + cfg.net_secs * 1000LL;
    char *req = fmt("GET / HTTP/1.0\r\nHost: %s\r\nConnection: close\r\n\r\n", host);
    size_t left = strlen(req);
    while (left) {
        if (!wait_fd(fd, POLLOUT, end)) { close(fd); return 0; }
        ssize_t w = send(fd, req, left, MSG_NOSIGNAL);
        if (w <= 0) { close(fd); return 0; }
        req += w;
        left -= w;
    }
    char line[513];
    size_t n = 0;
    while (n < 512 && !memchr(line, '\n', n) && wait_fd(fd, POLLIN, end)) {
        ssize_t got = recv(fd, line + n, 512 - n, 0);
        if (got < 0 && errno == EAGAIN) continue;
        if (got <= 0) break;
        n += got;
    }
    close(fd);
    line[n] = 0;
    line[strcspn(line, "\n")] = 0;
    char *f[3];
    long long code;
    if (fields(line, f, 3) < 2 || strncmp(f[0], "HTTP/", 5) || !parse_int(f[1], &code)) return -1;
    return code > 0 ? (int)code : -1;
}

static const char *host_port(const char *host, int port) {
    return fmt(strchr(host, ':') ? "[%s]:%d" : "%s:%d", host, port);
}

static void check_router(Check *c) {
    const char *open_no_http = NULL;
    for (int i = 0; i < cfg.nports; i++) {
        int port = cfg.ports[i], code = http_status(cfg.router, port);
        if (code > 0) {
            SET(OK, "the router answers HTTP on %s (status %d)", host_port(cfg.router, port), code);
            if (port != cfg.ports[0]) APPEND(c->detail, " - not on %d; the app tries the other usual ports too", cfg.ports[0]);
            c->data = jnew(J_OBJ);
            jadd(c->data, "host", jstr(cfg.router));
            jadd(c->data, "http_status", jint(code));
            jadd(c->data, "port", jint(port));
            return;
        }
        if (code < 0 && !open_no_http) open_no_http = host_port(cfg.router, port);
    }
    if (open_no_http) SET(WARN, "%s is open but did not answer with HTTP", open_no_http);
    else {
        List p = {0};
        for (int i = 0; i < cfg.nports; i++) push(&p, fmt("%d", cfg.ports[i]));
        SET(WARN, "no web server answered on %s ports %s", cfg.router, join(&p, ", "));
    }
    c->hint = "Check the router address; if the router page uses another port, give the gateway as host:port in the app.";
}

static char *read_pin(const char *conf, int slot) {
    char *b = read_file(conf, NULL, NULL), *save, *pin = "";
    for (char *l = b ? strtok_r(b, "\n", &save) : NULL; l; l = strtok_r(NULL, "\n", &save)) {
        char *line = trim(l), *eq = strchr(line, '=');
        long long n;
        if (*line == '#' || !eq) continue;
        *eq = 0;
        if (parse_int(trim(line), &n) && n == slot) pin = trim(eq + 1);
    }
    return pin;
}

static char *holder(const char *path) {
    List procs = list_dir(P("/proc"), NULL);
    for (int i = 0; i < procs.n; i++) {
        long long pid;
        if (!parse_int(procs.v[i], &pid) || pid == getpid()) continue;
        const char *dir = P(fmt("/proc/%s", procs.v[i]));
        char *comm = read_text(fmt("%s/comm", dir), NULL);
        if (!comm) comm = "";
        if (!strcmp(comm, "sendat") || !strcmp(comm, "skat")) continue;
        List fds = list_dir(fmt("%s/fd", dir), NULL);
        for (int k = 0; k < fds.n; k++) {
            char target[512];
            ssize_t n = readlink(fmt("%s/fd/%s", dir, fds.v[k]), target, sizeof target - 1);
            if (n < 0) continue;
            target[n] = 0;
            if (!strcmp(target, path)) return fmt("%s (pid %lld)", *comm ? comm : "?", pid);
        }
    }
    return NULL;
}

static const char *known_holder(const char *path) {
    if (!strcmp(path, "/dev/stty_nr28")) return "cplog_svc";
    if (!strcmp(path, "/dev/stty_nr31")) return "engpc";
    if (!strncmp(path, "/dev/stty_nr", 12) && path[12] >= '0' && path[12] <= '5' && !path[13]) return "urild";
    return NULL;
}

/* the port skat would pick with no -d, so it can be checked before it is used */
static const char *default_port(void) {
    static const char *list[] = { "/dev/stty_nr6", "/dev/stty_lte0", "/dev/smd11", "/dev/smd7", "/dev/ttyUSB2", "/dev/stty_nr0" };
    const char *env = getenv("SENDAT_DEV0");
    if (env && *env) return env;
    struct stat st;
    for (size_t i = 0; i < sizeof list / sizeof *list; i++)
        if (!stat(P(list[i]), &st)) return list[i];
    return "";
}

static void check_at(Check *c) {
    c->data = jadd(jnew(J_OBJ), "slot1", jstr("skipped: the F50 has one SIM slot, and a write to slot 1 reaches the RIL"));
    const char *skat = cfg.sendat;
    if (!*skat) { SET(SKIP, "no skat path was given (use -files or -sendat)"); return; }
    struct stat st;
    if (stat(skat, &st) || S_ISDIR(st.st_mode) || !(st.st_mode & 0111)) {
        SET(FAIL, "skat is missing or not executable (%s)", skat);
        c->hint = "Restart the MatchiTOOL host so the app copies skat again.";
        return;
    }
    char *secs = fmt("%d", cfg.at_secs);
    const char *pin = read_pin(cfg.conf, 0), *env = getenv("SENDAT_DEV0");
    const char *kind = "pinned";
    if (env && *env) pin = env; /* skat puts the variable before the file */
    else if (!*pin) pin = default_port(), kind = "default";
    const char *port = "the default port for slot 0";
    char *argv[] = { (char *)skat, "-n", "0", "-c", "AT", "-t", secs, NULL };
    if (*pin) {
        if (stat(P(pin), &st)) {
            SET(FAIL, "the %s port %s does not exist", kind, pin);
            c->hint = "Run skat -probe on the device and pin a port that answers (sendat.conf: 0=/dev/...).";
            return;
        }
        char *who = holder(pin);
        const char *why = who ? fmt("held by %s", who)
                        : known_holder(pin) ? fmt("normally held by %s", known_holder(pin)) : NULL;
        jadd(c->data, "port", jstr(pin));
        if (why) {
            SET(WARN, "the %s port %s is %s; not touched", kind, pin, why);
            c->hint = "Pin a free port that answers AT (skat -probe); writing to a port the RIL reads can drop mobile data.";
            return;
        }
        argv[1] = "-d";
        argv[2] = (char *)pin;
        port = pin;
    }
    static Run r;
    long long start = now_ms();
    run_cmd(&r, argv, (cfg.at_secs + 2) * 1000, 3, -1);
    long long ms = now_ms() - start;
    jadd(c->data, "ms", jint(ms));
    r.out[r.n < 512 ? r.n : 512] = 0;
    char *out = trim(r.out);
    char *last = strrchr(out, '\n');
    last = trim(xstrdup(last ? last + 1 : out));
    if (r.exec_errno) SET(FAIL, "could not run skat: %s", err_text("fork/exec", skat, r.exec_errno));
    else if (r.timed_out) SET(FAIL, "could not run skat: skat did not finish within %d s", cfg.at_secs + 2);
    else if (!r.code && !strcmp(last, "OK")) SET(OK, "the modem answered OK on %s (%lld ms)", port, ms);
    else if (r.code == 3) {
        SET(FAIL, "no answer from the modem on %s within %s s", port, secs);
        c->hint = "Check that the port answers AT (skat -probe) and that no other program is reading it.";
    } else {
        List words = {0};
        char *save;
        for (char *w = strtok_r(out, " \t\r\n\v\f", &save); w; w = strtok_r(NULL, " \t\r\n\v\f", &save)) push(&words, w);
        SET(FAIL, "no OK from the modem on %s (exit %d): %s", port, r.code, words.n ? join(&words, " ") : "no output");
    }
}

typedef struct { uint32_t h[8]; uint64_t len; unsigned char buf[64]; } Sha;
#define ROR(x, n) ((x) >> (n) | (x) << (32 - (n)))
static void sha_block(Sha *s, const unsigned char *p) {
    static const uint32_t K[64] = {
        0x428a2f98,0x71374491,0xb5c0fbcf,0xe9b5dba5,0x3956c25b,0x59f111f1,0x923f82a4,0xab1c5ed5,0xd807aa98,0x12835b01,0x243185be,0x550c7dc3,0x72be5d74,0x80deb1fe,0x9bdc06a7,0xc19bf174,
        0xe49b69c1,0xefbe4786,0x0fc19dc6,0x240ca1cc,0x2de92c6f,0x4a7484aa,0x5cb0a9dc,0x76f988da,0x983e5152,0xa831c66d,0xb00327c8,0xbf597fc7,0xc6e00bf3,0xd5a79147,0x06ca6351,0x14292967,
        0x27b70a85,0x2e1b2138,0x4d2c6dfc,0x53380d13,0x650a7354,0x766a0abb,0x81c2c92e,0x92722c85,0xa2bfe8a1,0xa81a664b,0xc24b8b70,0xc76c51a3,0xd192e819,0xd6990624,0xf40e3585,0x106aa070,
        0x19a4c116,0x1e376c08,0x2748774c,0x34b0bcb5,0x391c0cb3,0x4ed8aa4a,0x5b9cca4f,0x682e6ff3,0x748f82ee,0x78a5636f,0x84c87814,0x8cc70208,0x90befffa,0xa4506ceb,0xbef9a3f7,0xc67178f2 };
    uint32_t w[64], v[8];
    for (int i = 0; i < 16; i++) w[i] = (uint32_t)p[4*i] << 24 | p[4*i+1] << 16 | p[4*i+2] << 8 | p[4*i+3];
    for (int i = 16; i < 64; i++)
        w[i] = w[i-16] + (ROR(w[i-15], 7) ^ ROR(w[i-15], 18) ^ w[i-15] >> 3) + w[i-7] + (ROR(w[i-2], 17) ^ ROR(w[i-2], 19) ^ w[i-2] >> 10);
    memcpy(v, s->h, sizeof v);
    for (int i = 0; i < 64; i++) {
        uint32_t a = v[0], e = v[4];
        uint32_t t1 = v[7] + (ROR(e, 6) ^ ROR(e, 11) ^ ROR(e, 25)) + ((e & v[5]) ^ (~e & v[6])) + K[i] + w[i];
        uint32_t t2 = (ROR(a, 2) ^ ROR(a, 13) ^ ROR(a, 22)) + ((a & v[1]) ^ (a & v[2]) ^ (v[1] & v[2]));
        memmove(v + 1, v, 7 * sizeof *v);
        v[4] += t1;
        v[0] = t1 + t2;
    }
    for (int i = 0; i < 8; i++) s->h[i] += v[i];
}
static void sha_add(Sha *s, const unsigned char *p, size_t n) {
    while (n) {
        size_t at = s->len % 64, take = 64 - at < n ? 64 - at : n;
        memcpy(s->buf + at, p, take);
        s->len += take;
        p += take;
        n -= take;
        if (s->len % 64 == 0) sha_block(s, s->buf);
    }
}
static void sha_hex(Sha *s, char *out) {
    uint64_t bits = s->len * 8;
    unsigned char pad = 0x80, zero = 0, len[8];
    sha_add(s, &pad, 1);
    while (s->len % 64 != 56) sha_add(s, &zero, 1);
    for (int i = 0; i < 8; i++) len[i] = bits >> (56 - 8 * i);
    sha_add(s, len, 8);
    for (int i = 0; i < 8; i++) sprintf(out + 8 * i, "%08x", s->h[i]);
}

static const char *elf_kind(const unsigned char *h, size_t n) {
    if (n < 20 || memcmp(h, "\x7f" "ELF", 4)) return "not an ELF file";
    return h[4] == 2 && h[18] == 0xB7 && h[19] == 0 ? "arm64 ELF" : "an ELF file for another CPU";
}

static void check_binaries(Check *c) {
    if (!*cfg.files || !cfg.hash_names.n) { SET(SKIP, "no -files folder or no -hash given"); return; }
    List parts = {0};
    J *states = jnew(J_OBJ);
    int bad = 0;
    for (int i = 0; i < cfg.hash_names.n; i++) {
        const char *name = cfg.hash_names.v[i], *state, *part;
        Sha s = { .h = { 0x6a09e667,0xbb67ae85,0x3c6ef372,0xa54ff53a,0x510e527f,0x9b05688c,0x1f83d9ab,0x5be0cd19 } };
        unsigned char buf[65536], head[20] = {0};
        size_t total = 0;
        int zero = 1, failed = 1, fd = open(fmt("%s/%s", cfg.files, name), O_RDONLY | O_CLOEXEC);
        while (fd >= 0) {
            ssize_t r = read(fd, buf, sizeof buf);
            if (r < 0 && errno == EINTR) continue;
            if (r <= 0) { failed = r < 0; break; }
            if (total < sizeof head)
                memcpy(head + total, buf, (size_t)r < sizeof head - total ? (size_t)r : sizeof head - total);
            for (ssize_t k = 0; zero && k < r; k++) zero = !buf[k];
            sha_add(&s, buf, r);
            total += r;
        }
        if (fd >= 0) close(fd);
        char sum[65];
        if (!failed) sha_hex(&s, sum);
        if (failed) { bad++; state = "missing"; part = fmt("%s: missing", name); }
        else if (zero && total) { bad++; state = "zero"; part = fmt("%s: every byte is zero (a copy lost at a reboot)", name); }
        else if (!strcmp(sum, cfg.hash_sums.v[i])) { state = "ok"; part = fmt("%s: ok", name); }
        else {
            bad++;
            state = "mismatch";
            part = fmt("%s: does not match the build (%s, %zu bytes)", name, elf_kind(head, total), total);
        }
        int k = 0;
        while (k < states->n && strcmp(states->v[k]->key, name)) k++;
        if (k < states->n) { states->v[k] = jstr(state); states->v[k]->key = xstrdup(name); }
        else jadd(states, name, jstr(state));
        push(&parts, part);
    }
    jsort(states);
    c->data = jadd(jnew(J_OBJ), "files", states);
    if (bad) {
        SET(FAIL, "%s", join(&parts, "; "));
        c->hint = "Restart the MatchiTOOL host: the app copies a file that does not match the build again.";
    } else SET(OK, "%d files, all match the hash from the build", cfg.hash_names.n);
}

static void check_platform(Check *c) {
    char *board = getprop("ro.board.platform");
    if (!board || !*board) { SET(SKIP, "ro.board.platform could not be read"); return; }
    J *d = jadd(jnew(J_OBJ), "board_platform", jstr(board));
    List parts = {0};
    push(&parts, board);
    const char *v;
    if (*(v = prop("ro.hardware"))) { jadd(d, "hardware", jstr(v)); parts.v[0] = fmt("%s (%s)", board, v); }
    if (*(v = prop("ro.product.model"))) { jadd(d, "model", jstr(v)); push(&parts, v); }
    if (*(v = prop("ro.build.version.release"))) { jadd(d, "android", jstr(v)); push(&parts, fmt("Android %s", v)); }
    char *k = read_text(P("/proc/sys/kernel/osrelease"), NULL);
    if (k && *k) { jadd(d, "kernel", jstr(k)); push(&parts, fmt("kernel %s", k)); }
    jsort(d);
    c->data = d;
    c->detail = join(&parts, ", ");
    if (!strcmp(board, WANT_PLATFORM)) { c->status = OK; return; }
    c->status = WARN;
    APPEND(c->detail, "; the F50 reports " WANT_PLATFORM);
    c->hint = "MatchiTOOL targets the F50.";
}

static char *mhz(double v) {
    char b[64];
    for (int p = 0; p <= 17; p++) {
        snprintf(b, sizeof b, "%.*f", p, v);
        if (strtod(b, NULL) == v) break;
    }
    return xstrdup(b);
}

typedef struct { long long max; int idx; } Cpu;
static int cmp_max(const void *a, const void *b) {
    long long x = ((const Cpu *)a)->max, y = ((const Cpu *)b)->max;
    return (x > y) - (x < y);
}

static void check_cpu(Check *c) {
    List dirs = glob_by_number(P("/sys/devices/system/cpu"), "cpu[0-9]*");
    if (!dirs.n) { SET(SKIP, "no CPU folders under /sys/devices/system/cpu"); return; }
    J *cpus = jnew(J_ARR);
    Cpu *seen = xrealloc(NULL, dirs.n * sizeof *seen);
    List govs = {0};
    int ns = 0, no_freq = 0, bad = 0;
    for (int i = 0; i < dirs.n; i++) {
        long idx = trailing_num(base(dirs.v[i]));
        if (idx < 0) idx = 0;
        int miss = 0;
        char *gov = read_text(fmt("%s/cpufreq/scaling_governor", dirs.v[i]), &miss);
        long long cur, max;
        int cok = read_int(fmt("%s/cpufreq/scaling_cur_freq", dirs.v[i]), &cur);
        int mok = read_int(fmt("%s/cpufreq/cpuinfo_max_freq", dirs.v[i]), &max);
        if (miss) { no_freq++; continue; }
        if (!gov || !cok || !mok) { bad++; continue; }
        int k = 0;
        while (k < govs.n && strcmp(govs.v[k], gov)) k++;
        if (k == govs.n) push(&govs, gov);
        seen[ns++] = (Cpu){ max, (int)idx };
        J *o = jnew(J_OBJ);
        jadd(o, "cpu", jint(idx));
        jadd(o, "cur_khz", jint(cur));
        jadd(o, "governor", jstr(gov));
        jadd(o, "max_khz", jint(max));
        jadd(cpus, NULL, o);
    }
    c->data = jnew(J_OBJ);
    jadd(c->data, "cpus", cpus);
    jadd(c->data, "total", jint(dirs.n));
    jadd(c->data, "unreadable", jint(bad));
    jadd(c->data, "without_cpufreq", jint(no_freq));
    if (!ns) {
        if (bad) SET(WARN, "%d CPUs, cpufreq could not be read", dirs.n);
        else SET(SKIP, "%d CPUs, no cpufreq folders", dirs.n);
        return;
    }
    qsort(seen, ns, sizeof *seen, cmp_max);
    List groups = {0};
    for (int i = 0, k; i < ns; i = k) {
        for (k = i; k < ns && seen[k].max == seen[i].max; k++) {}
        push(&groups, fmt("%d up to %s MHz", k - i, mhz((double)seen[i].max / 1000)));
    }
    sort(&govs);
    SET(OK, "%d CPUs: %s; governor %s", dirs.n, join(&groups, ", "), join(&govs, "/"));
    if (bad || no_freq) {
        APPEND(c->detail, "; %d without readable cpufreq", bad + no_freq);
        if (bad) c->status = WARN;
    }
}

static void check_gpu(Check *c) {
    List all = glob_dir(P("/sys/class/devfreq"), "*"), nodes = {0};
    for (int i = 0; i < all.n; i++)
        if (strcasestr(base(all.v[i]), "gpu")) push(&nodes, all.v[i]);
    if (!nodes.n) { SET(SKIP, "no GPU node under /sys/class/devfreq (%d devfreq nodes)", all.n); return; }
    J *items = jnew(J_ARR);
    List parts = {0};
    c->status = OK;
    for (int i = 0; i < nodes.n; i++) {
        const char *name = base(nodes.v[i]);
        long long hz;
        int ok = read_int(fmt("%s/cur_freq", nodes.v[i]), &hz);
        char *gov = read_text(fmt("%s/governor", nodes.v[i]), NULL);
        J *o = jnew(J_OBJ);
        if (!ok || !gov) {
            c->status = WARN;
            push(&parts, fmt("%s unreadable", name));
            jadd(o, "node", jstr(name));
            jadd(o, "readable", jbool(0));
        } else {
            push(&parts, fmt("%s %s MHz, %s", name, mhz((double)hz / 1e6), gov));
            jadd(o, "cur_hz", jint(hz));
            jadd(o, "governor", jstr(gov));
            jadd(o, "node", jstr(name));
        }
        jadd(items, NULL, o);
    }
    c->detail = join(&parts, "; ");
    c->data = jnew(J_OBJ);
    jadd(c->data, "devfreq_nodes", jint(all.n));
    jadd(c->data, "nodes", items);
}

static void check_thermal(Check *c) {
    List dirs = glob_by_number(P("/sys/class/thermal"), "thermal_zone[0-9]*");
    if (!dirs.n) { SET(SKIP, "no thermal zones under /sys/class/thermal"); return; }
    J *zones = jnew(J_ARR), *unread = jnew(J_ARR);
    List names = {0};
    const char *hot_name = NULL;
    long long hot = 0;
    for (int i = 0; i < dirs.n; i++) {
        const char *name = read_text(fmt("%s/type", dirs.v[i]), NULL);
        if (!name || !*name) name = base(dirs.v[i]);
        long long milli;
        if (!read_int(fmt("%s/temp", dirs.v[i]), &milli)) {
            push(&names, name);
            jadd(unread, NULL, jstr(name));
            continue;
        }
        J *o = jnew(J_OBJ);
        jadd(o, "milli_c", jint(milli));
        jadd(o, "zone", jstr(name));
        jadd(zones, NULL, o);
        if (!hot_name || milli > hot) { hot_name = name; hot = milli; }
    }
    int readable = zones->n;
    c->data = jnew(J_OBJ);
    jadd(c->data, "total", jint(dirs.n));
    jadd(c->data, "unreadable", names.n ? unread : jnew(J_NULL));
    jadd(c->data, "zones", readable ? zones : jnew(J_NULL));
    if (!readable) { SET(WARN, "%d thermal zones, none readable", dirs.n); return; }
    SET(OK, "%d of %d zones readable, hottest %s %.1f C", readable, dirs.n, hot_name, (double)hot / 1000);
    if (names.n) APPEND(c->detail, "; unreadable: %s", join(&names, ", "));
}

static void check_debugfs(Check *c) {
    char *err = NULL;
    char *m = read_file(P("/proc/mounts"), NULL, &err), *save;
    if (!m) { SET(WARN, "cannot read /proc/mounts: %s", err); return; }
    const char *debug = "", *trace = "";
    for (char *l = strtok_r(m, "\n", &save); l; l = strtok_r(NULL, "\n", &save)) {
        char *f[3];
        if (fields(l, f, 3) < 3) continue;
        if (!strcmp(f[2], "debugfs") && !*debug) debug = f[1];
        if (!strcmp(f[2], "tracefs") && !*trace) trace = f[1];
    }
    c->data = jnew(J_OBJ);
    jadd(c->data, "debugfs", jstr(debug));
    jadd(c->data, "tracefs", jstr(trace));
    if (*debug) { SET(OK, "debugfs mounted at %s", debug); return; }
    SET(SKIP, "debugfs is not mounted");
    if (*trace) APPEND(c->detail, " (tracefs is at %s)", trace);
    c->hint = "Things that need debugfs, such as the regulator summary, are unavailable. The doctor does not mount it.";
}

static void check_regulator(Check *c) {
    List dirs = glob_by_number(P("/sys/class/regulator"), "*");
    struct stat st;
    int summary = !stat(P("/sys/kernel/debug/regulator/regulator_summary"), &st);
    c->data = jnew(J_OBJ);
    jadd(c->data, "count", jint(dirs.n));
    if (!dirs.n) {
        jadd(c->data, "summary", jbool(summary));
        SET(SKIP, "no regulators under /sys/class/regulator");
        return;
    }
    J *items = jnew(J_ARR);
    static const char *keys[] = { "microvolts", "name", "state" };
    for (int i = 0; i < dirs.n && i < MAX_REGULATORS; i++) {
        J *o = jadd(jnew(J_OBJ), "id", jstr(base(dirs.v[i])));
        for (int k = 0; k < 3; k++) {
            char *v = read_text(fmt("%s/%s", dirs.v[i], keys[k]), NULL);
            if (v && *v) jadd(o, keys[k], jstr(v));
        }
        jsort(o);
        jadd(items, NULL, o);
    }
    jadd(c->data, "items", items);
    jadd(c->data, "summary", jbool(summary));
    SET(OK, "%d regulators in sysfs; regulator_summary is %savailable", dirs.n, summary ? "" : "not ");
}

static void check_modem(Check *c) {
    int stty = glob_dir(P("/dev"), "stty_nr*").n, gs = glob_dir(P("/dev"), "ttyGS*").n;
    J *d = jnew(J_OBJ);
    jadd(d, "stty_nr", jint(stty));
    jadd(d, "ttyGS", jint(gs));
    const char *extra = "", *bb = prop("gsm.version.baseband");
    if (*bb) {
        jadd(d, "baseband", jstr(bb));
        extra = fmt("; baseband %.*s", (int)strcspn(bb, ","), bb);
    }
    static const char *keys[][2] = { { "gsm.network.type", "network_type" }, { "gsm.sim.state", "sim_state" }, { "gsm.operator.numeric", "operator" } };
    for (int i = 0; i < 3; i++) {
        const char *v = prop(keys[i][0]);
        if (*v) jadd(d, keys[i][1], jstr(v));
    }
    jsort(d);
    c->data = d;
    if (!stty) { SET(SKIP, "no /dev/stty_nr* modem nodes%s", extra); return; }
    SET(OK, "%d stty_nr nodes, %d ttyGS nodes%s; the at check says whether the modem answers", stty, gs, extra);
}

static const struct { const char *id, *title; void (*run)(Check *); } CHECKS[] = {
    { "root", "Root", check_root }, { "selinux", "SELinux", check_selinux }, { "memory", "Memory", check_memory },
    { "storage", "Storage (/data)", check_storage }, { "ca", "CA certificates", check_ca },
    { "tls", "TLS handshake", check_tls }, { "router", "Router web server", check_router },
    { "at", "Modem AT, slot 0", check_at }, { "binaries", "Bundled binaries", check_binaries },
    { "platform", "Platform", check_platform }, { "cpu", "CPU", check_cpu }, { "gpu", "GPU", check_gpu },
    { "thermal", "Thermal", check_thermal }, { "debugfs", "debugfs", check_debugfs },
    { "regulator", "Regulators", check_regulator }, { "modem", "Modem nodes", check_modem },
};
#define NCHECKS (int)(sizeof CHECKS / sizeof *CHECKS)

static int usage_error(const char *msg) {
    fprintf(stderr, "matchi-doctor: %s\n", msg);
    return 2;
}

static int valid_host(const char *h) {
    unsigned char ip[16];
    if (!*h || strlen(h) > 253) return 0;
    if (inet_pton(AF_INET, h, ip) == 1 || inet_pton(AF_INET6, h, ip) == 1) return 1;
    for (; *h; h++)
        if (!(isascii((unsigned char)*h) && (isalnum((unsigned char)*h) || *h == '.' || *h == '-'))) return 0;
    return 1;
}

static int valid_host_port(const char *a) {
    const char *colon = strrchr(a, ':'), *host = a;
    long long port;
    if (!colon) return 0;
    size_t n = colon - a;
    if (*a == '[') {
        if (n < 2 || a[n - 1] != ']') return 0;
        host++;
        n -= 2;
    } else if (memchr(a, ':', n)) return 0;
    return valid_host(strndup(host, n)) && parse_int(colon + 1, &port) && port >= 1 && port <= 65535;
}

static int add_hash(const char *v) {
    const char *eq = strchr(v, '=');
    if (!eq) return 0;
    char *name = trim(strndup(v, eq - v)), *sum = trim(xstrdup(eq + 1));
    for (char *p = sum; *p; p++) *p = tolower((unsigned char)*p);
    if (!*name || strpbrk(name, "/\\") || strlen(sum) != 64 || strspn(sum, "0123456789abcdef") != 64) return 0;
    push(&cfg.hash_names, name);
    push(&cfg.hash_sums, sum);
    return 1;
}

int main(int argc, char **argv) {
    static const char *names[] = { "root", "files", "hash", "conf", "sendat", "router", "router-ports",
                                   "tls", "at-timeout", "net-timeout", "skip", "pretty", "version" };
    const char *val[13] = { "", "", "", "", "", "192.168.0.1", DEFAULT_PORTS, "", "4", "2", "", "false", "false" };
    signal(SIGPIPE, SIG_IGN);
    int i = 1;
    for (; i < argc; i++) {
        char *a = argv[i];
        if (a[0] != '-' || !a[1]) break;
        if (!strcmp(a, "--")) { i++; break; }
        a += a[1] == '-' ? 2 : 1;
        char *eq = strchr(a, '='), *name = eq ? strndup(a, eq - a) : a;
        int k = 0;
        while (k < 13 && strcmp(name, names[k])) k++;
        if (k == 13) {
            int help = !strcmp(name, "h") || !strcmp(name, "help");
            if (!help) fprintf(stderr, "flag provided but not defined: -%s\n", name);
            fputs("Usage of matchi-doctor: [-files dir] [-hash name=sha256] [-conf file] [-sendat path] [-router host]\n"
                  "  [-router-ports list] [-tls host:port] [-at-timeout s] [-net-timeout s] [-skip list] [-pretty] [-version]\n"
                  "  [-root prefix]\n", stderr);
            return help ? 0 : 2;
        }
        const char *v = eq ? eq + 1 : NULL;
        if (k >= 11) {
            if (!v) v = "true";
            if (strcmp(v, "true") && strcmp(v, "false") && strcmp(v, "1") && strcmp(v, "0"))
                return usage_error(fmt("invalid value for -%s", name));
            v = *v == 't' || *v == '1' ? "true" : "false";
        } else if (!v) {
            if (++i >= argc) return usage_error(fmt("flag needs an argument: -%s", name));
            v = argv[i];
        }
        if (k == 2 && !add_hash(v)) return usage_error(fmt("want name=<64 hex digits>, got \"%s\"", v));
        val[k] = v;
    }
    if (!strcmp(val[12], "true")) { puts(VERSION "\n" COPYRIGHT); return 0; }
    if (i < argc) return usage_error(fmt("unexpected argument %s", argv[i]));
    cfg.root = val[0];
    cfg.files = val[1];
    cfg.conf = *val[3] ? val[3] : fmt("%s/data/local/matchitool/sendat.conf", cfg.root);
    cfg.sendat = *val[4] ? val[4] : *cfg.files ? fmt("%s/skat", cfg.files) : "";
    cfg.router = val[5];
    cfg.tls = val[7];

    char *ports = xstrdup(val[6]), *rest = ports, *f;
    while ((f = strsep(&rest, ","))) {
        long long n;
        if (cfg.nports == 64 || !parse_int(trim(f), &n) || n < 1 || n > 65535)
            return usage_error(fmt("bad router port \"%s\"", f));
        cfg.ports[cfg.nports++] = n;
    }
    char *skip = xstrdup(val[10]);
    if (*trim(xstrdup(skip))) {
        rest = skip;
        while ((f = strsep(&rest, ","))) {
            f = trim(f);
            int k = 0;
            while (k < NCHECKS && strcmp(f, CHECKS[k].id)) k++;
            if (k == NCHECKS) {
                List ids = {0};
                for (k = 0; k < NCHECKS; k++) push(&ids, CHECKS[k].id);
                return usage_error(fmt("unknown check \"%s\" in -skip (known: %s)", f, join(&ids, ", ")));
            }
            push(&cfg.skip, f);
        }
    }
    if (!valid_host(cfg.router)) return usage_error("-router must be an IP address or a host name");
    if (*cfg.tls && !valid_host_port(cfg.tls)) return usage_error("-tls must be host:port with a port from 1 to 65535");
    long long at, net;
    if (!parse_int(val[8], &at) || !parse_int(val[9], &net) || at < 1 || at > 60 || net < 1 || net > 30)
        return usage_error("-at-timeout must be 1-60 and -net-timeout 1-30 seconds");
    cfg.at_secs = at;
    cfg.net_secs = net;

    int sum[4] = {0};
    static const char *states[] = { FAIL, OK, SKIP, WARN };
    J *checks = jnew(J_ARR);
    long long generated = time(NULL);
    for (int k = 0; k < NCHECKS; k++) {
        int skipped = 0;
        for (int s = 0; s < cfg.skip.n; s++) skipped |= !strcmp(cfg.skip.v[s], CHECKS[k].id);
        if (skipped) continue;
        if (CHECKS[k].run == check_tls) {
            if (!*cfg.tls) continue;
        }
        Check c = { CHECKS[k].id, CHECKS[k].title, SKIP, "", NULL, NULL };
        CHECKS[k].run(&c);
        for (int s = 0; s < 4; s++) sum[s] += !strcmp(c.status, states[s]);
        J *o = jnew(J_OBJ);
        jadd(o, "id", jstr(c.id));
        jadd(o, "title", jstr(c.title));
        jadd(o, "status", jstr(c.status));
        jadd(o, "detail", jstr(c.detail));
        if (c.hint) jadd(o, "hint", jstr(c.hint));
        if (c.data && c.data->n) { jsort(c.data); jadd(o, "data", c.data); }
        jadd(checks, NULL, o);
    }
    J *rep = jnew(J_OBJ), *s = jnew(J_OBJ);
    for (int k = 0; k < 4; k++) jadd(s, states[k], jint(sum[k]));
    jadd(rep, "tool", jstr(VERSION));
    jadd(rep, "arch", jstr(ARCH));
    jadd(rep, "generated", jint(generated));
    jadd(rep, "summary", s);
    jadd(rep, "checks", checks);
    put_json(stdout, rep, !strcmp(val[11], "true"), 0);
    putchar('\n');
    return fflush(stdout) || ferror(stdout) ? 1 : 0;
}
