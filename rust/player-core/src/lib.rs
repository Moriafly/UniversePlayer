#![cfg(target_os = "android")]

use jni_sys::{JNIEnv, jboolean, jint, jobject};
use std::ffi::{c_char, c_int, c_void};
use std::ptr::null_mut;

const AVMEDIA_TYPE_AUDIO: c_int = 1;

#[link(name = "avformat", kind = "static")]
#[link(name = "avcodec", kind = "static")]
#[link(name = "avutil", kind = "static")]
unsafe extern "C" {
    fn av_dict_set_int(
        options: *mut *mut c_void,
        key: *const c_char,
        value: i64,
        flags: c_int,
    ) -> c_int;
    fn av_dict_free(options: *mut *mut c_void);
    fn avformat_open_input(
        context: *mut *mut c_void,
        url: *const c_char,
        format: *const c_void,
        options: *mut *mut c_void,
    ) -> c_int;
    fn avformat_find_stream_info(context: *mut c_void, options: *mut *mut c_void) -> c_int;
    fn av_find_best_stream(
        context: *mut c_void,
        media_type: c_int,
        wanted_stream: c_int,
        related_stream: c_int,
        decoder: *mut *const c_void,
        flags: c_int,
    ) -> c_int;
    fn avformat_close_input(context: *mut *mut c_void);
}

fn has_audio_stream(fd: jint) -> bool {
    if fd < 0 {
        return false;
    }

    let mut options = null_mut();
    let mut context = null_mut();
    // The caller keeps its descriptor open. FFmpeg's fd protocol duplicates it.
    unsafe {
        let configured = av_dict_set_int(&mut options, c"fd".as_ptr(), fd.into(), 0) >= 0
            && av_dict_set_int(&mut options, c"probesize".as_ptr(), 1_048_576, 0) >= 0
            && av_dict_set_int(&mut options, c"analyzeduration".as_ptr(), 2_000_000, 0) >= 0;
        let opened = configured
            && avformat_open_input(&mut context, c"fd:".as_ptr(), null_mut(), &mut options) >= 0;
        av_dict_free(&mut options);
        if !opened {
            return false;
        }

        avformat_find_stream_info(context, null_mut());
        let stream = av_find_best_stream(context, AVMEDIA_TYPE_AUDIO, -1, -1, null_mut(), 0);
        avformat_close_input(&mut context);
        stream >= 0
    }
}

#[unsafe(no_mangle)]
extern "system" fn Java_com_moriafly_universeplayer_audio_NativeAudioProbe_hasAudioStream(
    _env: *mut JNIEnv,
    _receiver: jobject,
    fd: jint,
) -> jboolean {
    has_audio_stream(fd)
}
