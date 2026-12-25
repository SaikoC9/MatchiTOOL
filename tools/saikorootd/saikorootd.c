/* saikorootd: root shell relay on a UNIX socket.
 * usage: saikorootd <socket-path> <allowed-uid> <mode-octal> */
#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <poll.h>
#include <signal.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/un.h>
#include <sys/wait.h>
#include <unistd.h>

#define VERSION "saikorootd 1.0 (MatchiTOOL)\nCopyright (c) 2026 SaikoC9\n"
#define MAX_CONNS 16
#ifndef SHELL
#define SHELL "/system/bin/sh"
#endif

extern char **environ;
/* pid 0 = free slot; fd -1 = client already gone */
static struct { pid_t pid; int fd; } conn[MAX_CONNS];
static const char *sock_path;
static pid_t owner;

static void say(int fd, const char *s) { if (write(fd, s, strlen(s)) < 0) {} }
static void die(int code, const char *msg) { say(2, msg); say(2, "\n"); _exit(code); }

static void on_chld(int sig) { (void)sig; } /* only wakes ppoll */

static void on_term(int sig) { (void)sig; if (getpid() == owner) unlink(sock_path); _exit(0); }

static void handle(int sig, void (*fn)(int)) {
    struct sigaction sa;
    memset(&sa, 0, sizeof sa);
    sa.sa_handler = fn;
    sa.sa_flags = SA_RESTART | SA_NOCLDSTOP;
    sigaction(sig, &sa, NULL);
}

static void reap(void) {
    pid_t pid;
    while ((pid = waitpid(-1, NULL, WNOHANG)) > 0)
        for (int i = 0; i < MAX_CONNS; i++)
            if (conn[i].pid == pid) {
                if (conn[i].fd >= 0) close(conn[i].fd);
                conn[i].pid = 0;
            }
}

/* stderr is not redirected: it stays in the daemon's log, as with socat */
static void serve(int ln, uid_t uid, const sigset_t *old) {
    int fd = accept4(ln, NULL, NULL, SOCK_CLOEXEC);
    if (fd < 0) {
        if (errno == EINTR || errno == ECONNABORTED) return;
        die(1, "accept failed");
    }
    struct ucred cred;
    socklen_t len = sizeof cred;
    int i = 0;
    while (i < MAX_CONNS && conn[i].pid) i++;
    if (i == MAX_CONNS) say(2, "saikorootd: too many shells, connection refused\n");
    else if (getsockopt(fd, SOL_SOCKET, SO_PEERCRED, &cred, &len) || cred.uid != uid)
        say(2, "saikorootd: wrong peer uid, connection refused\n");
    else {
        pid_t pid = fork();
        if (pid == 0) {
            signal(SIGPIPE, SIG_DFL);
            sigprocmask(SIG_SETMASK, old, NULL);
            if (dup2(fd, 0) < 0 || dup2(fd, 1) < 0) _exit(127);
            char *args[] = {"sh", NULL};
            execve(SHELL, args, environ);
            _exit(127);
        }
        if (pid > 0) {
            conn[i].pid = pid;
            conn[i].fd = fd;
            return;
        }
    }
    close(fd);
}

static unsigned long number(const char *s, int base, const char *err) {
    char *end;
    errno = 0;
    unsigned long v = strtoul(s, &end, base);
    if (*s < '0' || *s > '9' || *end || errno || v > 0x7fffffffUL) die(2, err);
    return v;
}

int main(int argc, char **argv) {
    if (argc == 2 && (!strcmp(argv[1], "version") || !strcmp(argv[1], "--version"))) {
        say(1, VERSION);
        return 0;
    }
    if (argc != 4) die(2, "usage: saikorootd <socket-path> <allowed-uid> <mode-octal>");

    /* keep fds 0-2 occupied so no socket can land on them */
    int null;
    do null = open("/dev/null", O_RDWR); while (null >= 0 && null < 3);
    if (null >= 0) close(null);

    sock_path = argv[1];
    owner = getpid();
    uid_t uid = number(argv[2], 10, "bad uid");
    mode_t mode = number(argv[3], 8, "bad mode");

    struct sockaddr_un addr;
    memset(&addr, 0, sizeof addr);
    addr.sun_family = AF_UNIX;
    if (strlen(sock_path) >= sizeof addr.sun_path) die(1, "socket path too long");
    strcpy(addr.sun_path, sock_path);

    unlink(sock_path);
    int ln = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0);
    if (ln < 0) die(1, "socket failed");
    if (bind(ln, (struct sockaddr *)&addr, sizeof addr)) die(1, "bind failed");
    if (chmod(sock_path, mode)) die(1, "chmod failed");
    if (lchown(sock_path, uid, uid)) die(1, "chown failed");
    handle(SIGCHLD, on_chld);
    handle(SIGTERM, on_term);
    handle(SIGINT, on_term);
    if (listen(ln, 16)) die(1, "listen failed");

    /* SIGCHLD is delivered only inside ppoll, so no exit can be missed */
    sigset_t chld, old;
    sigemptyset(&chld);
    sigaddset(&chld, SIGCHLD);
    sigprocmask(SIG_BLOCK, &chld, &old);
    sigdelset(&old, SIGCHLD);

    for (;;) {
        reap();
        struct pollfd p[MAX_CONNS + 1];
        p[0].fd = ln;
        p[0].events = POLLIN;
        for (int i = 0; i < MAX_CONNS; i++) {
            /* events 0: wake only on hang-up, never on data meant for the shell */
            p[i + 1].fd = conn[i].pid ? conn[i].fd : -1;
            p[i + 1].events = 0;
        }
        if (ppoll(p, MAX_CONNS + 1, NULL, &old) < 0) {
            if (errno == EINTR) continue;
            die(1, "poll failed");
        }
        for (int i = 0; i < MAX_CONNS; i++)
            if (p[i + 1].fd >= 0 && (p[i + 1].revents & (POLLHUP | POLLERR))) {
                /* client left: end its shell (not the group, so nohup jobs survive) */
                kill(conn[i].pid, SIGTERM);
                close(conn[i].fd);
                conn[i].fd = -1;
            }
        if (p[0].revents & POLLIN) serve(ln, uid, &old);
    }
}
