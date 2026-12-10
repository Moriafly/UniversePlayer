use crate::Result;
use std::ffi::{CStr, c_char, c_int, c_void};
use std::ptr::{NonNull, null_mut};

#[repr(C)]
#[derive(Default)]
struct Format {
    pcm_sample_rate_hz: c_int,
    dsd_bit_rate: c_int,
    channels: c_int,
}

unsafe extern "C" {
    fn up_decoder_open(
        fd: c_int,
        cancel_fd: c_int,
        raw_dsd: c_int,
        decoder: *mut *mut c_void,
        format: *mut Format,
    ) -> c_int;
    fn up_decoder_read(decoder: *mut c_void, data: *mut u8, capacity: c_int) -> c_int;
    fn up_decoder_close(decoder: *mut c_void);
    fn av_strerror(error: c_int, buffer: *mut c_char, size: usize) -> c_int;
}

pub(crate) struct Decoder(NonNull<c_void>);

impl Decoder {
    pub(crate) fn open(fd: c_int, cancel_fd: c_int, raw_dsd: bool) -> Result<(Self, [c_int; 3])> {
        let mut decoder = null_mut();
        let mut format = Format::default();
        check(unsafe {
            up_decoder_open(fd, cancel_fd, raw_dsd.into(), &mut decoder, &mut format)
        })?;
        let decoder = Self(NonNull::new(decoder).ok_or("FFmpeg returned no decoder")?);
        Ok((
            decoder,
            [
                format.pcm_sample_rate_hz,
                format.dsd_bit_rate,
                format.channels,
            ],
        ))
    }

    pub(crate) fn read(&mut self, output: &mut [u8]) -> Result<c_int> {
        check(unsafe {
            up_decoder_read(
                self.0.as_ptr(),
                output.as_mut_ptr(),
                output.len().try_into()?,
            )
        })
    }
}

impl Drop for Decoder {
    fn drop(&mut self) {
        unsafe { up_decoder_close(self.0.as_ptr()) };
    }
}

fn check(status: c_int) -> Result<c_int> {
    if status >= 0 {
        return Ok(status);
    }
    let mut buffer = [0; 128];
    unsafe {
        av_strerror(status, buffer.as_mut_ptr(), buffer.len());
        let message = CStr::from_ptr(buffer.as_ptr()).to_string_lossy();
        Err(format!("FFmpeg: {message} ({status})").into())
    }
}
