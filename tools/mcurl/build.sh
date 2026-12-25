#!/usr/bin/env bash
# Builds mcurl. OPT=-Os tries another optimization level (output mcurl-Os).
# INSTALL=1 also installs it as assets/bin/curl and updates its hash.
set -euo pipefail
cd "$(dirname "$0")"
ROOT=$(cd ../.. && pwd)
OUT="$ROOT/app/src/main/assets/bin/curl"

if [ "${HOST:-}" = 1 ]; then
  CC=cc; AR=ar; ARCH=""
  BIN_OUT=mcurl-host; BUILD=build-host
else
  NDK=${ANDROID_NDK_HOME:-$(ls -d "$HOME"/Android/Sdk/ndk/* 2>/dev/null | sort -V | tail -1 || true)}
  [ -d "$NDK" ] || { echo "NDK not found: set ANDROID_NDK_HOME"; exit 1; }
  TOOLS="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin"
  CC="$TOOLS/aarch64-linux-android26-clang"; AR="$TOOLS/llvm-ar"; ARCH="-march=armv8-a+crypto -flto"
  BIN_OUT=mcurl; BUILD=build
fi

OPT=${OPT:--O2}
NGV=1.71.0
[ "$OPT" = -O2 ] || BIN_OUT=$BIN_OUT$OPT

GH=https://github.com
get() {
  [ -f "$1" ] || curl -fL -o "$1" "$GH/$2"
  echo "$3  $1" | sha256sum -c -
}
get mbedtls-3.6.8.tar.bz2 Mbed-TLS/mbedtls/releases/download/mbedtls-3.6.8/mbedtls-3.6.8.tar.bz2 bc54b818e87f49c0b3281dd85d24adaede0e63b4e822e3fbd49c005a38b9595b
get nghttp2-$NGV.tar.gz nghttp2/nghttp2/releases/download/v$NGV/nghttp2-$NGV.tar.gz 0cdd35ecec77919b4b7b245f87fe8d2216e3d62da854eb0838c594ff058042fc
get brotli-1.1.0.tar.gz google/brotli/archive/refs/tags/v1.1.0.tar.gz e720a6ca29428b803f4ad165371771f5398faba397edf6778837a18599ea13ff
get zstd-1.5.6.tar.gz facebook/zstd/releases/download/v1.5.6/zstd-1.5.6.tar.gz 8c29e06cf42aacc1eafc4077ae2ec6c6fcb96a626157e0593d5e82a34fd403c1

rm -rf "$BUILD" && mkdir -p "$BUILD/obj"
for f in mbedtls-*.tar.* nghttp2-$NGV.tar.gz brotli-*.tar.* zstd-*.tar.*; do tar xf "$f" -C "$BUILD"; done
MBED=$BUILD/mbedtls-3.6.8 NG=$BUILD/nghttp2-$NGV/lib BR=$BUILD/brotli-1.1.0/c ZS=$BUILD/zstd-1.5.6/lib
DEF=-DMBEDTLS_X509_TRUSTED_CERTIFICATE_CALLBACK
CF="$OPT $ARCH -ffunction-sections -fdata-sections"

make -s -C $MBED/library -j"$(nproc)" static CC="$CC" AR="$AR" CFLAGS="$CF $DEF -DMBEDTLS_SHA256_USE_A64_CRYPTO_IF_PRESENT"

i=0
for src in $NG/*.c $BR/common/*.c $BR/dec/*.c $ZS/common/*.c $ZS/decompress/*.c; do
  i=$((i + 1))
  $CC $CF -DHAVE_ARPA_INET_H -DHAVE_NETINET_IN_H -DNGHTTP2_STATICLIB -DZSTD_DISABLE_ASM -DZSTD_LEGACY_SUPPORT=0 \
    -I$NG/includes -I$BR/include -I$ZS -I$ZS/common -c "$src" -o "$BUILD/obj/$i.o"
done
$AR rcs $BUILD/libdeps.a $BUILD/obj/*.o

$CC $CF -Wall -Wextra $DEF -DNGHTTP2_STATICLIB ${EXTRA:-} -I$MBED/include -I$NG/includes -I$BR/include -I$ZS \
  main.c util.c net.c http.c sink.c extra.c \
  $BUILD/libdeps.a $MBED/library/libmbedtls.a $MBED/library/libmbedx509.a $MBED/library/libmbedcrypto.a -lz \
  -Wl,--gc-sections -Wl,--build-id=none -s -o $BIN_OUT

ls -l $BIN_OUT
sha256sum $BIN_OUT
if [ -n "$ARCH" ]; then
  echo "hardware AES instructions: $("$TOOLS/llvm-objdump" -d $BIN_OUT | grep -cw aese || true)"
  echo "hardware SHA-256 instructions: $("$TOOLS/llvm-objdump" -d $BIN_OUT | grep -cw sha256h || true)"
fi
[ "${INSTALL:-}" = 1 ] && [ "$BIN_OUT" = mcurl ] && [ -f "$OUT" ] || exit 0

OLD=$(sha256sum "$OUT" | cut -d' ' -f1)
NEW=$(sha256sum mcurl | cut -d' ' -f1)
cp mcurl "$OUT"
sed -i "s/$OLD/$NEW/g; s/nghttp2 [0-9]*\.[0-9]*\.[0-9]*/nghttp2 $NGV/g" "$ROOT/NOTICE.md" "$ROOT/docs/BINARIES.md"
python3 "$ROOT/scripts/gen_binary_hashes.py"
echo "curl $NEW"
