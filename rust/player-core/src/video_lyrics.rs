use crate::call;
use jni::JNIEnv;
use jni::objects::{JObject, JString};
use jni::sys::jbyteArray;
use std::ffi::{CString, c_char, c_int};
use std::ptr;

unsafe extern "C" {
    fn up_extract_video_lyrics(path: *const c_char, out: *mut u8, len: usize) -> c_int;
}

#[unsafe(no_mangle)]
extern "system" fn Java_com_moriafly_universeplayer_playback_VideoLyricNative_read(
    env: JNIEnv,
    _receiver: JObject,
    path: JString,
) -> jbyteArray {
    call(env, |env| {
        let path: String = env.get_string(&path)?.into();
        let path = CString::new(path)?;
        let mut out = vec![0; 1024 * 1024];
        let used = unsafe { up_extract_video_lyrics(path.as_ptr(), out.as_mut_ptr(), out.len()) };
        if used <= 0 || used as usize > out.len() {
            return Ok(ptr::null_mut());
        }
        Ok(env.byte_array_from_slice(&out[..used as usize])?.into_raw())
    })
}
