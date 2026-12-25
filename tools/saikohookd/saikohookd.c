/* saikohookd: runs the Hook script when a job file appears.
 * usage: saikohookd <jobs-dir> <hook-script> <state-dir> [tick-seconds] */
#define _GNU_SOURCE
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <poll.h>
#include <signal.h>
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/file.h>
#include <sys/inotify.h>
#include <sys/stat.h>
#include <sys/wait.h>
#include <time.h>
#include <unistd.h>

#define VERSION "saikohookd 1.0 (MatchiTOOL)\nCopyright (c) 2026 SaikoC9\n"
#define TICK 60
#define NOWATCH 10
#define RETRY 5
#ifndef LOG_MAX
#define LOG_MAX 16384
#endif
#ifndef SHELL
#define SHELL "/system/bin/sh"
#endif

static const char *jobs, *script;
static char logf[PATH_MAX], logold[PATH_MAX + 2], pidf[PATH_MAX], lockp[PATH_MAX];

static void say(int fd, const char *s) { if (write(fd, s, strlen(s)) < 0) {} }
static void die(int code, const char *msg) { say(2, msg); say(2, "\n"); _exit(code); }

static void on_term(int sig) { (void)sig; unlink(pidf); _exit(0); }

/* one old log is kept, so the files never pass about 2 x LOG_MAX */
static void note(const char *fmt, ...) {
    struct stat st;
    if (!stat(logf, &st) && st.st_size > LOG_MAX) rename(logf, logold);
    int fd = open(logf, O_WRONLY | O_APPEND | O_CREAT | O_CLOEXEC, 0600);
    if (fd < 0) return;
    char buf[160];
    int n = snprintf(buf, sizeof buf, "%ld ", (long)time(NULL));
    va_list ap;
    va_start(ap, fmt);
    n += vsnprintf(buf + n, sizeof buf - n - 1, fmt, ap);
    va_end(ap);
    if (n > (int)sizeof buf - 2) n = sizeof buf - 2;
    buf[n++] = '\n';
    if (write(fd, buf, n) < 0) {}
    close(fd);
}

static int is_job(const char *name) {
    size_t n = strlen(name);
    return n > 4 && !strcmp(name + n - 4, ".job");
}

/* names only: the script checks each file itself */
static int waiting(void) {
    int fd = open(jobs, O_RDONLY | O_DIRECTORY | O_NOFOLLOW | O_CLOEXEC);
    if (fd < 0) return 0;
    DIR *d = fdopendir(fd);
    if (!d) { close(fd); return 0; }
    int n = 0;
    struct dirent *e;
    while ((e = readdir(d)))
        if (is_job(e->d_name)) n++;
    closedir(d);
    return n;
}

static int run_hook(void) {
    pid_t pid = fork();
    if (pid < 0) { note("fork failed"); return -1; }
    if (pid == 0) {
        int null = open("/dev/null", O_RDWR);
        if (null >= 0) { dup2(null, 0); dup2(null, 1); dup2(null, 2); }
        execl(SHELL, "sh", script, (char *)NULL);
        _exit(127);
    }
    int st;
    while (waitpid(pid, &st, 0) < 0)
        if (errno != EINTR) { note("wait failed"); return -1; }
    return WIFEXITED(st) ? WEXITSTATUS(st) : 128 + WTERMSIG(st);
}

/* returns 1 if the watch was lost */
static int drain(int in) {
    char buf[4096] __attribute__((aligned(__alignof__(struct inotify_event))));
    int lost = 0;
    for (;;) {
        ssize_t n = read(in, buf, sizeof buf);
        if (n <= 0) break;
        for (char *p = buf; p < buf + n;) {
            struct inotify_event *ev = (struct inotify_event *)p;
            if (ev->mask & (IN_IGNORED | IN_DELETE_SELF | IN_MOVE_SELF)) lost = 1;
            p += sizeof *ev + ev->len;
        }
    }
    return lost;
}

static unsigned long number(const char *s) {
    char *end;
    unsigned long v = strtoul(s, &end, 10);
    if (*s < '0' || *s > '9' || *end || v < 5 || v > 3600) die(2, "bad tick (5-3600)");
    return v;
}

static void path(char *out, size_t size, const char *dir, const char *name) {
    if (snprintf(out, size, "%s/%s", dir, name) >= (int)size) die(2, "state path too long");
}

int main(int argc, char **argv) {
    if (argc == 2 && (!strcmp(argv[1], "version") || !strcmp(argv[1], "--version"))) {
        say(1, VERSION);
        return 0;
    }
    if (argc < 4 || argc > 5) die(2, "usage: saikohookd <jobs-dir> <hook-script> <state-dir> [tick-seconds]");
    jobs = argv[1];
    script = argv[2];
    unsigned long tick = argc == 5 ? number(argv[4]) : TICK;
    path(logf, sizeof logf, argv[3], "hookd.log");
    snprintf(logold, sizeof logold, "%s.1", logf);
    path(pidf, sizeof pidf, argv[3], "hookd.pid");
    path(lockp, sizeof lockp, argv[3], "hookd.lock");

    /* the lock goes with the process, so a crash never leaves a stale one */
    int lock = open(lockp, O_RDWR | O_CREAT | O_CLOEXEC, 0600);
    if (lock < 0) die(1, "lock file failed");
    if (flock(lock, LOCK_EX | LOCK_NB)) return 0;

    int null = open("/dev/null", O_RDWR);
    if (null >= 0) { dup2(null, 0); dup2(null, 1); dup2(null, 2); if (null > 2) close(null); }

    FILE *pf = fopen(pidf, "w");
    if (!pf) die(1, "pid file failed");
    fprintf(pf, "%ld\n", (long)getpid());
    fclose(pf);

    struct sigaction sa;
    memset(&sa, 0, sizeof sa);
    sa.sa_handler = on_term;
    sigaction(SIGTERM, &sa, NULL);
    sigaction(SIGINT, &sa, NULL);

    int in = inotify_init1(IN_NONBLOCK | IN_CLOEXEC);
    if (in < 0) note("no inotify, checking every %d s", RETRY);
    note("start tick=%lu", tick);

    int wd = -1;
    for (;;) {
        /* watch first, scan second: a job that lands in between is still seen */
        if (in >= 0 && wd < 0)
            wd = inotify_add_watch(in, jobs, IN_MOVED_TO | IN_CLOSE_WRITE | IN_DELETE_SELF | IN_MOVE_SELF | IN_ONLYDIR | IN_DONT_FOLLOW);
        int left = waiting();
        if (left) {
            int rc = run_hook();
            left = waiting();
            note("run exit=%d left=%d", rc, left);
        }
        /* leftover jobs: try again soon (a stale lock in the script clears itself) */
        int wait = left || in < 0 ? RETRY : wd < 0 ? NOWATCH : (int)tick;
        struct pollfd p = {in, POLLIN, 0};
        if (poll(in >= 0 ? &p : NULL, in >= 0 ? 1 : 0, wait * 1000) < 0 && errno != EINTR) die(1, "poll failed");
        if (in >= 0 && (p.revents & POLLIN) && drain(in)) {
            if (wd >= 0) inotify_rm_watch(in, wd);
            wd = -1;
        }
    }
}
