/* skat: AT command client for the ZTE F50. */
#define _GNU_SOURCE
#include <ctype.h>
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <glob.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <strings.h>
#include <sys/file.h>
#include <sys/stat.h>
#include <termios.h>
#include <time.h>
#include <unistd.h>

#define VERSION "skat 1.0 (MatchiTOOL)\nCopyright (c) 2026 SaikoC9\n"

#define USAGE "Usage: ./skat -c <command> -n <0|1>"
#define SYSTEM_GID 1000
#define CONF "/data/local/matchitool/sendat.conf"
enum { ST_TIMEOUT, ST_OK, ST_ERROR, ST_FAIL };

static const char *DEFAULTS[2][7] = {
    {"/dev/stty_nr6", "/dev/stty_lte0", "/dev/smd11", "/dev/smd7", "/dev/ttyUSB2", "/dev/stty_nr0"},
    {"/dev/stty_lte1", "/dev/smd8", "/dev/ttyUSB3"},
};

typedef struct { char *p; size_t n, cap; } buf_t;

static void add(buf_t *b, const char *s, size_t n) {
    if (b->n + n + 1 > b->cap) {
        b->cap = (b->n + n + 1) * 2;
        b->p = realloc(b->p, b->cap);
        if (!b->p) exit(1);
    }
    memcpy(b->p + b->n, s, n);
    b->n += n;
    b->p[b->n] = 0;
}

static char *trim(char *s) {
    while (isspace((unsigned char)*s)) s++;
    char *e = s + strlen(s);
    while (e > s && isspace((unsigned char)e[-1])) *--e = 0;
    return s;
}

static long long now_ms(void) {
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return t.tv_sec * 1000LL + t.tv_nsec / 1000000;
}

static int final_line(const char *t) {
    static const char *bad[] = {"ERROR", "NO CARRIER", "NO DIALTONE", "BUSY", "NO ANSWER", "ABORTED"};
    if (!strcmp(t, "OK") || !strcmp(t, ">")) return ST_OK;
    for (size_t i = 0; i < sizeof bad / sizeof *bad; i++)
        if (!strcmp(t, bad[i])) return ST_ERROR;
    if (!strncmp(t, "+CME ERROR", 10) || !strncmp(t, "+CMS ERROR", 10)) return ST_ERROR;
    return ST_TIMEOUT;
}

static int complete(const char *resp) {
    char *copy = strdup(resp), *save = NULL;
    int st = ST_TIMEOUT;
    for (char *l = strtok_r(copy, "\r\n", &save); l && st == ST_TIMEOUT; l = strtok_r(NULL, "\r\n", &save))
        st = final_line(trim(l));
    free(copy);
    size_t n = strlen(resp);
    /* the ">" prompt arrives without a line ending */
    if (st == ST_TIMEOUT && n >= 2 && !strcmp(resp + n - 2, "> ")) st = ST_OK;
    return st;
}

/* drops the echoed command and blank lines */
static char *clean(const char *resp, const char *cmd) {
    char *copy = strdup(resp), *save = NULL;
    buf_t out = {0};
    int echoed = 0;
    add(&out, "", 0);
    for (char *l = strtok_r(copy, "\r\n", &save); l; l = strtok_r(NULL, "\r\n", &save)) {
        char *t = trim(l);
        if (!*t) continue;
        if (!echoed && !strcasecmp(t, cmd)) { echoed = 1; continue; }
        if (out.n) add(&out, "\n", 1);
        add(&out, t, strlen(t));
    }
    free(copy);
    return out.p;
}

static void set_raw(int fd) {
    struct termios t;
    if (tcgetattr(fd, &t)) return;
    t.c_iflag &= ~(IGNBRK | BRKINT | PARMRK | ISTRIP | INLCR | IGNCR | ICRNL | IXON);
    t.c_oflag &= ~OPOST;
    t.c_lflag &= ~(ECHO | ECHONL | ICANON | ISIG | IEXTEN);
    t.c_cflag &= ~(CSIZE | PARENB);
    t.c_cflag |= CS8 | CLOCAL | CREAD;
    t.c_cc[VMIN] = 0;
    t.c_cc[VTIME] = 0;
    tcsetattr(fd, TCSANOW, &t);
}

static void stage_err(char *err, size_t n, const char *stage, int e) {
    char m[128];
    snprintf(m, sizeof m, "%s", strerror(e));
    m[0] = tolower((unsigned char)m[0]);
    snprintf(err, n, "%s failed: %s", stage, m);
}

static int exchange(int fd, const char *path, const char *cmd, int secs, buf_t *resp, char *err, size_t errn) {
    long long deadline = now_ms() + secs * 1000LL;
    char tmp[4096];
    set_raw(fd);
    while (flock(fd, LOCK_EX | LOCK_NB)) {
        if (errno != EWOULDBLOCK && errno != EAGAIN) break;
        if (now_ms() > deadline) {
            snprintf(err, errn, "port %s is busy", path);
            return ST_FAIL;
        }
        usleep(50000);
    }
    while (read(fd, tmp, sizeof tmp) > 0 && now_ms() < deadline) {}

    buf_t line = {0};
    add(&line, cmd, strlen(cmd));
    add(&line, "\r", 1);
    for (size_t off = 0; off < line.n;) {
        ssize_t n = write(fd, line.p + off, line.n - off);
        if (n >= 0) { off += n; continue; }
        if (errno != EAGAIN && errno != EINTR) {
            stage_err(err, errn, "write", errno);
            free(line.p);
            return ST_FAIL;
        }
        if (now_ms() > deadline) {
            snprintf(err, errn, "write failed: %s timed out", path);
            free(line.p);
            return ST_FAIL;
        }
        usleep(10000);
    }
    free(line.p);

    while (now_ms() < deadline) {
        ssize_t n = read(fd, tmp, sizeof tmp);
        if (n > 0) {
            add(resp, tmp, n);
            int st = complete(resp->p);
            if (st != ST_TIMEOUT) return st;
            continue;
        }
        if (n < 0 && errno != EAGAIN && errno != EINTR && errno != ENODATA) {
            stage_err(err, errn, "read", errno);
            return ST_FAIL;
        }
        usleep(15000);
    }
    return ST_TIMEOUT;
}

/* modem ports are radio:system 0660; without dac_override root needs the group */
static int open_port(const char *path) {
    int fd = open(path, O_RDWR | O_NOCTTY | O_NONBLOCK);
    if (fd >= 0 || (errno != EACCES && errno != EPERM)) return fd;
    int e = errno;
    gid_t old = getegid();
    if (!setegid(SYSTEM_GID)) {
        fd = open(path, O_RDWR | O_NOCTTY | O_NONBLOCK);
        e = errno;
        if (setegid(old)) exit(1);
    }
    errno = e;
    return fd;
}

static int send_on(const char *path, const char *cmd, int secs, buf_t *resp, char *err, size_t errn) {
    add(resp, "", 0);
    int fd = open_port(path);
    if (fd < 0) {
        stage_err(err, errn, "open", errno);
        return ST_FAIL;
    }
    int st = exchange(fd, path, cmd, secs, resp, err, errn);
    close(fd); /* also drops the lock */
    return st;
}

static const char *resolve(int slot, const char *override) {
    static char conf[256];
    if (*override) return override;
    const char *env = getenv(slot ? "SENDAT_DEV1" : "SENDAT_DEV0");
    if (env && *env) return env;
    FILE *f = fopen(CONF, "r");
    if (f) {
        char line[512];
        conf[0] = 0;
        while (fgets(line, sizeof line, f)) {
            char *l = trim(line), *eq = strchr(l, '='), *end;
            if (*l == '#' || !eq) continue;
            *eq = 0;
            char *k = trim(l);
            long n = strtol(k, &end, 10);
            if (*k && !*end && n == slot) snprintf(conf, sizeof conf, "%s", trim(eq + 1));
        }
        fclose(f);
        if (conf[0]) return conf;
    }
    struct stat sb;
    for (int i = 0; DEFAULTS[slot][i]; i++)
        if (!stat(DEFAULTS[slot][i], &sb)) return DEFAULTS[slot][i];
    return NULL;
}

/* fills who with the first other process that holds path */
static int holder(const char *path, char *who, size_t n) {
    struct dirent **procs;
    int found = 0, count = scandir("/proc", &procs, NULL, alphasort);
    for (int i = 0; i < count; i++) {
        char *end, p[600], name[64] = "", target[256];
        long pid = strtol(procs[i]->d_name, &end, 10);
        if (!found && !*end && pid != getpid()) {
            snprintf(p, sizeof p, "/proc/%ld/comm", pid);
            FILE *f = fopen(p, "r");
            if (f) {
                if (!fgets(name, sizeof name, f)) name[0] = 0;
                fclose(f);
            }
            char *nm = trim(name);
            snprintf(p, sizeof p, "/proc/%ld/fd", pid);
            DIR *d = strcmp(nm, "sendat") && strcmp(nm, "skat") ? opendir(p) : NULL;
            struct dirent *e;
            while (d && !found && (e = readdir(d))) {
                snprintf(p, sizeof p, "/proc/%ld/fd/%s", pid, e->d_name);
                ssize_t len = readlink(p, target, sizeof target - 1);
                if (len < 0) continue;
                target[len] = 0;
                if (!strcmp(target, path)) {
                    snprintf(who, n, "%s (pid %ld)", *nm ? nm : "?", pid);
                    found = 1;
                }
            }
            if (d) closedir(d);
        }
        free(procs[i]);
    }
    if (count >= 0) free(procs);
    return found;
}

static const char *known_holder(const char *p) {
    if (!strcmp(p, "/dev/stty_nr28")) return "cplog_svc";
    if (!strcmp(p, "/dev/stty_nr31")) return "engpc";
    if (!strncmp(p, "/dev/stty_nr", 12) && p[12] >= '0' && p[12] <= '5' && !p[13]) return "urild";
    return NULL;
}

static void quoted(const char *s) {
    putchar('"');
    for (; *s; s++) {
        unsigned char c = *s;
        if (c == '"' || c == '\\') printf("\\%c", c);
        else if (c == '\n') printf("\\n");
        else if (c == '\t') printf("\\t");
        else if (c < 32 || c >= 127) printf("\\x%02x", c);
        else putchar(c);
    }
    putchar('"');
}

static void probe_one(const char *p, int all, int *found, int *skipped) {
    struct stat sb;
    char who[128], err[512];
    if (stat(p, &sb)) return;
    const char *known = known_holder(p);
    int held = holder(p, who, sizeof who);
    if (!all && (held || known)) {
        (*skipped)++;
        printf("%-18s skipped, %s %s\n", p, held ? "held by" : "normally held by", held ? who : known);
        return;
    }
    buf_t raw = {0};
    int st = send_on(p, "AT", 2, &raw, err, sizeof err);
    if (st == ST_FAIL) {
        printf("%-18s %s\n", p, err);
    } else if (st == ST_OK) {
        (*found)++;
        printf("%-18s ANSWERS (OK)\n", p);
    } else {
        char *c = clean(raw.p, "AT");
        printf("%-18s no OK (", p);
        quoted(c);
        printf(")\n");
        free(c);
    }
    free(raw.p);
    fflush(stdout);
}

static int run_probe(int all) {
    int found = 0, skipped = 0;
    glob_t g = {0};
    glob("/dev/stty_*", 0, NULL, &g);
    for (size_t i = 0; i < g.gl_pathc; i++) probe_one(g.gl_pathv[i], all, &found, &skipped);
    for (int s = 0; s < 2; s++)
        for (int i = 0; DEFAULTS[s][i]; i++) {
            int seen = 0;
            for (size_t j = 0; j < g.gl_pathc; j++)
                if (!strcmp(g.gl_pathv[j], DEFAULTS[s][i])) seen = 1;
            if (!seen) probe_one(DEFAULTS[s][i], all, &found, &skipped);
        }
    globfree(&g);
    if (skipped)
        printf("%d port(s) skipped because another process holds them (urild is the RIL). -probe -all tries them too, but can drop mobile data.\n", skipped);
    if (!found) {
        puts("no port answered. Run as root; check `ls /dev | grep -E 'stty|smd|ttyUSB'`.");
        return 1;
    }
    printf("Pin the right ports in %s, e.g.\n0=/dev/stty_nr6\n", CONF);
    return 0;
}

static int bad(const char *msg) {
    if (msg) fprintf(stderr, "%s\n", msg);
    fprintf(stderr, "%s\n", USAGE);
    return 1;
}

static int parse_bool(const char *v, int *out) {
    static const char *t[] = {"1", "t", "T", "true", "TRUE", "True"};
    static const char *f[] = {"0", "f", "F", "false", "FALSE", "False"};
    if (!v) { *out = 1; return 1; }
    for (int i = 0; i < 6; i++) {
        if (!strcmp(v, t[i])) { *out = 1; return 1; }
        if (!strcmp(v, f[i])) { *out = 0; return 1; }
    }
    return 0;
}

int main(int argc, char **argv) {
    char *cmd = "", *slot_s = "0", *dev = "";
    long secs = 8;
    int probe = 0, all = 0, i = 1;

    for (; i < argc; i++) {
        char *a = argv[i];
        if (a[0] != '-' || !a[1]) break;
        if (!strcmp(a, "--")) { i++; break; }
        a += a[1] == '-' ? 2 : 1;
        char *val = strchr(a, '=');
        if (val) *val++ = 0;
        if (!strcmp(a, "probe") || !strcmp(a, "all")) {
            if (!parse_bool(val, *a == 'p' ? &probe : &all)) return bad("invalid boolean value");
            continue;
        }
        if (!strcmp(a, "version")) { fputs(VERSION, stdout); return 0; }
        if (!strcmp(a, "h") || !strcmp(a, "help")) { bad(NULL); return 0; }
        if (strcmp(a, "c") && strcmp(a, "n") && strcmp(a, "d") && strcmp(a, "t")) return bad("flag provided but not defined");
        if (!val) {
            if (i + 1 >= argc) return bad("flag needs an argument");
            val = argv[++i];
        }
        if (*a == 'c') cmd = val;
        else if (*a == 'n') slot_s = val;
        else if (*a == 'd') dev = val;
        else {
            char *end;
            secs = strtol(val, &end, 0);
            if (!*val || *end) return bad("invalid value for -t");
        }
    }
    if (i < argc) {
        fprintf(stderr, "unexpected argument: %s\n", argv[i]);
        return bad(NULL);
    }
    if (probe) return run_probe(all);
    if (secs < 1 || secs > 120) return bad("-t must be 1 to 120 seconds");
    if (*dev && (*dev != '/' || strpbrk(dev, "\r\n"))) return bad("-d must be an absolute device path");

    char *end, *s = trim(slot_s);
    long slot = strtol(s, &end, 10);
    if (!*s || *end || slot < 0 || slot > 1) return bad("invalid slot");
    char *c = trim(cmd);
    if (!*c || strpbrk(c, "\r\n")) return bad(NULL);

    const char *path = resolve((int)slot, dev);
    if (!path) {
        fprintf(stderr, "Shell error: no modem AT device found for slot %ld (run: skat -probe, then set %s)\n", slot, CONF);
        return 1;
    }
    buf_t raw = {0};
    char err[512];
    int st = send_on(path, c, (int)secs, &raw, err, sizeof err);
    if (st == ST_FAIL) {
        fprintf(stderr, "Shell error: %s\n", err);
        return 1;
    }
    char *out = clean(raw.p, c);
    puts(out);
    if (st == ST_OK) return 0;
    if (st == ST_ERROR) return 1;
    fprintf(stderr, "timeout waiting for modem reply\n");
    return 3;
}
