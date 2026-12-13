use crate::call;
use jni::JNIEnv;
use jni::objects::{JObject, JString};
use jni::sys::jstring;
use std::ffi::{CStr, CString, c_char, c_int};
use std::ptr;

unsafe extern "C" {
    fn up_extract_wim_lyric(
        file: *const c_char,
        scratch: *const c_char,
        name: *mut c_char,
        capacity: usize,
    ) -> c_int;
}

#[unsafe(no_mangle)]
extern "system" fn Java_com_moriafly_universeplayer_playback_WimLyricNative_extract(
    env: JNIEnv,
    _receiver: JObject,
    image: JString,
    scratch: JString,
) -> jstring {
    call(env, |env| {
        let image: String = env.get_string(&image)?.into();
        let scratch: String = env.get_string(&scratch)?.into();
        let image = CString::new(image)?;
        let scratch = CString::new(scratch)?;
        let mut name = [0 as c_char; 256];
        let found = unsafe {
            up_extract_wim_lyric(image.as_ptr(), scratch.as_ptr(), name.as_mut_ptr(), name.len())
        };
        if found == 0 {
            return Ok(ptr::null_mut());
        }
        let file = unsafe { CStr::from_ptr(name.as_ptr()) }.to_str()?;
        Ok(env.new_string(file)?.into_raw())
    })
}
