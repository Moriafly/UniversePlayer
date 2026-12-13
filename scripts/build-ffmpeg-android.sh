#!/usr/bin/env bash
set -euo pipefail
export PATH="/usr/bin:$PATH"

abi="$1"
api_level="$2"
ndk="$3"
archive="$4"
work_dir="$5"
output_dir="$6"

case "$abi" in
  arm64-v8a) arch=aarch64; target=aarch64-linux-android ;;
  x86_64) arch=x86_64; target=x86_64-linux-android ;;
  *) echo "Unsupported Android ABI: $abi" >&2; exit 1 ;;
esac

case "$(uname -s)" in
  MINGW*|MSYS*|CYGWIN*)
    host=windows-x86_64
    executable=.exe
    ndk="$(cygpath -u "$ndk")"
    archive="$(cygpath -u "$archive")"
    work_dir="$(cygpath -u "$work_dir")"
    output_dir="$(cygpath -u "$output_dir")"
    ;;
  Darwin) host=darwin-x86_64; executable= ;;
  Linux) host=linux-x86_64; executable= ;;
  *) echo "Unsupported build host: $(uname -s)" >&2; exit 1 ;;
esac

toolchain="$ndk/toolchains/llvm/prebuilt/$host/bin"
if [[ ! -x "$toolchain/clang$executable" ]]; then
  echo "Android NDK clang not found in $toolchain" >&2
  exit 1
fi
export PATH="$toolchain:/usr/bin:$PATH"
mkdir -p "$work_dir/source" "$work_dir/objects" "$output_dir"
tar -xf "$archive" -C "$work_dir/source" --strip-components=1
cd "$work_dir/objects"

"$work_dir/source/configure" \
  --target-os=android --arch="$arch" --enable-cross-compile \
  --cc="clang$executable" --ar="llvm-ar$executable" \
  --ranlib="llvm-ranlib$executable" --nm="llvm-nm$executable" \
  --strip="llvm-strip$executable" \
  --extra-cflags="--target=$target$api_level" \
  --extra-ldflags="--target=$target$api_level" \
  --disable-all --disable-autodetect --disable-network --disable-x86asm \
  --enable-static --disable-shared --enable-pic --enable-small \
  --enable-version3 --enable-avformat --enable-avcodec --enable-avutil --enable-swresample --enable-avfilter \
  --enable-filter=abuffer,abuffersink,atempo \
  --enable-protocol=fd \
  --enable-demuxer=aac,ac3,eac3,aiff,ape,asf,ass,avi,caf,dsf,flac,flv,iff,matroska,mov,mp3,mpegps,mpegts,ogg,srt,tta,wav,wv \
  --enable-parser=aac,ac3,flac,mpegaudio,opus,vorbis \
  --enable-decoder=aac,ac3,eac3,alac,ape,flac,mp3float,opus,vorbis,tta,wavpack \
  --enable-decoder=wmav1,wmav2,wmapro,wmalossless,wmavoice \
  --enable-decoder=dsd_lsbf,dsd_lsbf_planar,dsd_msbf,dsd_msbf_planar,dst \
  --enable-decoder=pcm_alaw,pcm_mulaw,pcm_u8,pcm_s8,pcm_s16le,pcm_s16be,pcm_s16le_planar \
  --enable-decoder=pcm_s24le,pcm_s24be,pcm_s24le_planar,pcm_s32le,pcm_s32be,pcm_s32le_planar \
  --enable-decoder=pcm_f32le,pcm_f32be,pcm_f64le,pcm_f64be

make -j "${FFMPEG_JOBS:-4}"
make install-headers "INCDIR=$output_dir/include" "PKGCONFIGDIR=$work_dir/objects/pkgconfig"
for library in avfilter avformat avcodec swresample avutil; do
  cp "lib$library/lib$library.a" "$output_dir/"
done
