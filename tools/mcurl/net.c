#include "mcurl.h"
#include "mbedtls/ctr_drbg.h"
#include "mbedtls/entropy.h"
#include "mbedtls/error.h"
#include "mbedtls/md5.h"
#include "mbedtls/pk.h"
#include "mbedtls/platform.h"
#include "mbedtls/ssl.h"
#include "mbedtls/x509_crt.h"
#include "psa/crypto.h"

#ifndef CA_APEX
#define CA_APEX "/apex/com.android.conscrypt/cacerts"
#define CA_SYSTEM "/system/etc/security/cacerts"
#endif

Net net;
static struct { int fd, open, tls, h2; char key[1100]; mbedtls_ssl_context ssl; } c = { .fd = -1 };
static mbedtls_entropy_context entropy;
static mbedtls_ctr_drbg_context drbg;
static mbedtls_x509_crt ca, own;
static mbedtls_pk_context own_key;
static mbedtls_ssl_config conf;
static int tls_ready;

static const int suites[] = {
    MBEDTLS_TLS1_3_AES_128_GCM_SHA256, MBEDTLS_TLS1_3_AES_256_GCM_SHA384, MBEDTLS_TLS1_3_CHACHA20_POLY1305_SHA256,
    MBEDTLS_TLS_ECDHE_ECDSA_WITH_AES_128_GCM_SHA256, MBEDTLS_TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256,
    MBEDTLS_TLS_ECDHE_ECDSA_WITH_AES_256_GCM_SHA384, MBEDTLS_TLS_ECDHE_RSA_WITH_AES_256_GCM_SHA384,
    MBEDTLS_TLS_ECDHE_ECDSA_WITH_CHACHA20_POLY1305_SHA256, MBEDTLS_TLS_ECDHE_RSA_WITH_CHACHA20_POLY1305_SHA256, 0
};
static const char *alpn_h2[] = { "h2", "http/1.1", NULL };
static const char *alpn_h1[] = { "http/1.1", NULL };

void net_timer(int connecting) {
    double limit = opt.connect_to > 0 ? opt.connect_to : 300;
    double left = opt.max_to > 0 ? opt.max_to : 0;
    static double start;
    if (connecting == 2) start = now();
    if (left > 0) left -= now() - start;
    if (opt.max_to > 0 && left <= 0) left = 0.001;
    if (connecting && (left <= 0 || limit < left)) left = limit;
    struct itimerval it = {0};
    if (left > 0) {
        it.it_value.tv_sec = (time_t)left;
        it.it_value.tv_usec = (suseconds_t)((left - (time_t)left) * 1e6) + 1;
    }
    setitimer(ITIMER_REAL, &it, NULL);
}

static int ca_lookup(void *dir, const mbedtls_x509_crt *child, mbedtls_x509_crt **out) {
    unsigned char h[16];
    *out = NULL;
    if (mbedtls_md5(child->issuer_raw.p, child->issuer_raw.len, h)) return MBEDTLS_ERR_X509_FATAL_ERROR;
    mbedtls_x509_crt *list = mbedtls_calloc(1, sizeof *list);
    if (!list) return MBEDTLS_ERR_X509_ALLOC_FAILED;
    mbedtls_x509_crt_init(list);
    for (int i = 0; i < 10; i++) {
        char path[256];
        snprintf(path, sizeof path, "%s/%02x%02x%02x%02x.%d", (const char *)dir, h[3], h[2], h[1], h[0], i);
        if (access(path, R_OK)) break;
        mbedtls_x509_crt_parse_file(list, path);
    }
    if (list->version) *out = list;
    else {
        mbedtls_x509_crt_free(list);
        mbedtls_free(list);
    }
    return 0;
}

static void tls_init(void) {
    if (tls_ready) return;
    mbedtls_entropy_init(&entropy);
    mbedtls_ctr_drbg_init(&drbg);
    mbedtls_x509_crt_init(&ca);
    mbedtls_x509_crt_init(&own);
    mbedtls_pk_init(&own_key);
    mbedtls_ssl_config_init(&conf);
    if (psa_crypto_init() != PSA_SUCCESS || mbedtls_ctr_drbg_seed(&drbg, mbedtls_entropy_func, &entropy, NULL, 0))
        die(2, "TLS start failed");
    const char *file = opt.cacert ? opt.cacert : getenv("CURL_CA_BUNDLE");
    if (!file) file = getenv("SSL_CERT_FILE");
    if (file && !*file) file = NULL;
    const char *dir = NULL;
    struct stat st;
    if (!file) dir = !stat(CA_APEX, &st) ? CA_APEX : !stat(CA_SYSTEM, &st) ? CA_SYSTEM : NULL;
    if (file) {
        if (mbedtls_x509_crt_parse_file(&ca, file) < 0 && !opt.insecure) die(77, "error setting certificate file: %s", file);
    } else if (!dir && !opt.insecure) die(77, "no CA certificates found");
    if (mbedtls_ssl_config_defaults(&conf, MBEDTLS_SSL_IS_CLIENT, MBEDTLS_SSL_TRANSPORT_STREAM, MBEDTLS_SSL_PRESET_DEFAULT))
        die(2, "TLS setup failed");
    mbedtls_ssl_conf_ciphersuites(&conf, suites);
    if (dir) mbedtls_ssl_conf_ca_cb(&conf, ca_lookup, (void *)dir);
    else mbedtls_ssl_conf_ca_chain(&conf, &ca, NULL);
    mbedtls_ssl_conf_rng(&conf, mbedtls_ctr_drbg_random, &drbg);
    mbedtls_ssl_conf_min_tls_version(&conf, MBEDTLS_SSL_VERSION_TLS1_2);
    if (opt.cert) {
        char path[512];
        snprintf(path, sizeof path, "%s", opt.cert);
        const char *pass = opt.pass;
        char *colon = strchr(path, ':');
        if (colon) { *colon = 0; pass = colon + 1; }
        const char *key = opt.key ? opt.key : path;
        if (mbedtls_x509_crt_parse_file(&own, path) ||
            mbedtls_pk_parse_keyfile(&own_key, key, pass, mbedtls_ctr_drbg_random, &drbg) ||
            mbedtls_ssl_conf_own_cert(&conf, &own, &own_key))
            die(58, "problem with the local certificate");
    }
    tls_ready = 1;
}

static int raw_send(void *p, const unsigned char *b, size_t n) {
    ssize_t r = send(*(int *)p, b, n, MSG_NOSIGNAL);
    return r < 0 ? MBEDTLS_ERR_SSL_INTERNAL_ERROR : (int)r;
}

static int raw_recv(void *p, unsigned char *b, size_t n) {
    ssize_t r = recv(*(int *)p, b, n, 0);
    return r < 0 ? MBEDTLS_ERR_SSL_INTERNAL_ERROR : (int)r;
}

int net_read(void *p, size_t n) {
    if (!c.tls) return raw_recv(&c.fd, p, n);
    int k;
    do {
        k = mbedtls_ssl_read(&c.ssl, p, n);
    } while (k == MBEDTLS_ERR_SSL_WANT_READ || k == MBEDTLS_ERR_SSL_WANT_WRITE || k == MBEDTLS_ERR_SSL_RECEIVED_NEW_SESSION_TICKET);
    return k == MBEDTLS_ERR_SSL_PEER_CLOSE_NOTIFY ? 0 : k;
}

void net_write(const void *p, size_t n) {
    const unsigned char *b = p;
    while (n) {
        int r = c.tls ? mbedtls_ssl_write(&c.ssl, b, n) : raw_send(&c.fd, b, n);
        if (r == MBEDTLS_ERR_SSL_WANT_READ || r == MBEDTLS_ERR_SSL_WANT_WRITE) continue;
        if (r <= 0) die(55, "Send failure");
        b += r;
        n -= r;
    }
}

static void bind_iface(int fd, int family) {
    if (!opt.iface) return;
    const char *name = opt.iface;
    if (!strncmp(name, "if!", 3)) name += 3;
    if (!setsockopt(fd, SOL_SOCKET, SO_BINDTODEVICE, name, strlen(name))) return;
    struct ifaddrs *all, *a;
    struct addrinfo hint = { .ai_family = family, .ai_flags = AI_NUMERICHOST }, *res;
    int ok = 0;
    if (!getifaddrs(&all)) {
        for (a = all; a && !ok; a = a->ifa_next)
            if (a->ifa_addr && a->ifa_addr->sa_family == family && !strcmp(a->ifa_name, name))
                ok = !bind(fd, a->ifa_addr, family == AF_INET ? sizeof(struct sockaddr_in) : sizeof(struct sockaddr_in6));
        freeifaddrs(all);
    }
    if (!ok && !getaddrinfo(name, NULL, &hint, &res)) {
        ok = !bind(fd, res->ai_addr, res->ai_addrlen);
        freeaddrinfo(res);
    }
    if (!ok) die(45, "bind failed on %s", name);
}

static int race(struct addrinfo **a, int n) {
    struct pollfd p[16];
    int open = 0, next = 0;
    while (next < n || open) {
        if (next < n) {
            struct addrinfo *x = a[next++];
            int fd = socket(x->ai_family, x->ai_socktype, x->ai_protocol);
            if (fd < 0) continue;
            bind_iface(fd, x->ai_family);
            fcntl(fd, F_SETFL, O_NONBLOCK);
            if (!connect(fd, x->ai_addr, x->ai_addrlen) || errno == EINPROGRESS) p[open++] = (struct pollfd){ fd, POLLOUT, 0 };
            else close(fd);
        }
        if (!open) continue;
        if (poll(p, open, next < n ? 200 : -1) <= 0) continue;
        for (int i = 0; i < open; i++) {
            if (!p[i].revents) continue;
            int err = 0;
            socklen_t len = sizeof err;
            getsockopt(p[i].fd, SOL_SOCKET, SO_ERROR, &err, &len);
            if (!err) {
                int fd = p[i].fd;
                for (int k = 0; k < open; k++)
                    if (k != i) close(p[k].fd);
                fcntl(fd, F_SETFL, 0);
                return fd;
            }
            close(p[i].fd);
            p[i--] = p[--open];
        }
    }
    return -1;
}

static int dns_wire(const Url *server, const char *host, int type, char ips[][INET6_ADDRSTRLEN], int max);

static int resolve(const char *host, const char *port, int main_req, struct addrinfo **list, int max) {
    char names[16][INET6_ADDRSTRLEN];
    int count = 0;
    for (int i = 0; i < opt.resolve.n && !count; i++) {
        char rule[600];
        snprintf(rule, sizeof rule, "%s", opt.resolve.v[i] + (opt.resolve.v[i][0] == '+'));
        char *p = strchr(rule, ':'), *q = p ? strchr(p + 1, ':') : NULL;
        if (!q) continue;
        *p++ = 0;
        *q++ = 0;
        if ((strcmp(rule, "*") && strcasecmp(rule, host)) || strcmp(p, port)) continue;
        for (char *t = strtok(q, ","); t && count < 16; t = strtok(NULL, ",")) {
            size_t n = strlen(t);
            if (*t == '[' && t[n - 1] == ']') t[n - 1] = 0, t++;
            snprintf(names[count++], INET6_ADDRSTRLEN, "%s", t);
        }
    }
    struct in6_addr tmp;
    if (!count && opt.doh && main_req && !inet_pton(AF_INET, host, &tmp) && !inet_pton(AF_INET6, host, &tmp)) {
        Url server;
        parse_url(opt.doh, &server);
        if (!server.tls) die(1, "DoH needs https");
        int v6 = socket(AF_INET6, SOCK_DGRAM, 0);
        struct sockaddr_in6 probe = { .sin6_family = AF_INET6, .sin6_port = htons(53) };
        inet_pton(AF_INET6, "2001:4860:4860::8888", &probe.sin6_addr);
        int has6 = opt.family == AF_INET6 || (v6 >= 0 && !connect(v6, (void *)&probe, sizeof probe));
        if (v6 >= 0) close(v6);
        if (opt.family != AF_INET6) count = dns_wire(&server, host, 1, names, 8);
        if (opt.family != AF_INET && has6) count += dns_wire(&server, host, 28, names + count, 8);
        net_drop();
        net_timer(1);
        if (!count) die(6, "Could not resolve host: %s", host);
    }
    struct addrinfo hint = { .ai_family = opt.family, .ai_socktype = SOCK_STREAM }, *res;
    struct addrinfo *v4[16], *v6[16];
    int n4 = 0, n6 = 0, first6 = -1;
    for (int k = 0; k < (count ? count : 1); k++) {
        hint.ai_flags = count ? AI_NUMERICHOST : 0;
        if (getaddrinfo(count ? names[k] : host, port, &hint, &res)) continue;
        for (struct addrinfo *a = res; a; a = a->ai_next) {
            if (first6 < 0) first6 = a->ai_family == AF_INET6;
            if (a->ai_family == AF_INET6 && n6 < 16) v6[n6++] = a;
            else if (a->ai_family == AF_INET && n4 < 16) v4[n4++] = a;
        }
    }
    int n = 0;
    for (int i = 0; i < 16 && n < max; i++) {
        struct addrinfo *x = i < n6 ? v6[i] : NULL, *y = i < n4 ? v4[i] : NULL;
        if (!first6) { struct addrinfo *s = x; x = y; y = s; }
        if (x && n < max) list[n++] = x;
        if (y && n < max) list[n++] = y;
    }
    return n;
}

static void socks5(const Proxy *px, const char *host, const char *port, const struct sockaddr_storage *local) {
    unsigned char b[600];
    int auth = px->user[0] != 0;
    unsigned char hello[] = { 5, auth ? 2 : 1, 0, 2 };
    net_write(hello, auth ? 4 : 3);
    if (net_read(b, 2) != 2 || b[0] != 5 || b[1] == 0xff) die(97, "SOCKS5 handshake failed");
    if (b[1] == 2) {
        const char *colon = strchr(px->user, ':');
        size_t ul = colon ? (size_t)(colon - px->user) : strlen(px->user), pl = colon ? strlen(colon + 1) : 0, n = 0;
        b[n++] = 1;
        b[n++] = ul;
        memcpy(b + n, px->user, ul); n += ul;
        b[n++] = pl;
        if (pl) memcpy(b + n, colon + 1, pl);
        net_write(b, n + pl);
        if (net_read(b, 2) != 2 || b[1]) die(97, "SOCKS5 login failed");
    }
    size_t n = 3;
    b[0] = 5; b[1] = 1; b[2] = 0;
    struct in6_addr ip;
    if (local) {
        if (local->ss_family == AF_INET) { b[n++] = 1; memcpy(b + n, &((const struct sockaddr_in *)local)->sin_addr, 4); n += 4; }
        else { b[n++] = 4; memcpy(b + n, &((const struct sockaddr_in6 *)local)->sin6_addr, 16); n += 16; }
    } else if (inet_pton(AF_INET, host, &ip)) { b[n++] = 1; memcpy(b + n, &ip, 4); n += 4; }
    else if (inet_pton(AF_INET6, host, &ip)) { b[n++] = 4; memcpy(b + n, &ip, 16); n += 16; }
    else {
        size_t l = strlen(host);
        b[n++] = 3; b[n++] = l;
        memcpy(b + n, host, l); n += l;
    }
    int num = atoi(port);
    b[n++] = num >> 8;
    b[n++] = num;
    net_write(b, n);
    if (net_read(b, 4) != 4 || b[1]) die(97, "SOCKS5 connect failed");
    size_t left = b[3] == 1 ? 6 : b[3] == 4 ? 18 : 0;
    if (b[3] == 3) {
        if (net_read(b, 1) != 1) die(97, "SOCKS5 connect failed");
        left = b[0] + 2;
    }
    while (left) {
        int k = net_read(b, left);
        if (k <= 0) die(97, "SOCKS5 connect failed");
        left -= k;
    }
}

static void tunnel(const Proxy *px, const Url *u) {
    Buf req = {0}, got = {0};
    char line[700];
    int v6 = strchr(u->host, ':') != NULL;
    snprintf(line, sizeof line, "CONNECT %s%s%s:%s HTTP/1.1\r\nHost: %s%s%s:%s\r\nUser-Agent: " AGENT "\r\n",
             v6 ? "[" : "", u->host, v6 ? "]" : "", u->port, v6 ? "[" : "", u->host, v6 ? "]" : "", u->port);
    buf_str(&req, line);
    if (px->user[0]) {
        buf_str(&req, "Proxy-Authorization: Basic ");
        base64(&req, px->user, strlen(px->user));
        buf_str(&req, "\r\n");
    }
    buf_str(&req, "\r\n");
    net_write(req.p, req.n);
    free(req.p);
    do {
        char ch;
        if (got.n > 16384 || net_read(&ch, 1) != 1) die(56, "Proxy CONNECT aborted");
        buf_add(&got, &ch, 1);
    } while (got.n < 4 || memcmp(got.p + got.n - 4, "\r\n\r\n", 4));
    int code = 0;
    sscanf(got.p, "HTTP/%*s %d", &code);
    free(got.p);
    if (code / 100 != 2) die(56, "CONNECT tunnel failed, response %d", code);
}

void net_drop(void) {
    if (c.tls) {
        mbedtls_ssl_close_notify(&c.ssl);
        mbedtls_ssl_free(&c.ssl);
    }
    if (c.fd >= 0) close(c.fd);
    c.fd = -1;
    c.open = c.tls = c.h2 = 0;
}

int net_h2(void) { return c.h2; }

int net_open(const Url *u, const Proxy *px, int main_req) {
    char key[1100];
    snprintf(key, sizeof key, "%d %s %s %s %s %s %s %d", u->tls, u->host, u->port,
             px ? px->type : "", px ? px->host : "", px ? px->port : "", px ? px->user : "", main_req);
    if (c.open && !strcmp(key, c.key)) return 1;
    net_drop();
    net_timer(1);
    const char *host = px ? px->host : u->host, *port = px ? px->port : u->port;
    struct addrinfo *list[16];
    struct sockaddr_storage target = {0};
    int local = px && !strcmp(px->type, "socks5");
    if (local) {
        if (!resolve(u->host, u->port, main_req, list, 1)) die(6, "Could not resolve host: %s", u->host);
        memcpy(&target, list[0]->ai_addr, list[0]->ai_addrlen);
    }
    int n = resolve(host, port, main_req && !px, list, 16);
    if (!n) die(px ? 5 : 6, "Could not resolve %s: %s", px ? "proxy" : "host", host);
    if (main_req && !net.dns) net.dns = now();
    c.fd = race(list, n);
    if (c.fd < 0) die(7, "Failed to connect to %s port %s", host, port);
    setsockopt(c.fd, IPPROTO_TCP, TCP_NODELAY, &(int){1}, sizeof(int));
    struct sockaddr_storage sa;
    socklen_t sl = sizeof sa;
    char svc[8];
    if (main_req && !getpeername(c.fd, (void *)&sa, &sl) && !getnameinfo((void *)&sa, sl, net.ip, sizeof net.ip, svc, sizeof svc, NI_NUMERICHOST | NI_NUMERICSERV))
        net.port = atoi(svc);
    sl = sizeof sa;
    if (main_req && !getsockname(c.fd, (void *)&sa, &sl) && !getnameinfo((void *)&sa, sl, net.local, sizeof net.local, svc, sizeof svc, NI_NUMERICHOST | NI_NUMERICSERV))
        net.local_port = atoi(svc);
    if (main_req) net.connects++;
    if (opt.verbose) fprintf(stderr, "* Connected to %s (%s) port %s\n", host, net.ip, port);
    if (px && !strncmp(px->type, "socks5", 6)) socks5(px, u->host, u->port, local ? &target : NULL);
    else if (px && u->tls) tunnel(px, u);
    if (main_req) net.tcp = now();
    if (u->tls) {
        tls_init();
        int unchecked = main_req && opt.insecure;
        mbedtls_ssl_conf_authmode(&conf, unchecked ? MBEDTLS_SSL_VERIFY_NONE : MBEDTLS_SSL_VERIFY_OPTIONAL);
        mbedtls_ssl_conf_alpn_protocols(&conf, main_req && !opt.h1 ? alpn_h2 : alpn_h1);
        mbedtls_ssl_init(&c.ssl);
        c.tls = 1;
        if (mbedtls_ssl_setup(&c.ssl, &conf) || mbedtls_ssl_set_hostname(&c.ssl, u->host)) die(35, "TLS setup failed");
        mbedtls_ssl_set_bio(&c.ssl, &c.fd, raw_send, raw_recv, NULL);
        int r;
        while ((r = mbedtls_ssl_handshake(&c.ssl))) {
            if (r == MBEDTLS_ERR_SSL_WANT_READ || r == MBEDTLS_ERR_SSL_WANT_WRITE) continue;
            char e[100];
            mbedtls_strerror(r, e, sizeof e);
            die(35, "TLS handshake failed: %s", e);
        }
        uint32_t bad = unchecked ? 0 : mbedtls_ssl_get_verify_result(&c.ssl);
        if (bad) {
            char why[256];
            mbedtls_x509_crt_verify_info(why, sizeof why, "", bad);
            why[strcspn(why, "\n")] = 0;
            net.verify = 1;
            die(60, "SSL certificate problem: %s%s", why, bad & MBEDTLS_X509_BADCERT_FUTURE ? " (not yet valid)" : "");
        }
        const char *proto = mbedtls_ssl_get_alpn_protocol(&c.ssl);
        c.h2 = proto && !strcmp(proto, "h2");
        if (main_req) net.tls = now();
        if (opt.verbose)
            fprintf(stderr, "* SSL connection using %s / %s\n", mbedtls_ssl_get_version(&c.ssl), mbedtls_ssl_get_ciphersuite(&c.ssl));
    }
    c.open = 1;
    strcpy(c.key, key);
    return 0;
}

static size_t skip_name(const unsigned char *p, size_t n, size_t i) {
    while (i < n) {
        if (!p[i]) return i + 1;
        if (p[i] >= 0xc0) return i + 2;
        i += p[i] + 1;
    }
    return n;
}

static int dns_wire(const Url *server, const char *host, int type, char ips[][INET6_ADDRSTRLEN], int max) {
    unsigned char q[300] = { 0, 0, 1, 0, 0, 1 };
    size_t n = 12;
    for (const char *s = host; *s;) {
        size_t l = strcspn(s, ".");
        if (!l || l > 63 || n + l + 6 > sizeof q) die(6, "Could not resolve host: %s", host);
        q[n++] = l;
        memcpy(q + n, s, l);
        n += l;
        s += l;
        if (*s == '.') s++;
    }
    q[n++] = 0;
    q[n++] = 0; q[n++] = type;
    q[n++] = 0; q[n++] = 1;
    Buf out = {0};
    Req rq = { .method = "POST", .body = q, .blen = n };
    list_add(&rq.hdr, "User-Agent: " AGENT);
    list_add(&rq.hdr, "Accept: application/dns-message");
    list_add(&rq.hdr, "Content-Type: application/dns-message");
    http_send(server, NULL, &rq, 0, &out);
    list_free(&rq.hdr);
    const unsigned char *p = (unsigned char *)out.p;
    size_t size = out.n;
    int count = 0;
    if (size > 12 && !(p[3] & 15)) {
        size_t i = 12;
        for (int k = p[4] << 8 | p[5]; k > 0; k--) i = skip_name(p, size, i) + 4;
        for (int k = p[6] << 8 | p[7]; k > 0 && count < max; k--) {
            i = skip_name(p, size, i);
            if (i + 10 > size) break;
            int t = p[i] << 8 | p[i + 1], l = p[i + 8] << 8 | p[i + 9];
            i += 10;
            if (i + l > size) break;
            if (t == type && l == (type == 1 ? 4 : 16))
                inet_ntop(type == 1 ? AF_INET : AF_INET6, p + i, ips[count++], INET6_ADDRSTRLEN);
            i += l;
        }
    }
    free(out.p);
    return count;
}
