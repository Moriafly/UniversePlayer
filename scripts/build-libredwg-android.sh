#!/usr/bin/env bash
# Optional read-only DWG import JNI sibling; never invoked by the app at runtime.
set -euo pipefail
abi=$1
api=$2
ndk=$3
archive=$4
work=$5
output=$6
bridges=$7
case "$abi" in
  arm64-v8a) target=aarch64-linux-android ;;
  x86_64) target=x86_64-linux-android ;;
  *) echo "Unsupported DWG ABI: $abi" >&2; exit 1 ;;
esac
case "$(uname -s)" in
  Darwin*) ndk_host=darwin-x86_64; exe= ;;
  Linux*) ndk_host=linux-x86_64; exe= ;;
  MINGW*|MSYS*|CYGWIN*)
    ndk_host=windows-x86_64; exe=.exe
    ndk=$(cygpath -u "$ndk"); archive=$(cygpath -u "$archive")
    work=$(cygpath -u "$work"); output=$(cygpath -u "$output"); bridges=$(cygpath -u "$bridges")
    ;;
  *) echo "Unsupported build host" >&2; exit 1 ;;
esac
toolchain="$ndk/toolchains/llvm/prebuilt/$ndk_host/bin"
if [[ ! -x "$toolchain/clang$exe" ]]; then
  echo "Android NDK clang not found: $toolchain" >&2
  exit 1
fi
export PATH="$toolchain:/usr/bin:$PATH"
mkdir -p "$work" "$output"
tar -xf "$archive" -C "$work" --strip-components=1
cd "$work"
# Lower upstream's 790 MiB/4 GiB decoded section caps for this small-file importer.
grep -q '0x2f000000' src/decode.c
grep -q '0x2f000000' src/decode_r2007.c
grep -q 'dec.size > 0xff000000' src/decode.c
sed -i -e 's/0x2f000000/0x04000000/g' -e 's/dec.size > 0xff000000/dec.size > 0x04000000/'     src/decode.c src/decode_r2007.c
export CC="clang$exe --target=$target$api"
export AR="llvm-ar$exe" RANLIB="llvm-ranlib$exe" NM="llvm-nm$exe" STRIP="llvm-strip$exe"
export CFLAGS="-O1 -g0 -fPIC -ffunction-sections -fdata-sections -fvisibility=hidden -DNDEBUG"
export LDFLAGS="-Wl,-z,max-page-size=16384"
./configure --build="$(./build-aux/config.guess)" --host="$target" --disable-shared --enable-static   --disable-write --disable-dxf --disable-json --disable-bindings --disable-python --disable-docs   --disable-werror --disable-dependency-tracking
make -C src -j"${LIBREDWG_JOBS:-2}" libredwg.la
"clang$exe" --target="$target$api" -O2 -fPIC -fvisibility=hidden -shared -Wl,--exclude-libs,ALL -Wl,--gc-sections   -Wl,-z,max-page-size=16384 -Wl,-soname,libuniverse_dwg.so -Wl,--no-undefined -Iinclude   "$bridges/dwg_lyrics.c" "$bridges/dwg_lyrics_jni.c" src/.libs/libredwg.a -lm -pthread   -o "$output/libuniverse_dwg.so"
"llvm-strip$exe" --strip-unneeded "$output/libuniverse_dwg.so"
