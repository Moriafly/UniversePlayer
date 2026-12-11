use crate::Result;
use std::ffi::{CStr, CString, c_char, c_int, c_void};
use std::ptr::{NonNull, null_mut};

#[repr(C)]
#[derive(Default)]
struct Format {
    pcm_sample_rate_hz: c_int,
    dsd_bit_rate: c_int,
    channels: c_int,
    packed_integer_bits: c_int,
    source_integer_bits: c_int,
}

unsafe extern "C" {
    fn up_decoder_open(
        fd: c_int,
        cancel_fd: c_int,
        raw_dsd: c_int,
        try_integer_pcm: c_int,
        start_ms: i64,
        output_rate: c_int,
        output_channels: c_int,
        decoder: *mut *mut c_void,
        format: *mut Format,
        duration_ms: *mut i64,
    ) -> c_int;
    fn up_decoder_read(decoder: *mut c_void, data: *mut u8, capacity: c_int) -> c_int;
    fn up_decoder_close(decoder: *mut c_void);
    fn up_decoder_tag(decoder: *mut c_void, key: *const c_char) -> *const c_char;
    fn up_decoder_replay_gain(decoder: *mut c_void, levels: *mut f64);
    fn up_decoder_channel_position(decoder: *mut c_void, index: u32) -> c_int;
    fn up_decoder_integer_bits(decoder: *mut c_void) -> c_int;
    fn av_strerror(error: c_int, buffer: *mut c_char, size: usize) -> c_int;
}

pub(crate) struct Decoder(NonNull<c_void>);

impl Decoder {
    pub(crate) fn open(
        fd: c_int,
        cancel_fd: c_int,
        raw_dsd: bool,
        try_integer_pcm: bool,
        start_ms: i64,
        output_rate: c_int,
        output_channels: c_int,
    ) -> Result<(Self, [i64; 6])> {
        let mut decoder = null_mut();
        let mut format = Format::default();
        let mut duration_ms = 0;
        check(unsafe {
            up_decoder_open(
                fd,
                cancel_fd,
                raw_dsd.into(),
                try_integer_pcm.into(),
                start_ms,
                output_rate,
                output_channels,
                &mut decoder,
                &mut format,
                &mut duration_ms,
            )
        })?;
        let decoder = Self(NonNull::new(decoder).ok_or("FFmpeg returned no decoder")?);
        Ok((
            decoder,
            [
                format.pcm_sample_rate_hz.into(),
                format.dsd_bit_rate.into(),
                format.channels.into(),
                duration_ms,
                format.packed_integer_bits.into(),
                format.source_integer_bits.into(),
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

    pub(crate) fn tag(&self, name: &str) -> Result<Option<String>> {
        let name = CString::new(name)?;
        let value = unsafe { up_decoder_tag(self.0.as_ptr(), name.as_ptr()) };
        if value.is_null() {
            return Ok(None);
        }
        Ok(Some(
            unsafe { CStr::from_ptr(value) }
                .to_string_lossy()
                .into_owned(),
        ))
    }

    pub(crate) fn replay_gain(&self) -> [f64; 4] {
        let mut levels = [f64::NAN; 4];
        unsafe { up_decoder_replay_gain(self.0.as_ptr(), levels.as_mut_ptr()) };
        levels
    }

    pub(crate) fn channel_position(&self, index: u32) -> c_int {
        unsafe { up_decoder_channel_position(self.0.as_ptr(), index) }
    }

    pub(crate) fn integer_bits(&self) -> c_int {
        unsafe { up_decoder_integer_bits(self.0.as_ptr()) }
    }
}

impl Drop for Decoder {
    fn drop(&mut self) {
        unsafe { up_decoder_close(self.0.as_ptr()) };
    }
}

pub(crate) fn check(status: c_int) -> Result<c_int> {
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
