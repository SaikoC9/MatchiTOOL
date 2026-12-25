#ifndef MCURL_H
#define MCURL_H
#define _GNU_SOURCE
#include <arpa/inet.h>
#include <errno.h>
#include <fcntl.h>
#include <ifaddrs.h>
#include <net/if.h>
#include <netdb.h>
#include <netinet/in.h>
#include <netinet/tcp.h>
#include <poll.h>
#include <setjmp.h>
#include <signal.h>
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <strings.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/time.h>
#include <time.h>
#include <unistd.h>

#define VERSION "mcurl 0.4 (MatchiTOOL)\nCopyright (c) 2026 SaikoC9\n"
#define AGENT "mcurl/0.4"

typedef struct { char *p; size_t n; } Buf;
typedef struct { char **v; int n; } List;
typedef struct { int tls; char host[256], port[8], path[8192], user[256]; } Url;
typedef struct { char type[10], host[256], port[8], user[256]; } Proxy;

typedef struct {
    int silent, show_err, verbose, head, include, insecure, follow, trusted, fail, fail_body, compressed,
        get, remote_name, header_name, create_dirs, family, no_buffer, h1, retry, retry_refused, retry_all,
        resume_auto, resume_set;
    int max_redirs;
    long long resume;
    double connect_to, max_to, retry_delay, retry_max;
    const char *method, *agent, *referer, *cacert, *cert, *key, *pass, *wfmt, *doh, *user, *proxy, *proxy_user,
        *noproxy, *range, *iface, *jar, *dump, *out_dir, *upload;
    List hdr, resolve, cookies, form;
    Buf data;
    int has_data, json;
} Opt;

typedef struct {
    int code, version, redirect, retry, discard, done;
    long long down, up, head_bytes;
    char location[8192], type[256], encoding[64], disposition[512], retry_after[32];
} Resp;

typedef struct {
    const char *method;
    const void *body;
    size_t blen;
    List hdr;
} Req;

extern Opt opt;
extern Resp resp;
extern sigjmp_buf on_fail;
extern int fail_code;
extern char fail_text[512];

void die(int code, const char *fmt, ...);
double now(void);
void buf_add(Buf *b, const void *p, size_t n);
void buf_str(Buf *b, const char *s);
void list_add(List *l, const char *s);
void list_addf(List *l, const char *fmt, ...);
void list_free(List *l);
void base64(Buf *out, const void *p, size_t n);
void url_decode(char *s);
void url_encode(Buf *out, const char *s, size_t n);
void parse_url(const char *s, Url *u);
void join_url(const char *base, const char *to, char *out, size_t cap);
char *read_file(const char *path, size_t *n);
/* stdin can be read only once: it is kept per slot for the retries of one URL */
char *read_input(const char *path, int slot, size_t *n);
void forget_input(void);

typedef struct { double dns, tcp, tls; char ip[64], local[64]; int port, local_port, connects, verify; } Net;
extern Net net;

int net_open(const Url *u, const Proxy *px, int main_req);
void net_drop(void);
int net_h2(void);
int net_read(void *p, size_t n);
void net_write(const void *p, size_t n);
void net_timer(int connecting);

void cookie_load(const char *arg);
void cookie_header(Buf *out, const Url *u, int foreign);
void cookie_set(const Url *u, const char *line);
void cookie_save(const char *path);
void cookie_reset(void);

void build_form(Buf *body, char *type, size_t cap);

void http_send(const Url *u, const Proxy *px, const Req *q, int main_req, Buf *capture);

void url_file_name(const char *url, char *dst, size_t cap);
void sink_header_line(const char *line, size_t n);
void sink_headers_done(const Url *u);
void sink_body(const void *p, size_t n);
void sink_touch(void);
void sink_end(void);
extern int can_retry;
#endif
