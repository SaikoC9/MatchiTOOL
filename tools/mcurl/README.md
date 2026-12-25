# mcurl

HTTP and HTTPS client installed as `curl`. TLS: mbedTLS 3.6.8. HTTP/2: nghttp2 1.71.0. Decompression: system zlib, brotli 1.1.0, zstd 1.5.6.

## Build

```sh
# needs: make tar bzip2 curl python3
bash build.sh
```

Uses the newest NDK in `~/Android/Sdk/ndk`, or `ANDROID_NDK_HOME`. `HOST=1 bash build.sh` builds `mcurl-host` for testing on the PC.

## Options

- Request: `-X -H (@file) -d --data-raw --data-binary --data-urlencode --json -G -F --form-string -T -A -e --url`
- Auth and cookies: `-u`, `user:pass@host`, `--location-trusted`, `-b -c`, `-E --key --pass`
- Proxy: `-x` (http, socks5, socks5h), `-U`, `--noproxy`, `http_proxy`, `https_proxy`, `all_proxy`, `no_proxy`
- Output: `-o -O -J --output-dir --create-dirs -C -r -D -i -I -s -S -v -N -w`
- Errors and retry: `-f --fail-with-body --retry --retry-delay --retry-max-time --retry-connrefused --retry-all-errors`
- Network: `--resolve -4 -6 --interface --doh-url -m --connect-timeout -L --max-redirs`
- Other: `-K --compressed --http1.1 --cacert -k`

## Not supported

FTP and other non-HTTP protocols, HTTP/3, HTTPS and SOCKS4 proxies, Digest and NTLM auth, `--limit-rate`, `-y -Y`, `-z`, progress meter.

Uploads are read into memory.
