#include "mcurl.h"
#include <zlib.h>
#include <zstd.h>
#include <brotli/decode.h>

extern const char *cur_url, *cur_out;
extern int cur_remote;
extern char out_name[4096];

static FILE *out, *dumpf;
static enum { RAW, GZIP, BR, ZSTD } enc;
static z_stream z;
static BrotliDecoderState *br;
static ZSTD_DStream *zs;
static int z_started, server_name;

static void make_dirs(char *path) {
    for (char *p = path + 1; *p; p++)
        if (*p == '/') {
            *p = 0;
            mkdir(path, 0755);
            *p = '/';
        }
}

void url_file_name(const char *url, char *dst, size_t cap) {
    const char *p = strstr(url, "://");
    p = p ? p + 3 : url;
    p += strcspn(p, "/?#");
    size_t n = strcspn(p, "?#");
    while (n && p[n - 1] == '/') n--;
    size_t s = n;
    while (s && p[s - 1] != '/') s--;
    snprintf(dst, cap, "%.*s", (int)(n - s), p + s);
}

static void pick_name(char *dst, size_t cap) {
    const char *name = cur_out;
    char tmp[1024] = "";
    server_name = 0;
    if (cur_remote) {
        url_file_name(cur_url, tmp, sizeof tmp);
        const char *f = opt.header_name ? strcasestr(resp.disposition, "filename=") : NULL;
        if (f) {
            server_name = 1;
            f += 9;
            char q = *f == '"' ? '"' : ';';
            if (*f == '"') f++;
            snprintf(tmp, sizeof tmp, "%.*s", (int)strcspn(f, q == '"' ? "\"" : ";"), f);
            char *slash = strrchr(tmp, '/');
            if (slash) memmove(tmp, slash + 1, strlen(slash));
        }
        if (!*tmp || !strcmp(tmp, ".") || !strcmp(tmp, "..")) die(23, "Remote file name has no length");
        name = tmp;
    }
    if (!name || !strcmp(name, "-")) *dst = 0;
    else snprintf(dst, cap, "%s%s%s", opt.out_dir ? opt.out_dir : "", opt.out_dir ? "/" : "", name);
}

static FILE *output(void) {
    if (out) return out;
    pick_name(out_name, sizeof out_name);
    if (!*out_name) return out = stdout;
    if (opt.create_dirs) make_dirs(out_name);
    /* after a redirect, -O may name another file than the one -C - measured */
    struct stat st;
    if (opt.resume_auto && opt.resume > 0 && resp.code == 206 && (stat(out_name, &st) || st.st_size != opt.resume))
        die(33, "cannot resume: %.400s is not the file that was measured", out_name);
    out = fopen(out_name, opt.resume > 0 && resp.code == 206 ? "ab" : server_name ? "wbx" : "wb");
    if (!out) die(23, "cannot open %s", out_name);
    return out;
}

static void put(const void *p, size_t n) {
    if (n && fwrite(p, 1, n, output()) != n) die(23, "Failure writing output");
    if (opt.no_buffer) fflush(output());
}

static void dump(const char *line, size_t n) {
    if (!opt.dump) return;
    if (!dumpf) dumpf = strcmp(opt.dump, "-") ? fopen(opt.dump, "wb") : stdout;
    if (!dumpf) die(23, "cannot open %s", opt.dump);
    fwrite(line, 1, n, dumpf);
    fputs("\r\n", dumpf);
    fflush(dumpf);
}

static const char *value(const char *line, const char *name) {
    size_t n = strlen(name);
    if (strncasecmp(line, name, n) || line[n] != ':') return NULL;
    return line + n + 1 + strspn(line + n + 1, " \t");
}

extern const Url *cur_parsed;

void sink_header_line(const char *line, size_t n) {
    const char *v;
    resp.head_bytes += n + 2;
    if (!strncmp(line, "HTTP/", 5)) {
        const char *sp = strchr(line, ' ');
        resp.code = sp ? atoi(sp) : 0;
        resp.version = line[5] == '2' ? 2 : line[7] == '0' ? 10 : 11;
        *resp.location = *resp.type = *resp.encoding = *resp.disposition = *resp.retry_after = 0;
    } else if ((v = value(line, "location"))) snprintf(resp.location, sizeof resp.location, "%s", v);
    else if ((v = value(line, "content-type"))) snprintf(resp.type, sizeof resp.type, "%s", v);
    else if ((v = value(line, "content-encoding"))) snprintf(resp.encoding, sizeof resp.encoding, "%s", v);
    else if ((v = value(line, "content-disposition"))) snprintf(resp.disposition, sizeof resp.disposition, "%s", v);
    else if ((v = value(line, "retry-after"))) snprintf(resp.retry_after, sizeof resp.retry_after, "%s", v);
    else if ((v = value(line, "set-cookie"))) cookie_set(cur_parsed, v);
    if (opt.verbose && n) fprintf(stderr, "< %s\n", line);
    dump(line, n);
    if ((opt.include || opt.head) && !(opt.fail && !opt.fail_body && resp.code >= 400)) {
        put(line, n);
        put("\r\n", 2);
    }
}

void sink_headers_done(const Url *u) {
    (void)u;
    int code = resp.code;
    resp.redirect = opt.follow && *resp.location &&
                    (code == 301 || code == 302 || code == 303 || code == 307 || code == 308);
    int transient = code == 408 || code == 429 || code == 500 || (code >= 502 && code <= 504) || code == 522 || code == 524;
    resp.retry = !resp.redirect && can_retry && (transient || (opt.retry_all && code >= 400));
    resp.discard = resp.redirect || resp.retry;
    enc = RAW;
    if (opt.compressed && *resp.encoding) {
        if (!strcasecmp(resp.encoding, "gzip") || !strcasecmp(resp.encoding, "x-gzip") || !strcasecmp(resp.encoding, "deflate")) enc = GZIP;
        else if (!strcasecmp(resp.encoding, "br")) enc = BR;
        else if (!strcasecmp(resp.encoding, "zstd")) enc = ZSTD;
        else if (strcasecmp(resp.encoding, "identity")) die(61, "Unrecognized content encoding: %s", resp.encoding);
    }
    if (resp.discard) return;
    if (opt.fail && code >= 400) {
        if (!opt.fail_body) die(22, "The requested URL returned error: %d", code);
    }
    if (opt.resume > 0) {
        if (code == 416) resp.discard = 1;
        else if (code != 206) die(33, "HTTP server doesn't support byte ranges");
    }
}

static void gzip(const void *p, size_t n) {
    unsigned char tmp[16384];
    if (!z_started) {
        memset(&z, 0, sizeof z);
        if (inflateInit2(&z, 47) != Z_OK) die(61, "decompression failed");
        z_started = 1;
    }
    z.next_in = (void *)p;
    z.avail_in = n;
    int r;
    do {
        z.next_out = tmp;
        z.avail_out = sizeof tmp;
        r = inflate(&z, Z_NO_FLUSH);
        if (r == Z_DATA_ERROR && !z.total_out && !strcasecmp(resp.encoding, "deflate")) {
            inflateReset2(&z, -15);
            z.next_in = (void *)p;
            z.avail_in = n;
            r = Z_OK;
            continue;
        }
        if (r != Z_OK && r != Z_STREAM_END && r != Z_BUF_ERROR) die(61, "Error while processing content unencoding");
        put(tmp, sizeof tmp - z.avail_out);
    } while (r == Z_OK && (z.avail_in || !z.avail_out));
}

static void brotli(const void *p, size_t n) {
    unsigned char tmp[16384];
    const uint8_t *in = p;
    if (!br) br = BrotliDecoderCreateInstance(NULL, NULL, NULL);
    BrotliDecoderResult r;
    do {
        uint8_t *next = tmp;
        size_t room = sizeof tmp;
        r = BrotliDecoderDecompressStream(br, &n, &in, &room, &next, NULL);
        if (r == BROTLI_DECODER_RESULT_ERROR) die(61, "Error while processing content unencoding");
        put(tmp, sizeof tmp - room);
    } while (r == BROTLI_DECODER_RESULT_NEEDS_MORE_OUTPUT);
}

static void zstd(const void *p, size_t n) {
    unsigned char tmp[16384];
    ZSTD_inBuffer in = { p, n, 0 };
    ZSTD_outBuffer o;
    if (!zs) zs = ZSTD_createDStream();
    do {
        o = (ZSTD_outBuffer){ tmp, sizeof tmp, 0 };
        if (ZSTD_isError(ZSTD_decompressStream(zs, &o, &in))) die(61, "Error while processing content unencoding");
        put(tmp, o.pos);
    } while (in.pos < in.size || o.pos == o.size);
}

void sink_body(const void *p, size_t n) {
    if (resp.discard) return;
    resp.down += n;
    if (opt.head) return;
    if (enc == GZIP) gzip(p, n);
    else if (enc == BR) brotli(p, n);
    else if (enc == ZSTD) zstd(p, n);
    else put(p, n);
}

void sink_touch(void) { output(); }

void sink_end(void) {
    if (z_started) inflateEnd(&z);
    if (br) BrotliDecoderDestroyInstance(br);
    if (zs) ZSTD_freeDStream(zs);
    z_started = 0;
    br = NULL;
    zs = NULL;
    if (out && out != stdout) fclose(out);
    else if (out) fflush(out);
    if (dumpf && dumpf != stdout) fclose(dumpf);
    out = dumpf = NULL;
}
