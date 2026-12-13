#!/usr/bin/env bash
# Build shared wimlib for the packaged Android ABI; never invoked at runtime.
set -euo pipefail
abi=$1
api=$2
ndk=$3
archive=$4
work=$5
output=$6
case "$abi" in
  arm64-v8a) target=aarch64-linux-android; configure_host=aarch64-linux-android ;;
  x86_64) target=x86_64-linux-android; configure_host=x86_64-linux-android ;;
  *) echo "Unsupported WIM ABI: $abi" >&2; exit 1 ;;
esac
case "$(uname -s)" in
  Darwin*) ndk_host=darwin-x86_64; exe= ;;
  Linux*) ndk_host=linux-x86_64; exe= ;;
  MINGW*|MSYS*|CYGWIN*)
    ndk_host=windows-x86_64; exe=.exe
    ndk=$(cygpath -u "$ndk"); archive=$(cygpath -u "$archive")
    work=$(cygpath -u "$work"); output=$(cygpath -u "$output")
    ;;
  *) echo "Unsupported host" >&2; exit 1 ;;
esac
toolchain="$ndk/toolchains/llvm/prebuilt/$ndk_host/bin"
if [[ ! -x "$toolchain/clang$exe" ]]; then
  echo "Android NDK clang not found in $toolchain" >&2
  exit 1
fi
export PATH="$toolchain:/usr/bin:$PATH"
rm -rf -- "$work"
mkdir -p -- "$work" "$output/include"
tar -xf "$archive" -C "$work" --strip-components=1
cd "$work"
export CC="clang$exe --target=$target$api"
export AR="llvm-ar$exe"
export RANLIB="llvm-ranlib$exe"
export NM="llvm-nm$exe"
export STRIP="llvm-strip$exe"
export CFLAGS="-O2 -fPIC"
export LDFLAGS="-Wl,-z,max-page-size=16384"
./configure --build="$(./build-aux/config.guess)" --host="$configure_host" --enable-shared --disable-static --without-fuse   --without-ntfs-3g --disable-dependency-tracking
# Android packages the unversioned .so; its DT_SONAME must match the packaged filename.
make -j"${WIMLIB_JOBS:-4}" libwim.la libwim_la_LDFLAGS='-avoid-version -no-undefined'
cp .libs/libwim.so "$output/libwim.so"
cp include/wimlib.h "$output/include/wimlib.h"
