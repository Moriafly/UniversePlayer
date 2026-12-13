#![cfg(target_os = "android")]

mod audio_analysis;
mod convolver;
mod decoder;
mod source_spectrogram;
mod usb;
mod video_lyrics;
mod waveform_peaks;
mod wim_lyrics;

use decoder::Decoder;
use jni::JNIEnv;
use jni::objects::{
    JByteBuffer, JDoubleArray, JFloatArray, JIntArray, JLongArray, JObject, JString,
};
use jni::sys::{jboolean, jbyteArray, jfloat, jfloatArray, jint, jintArray, jlong, jstring};
use std::error::Error;
use std::ffi::{c_double, c_int};
use std::mem::size_of;
use std::slice;
use usb::UsbOutput;
use usbdac_core::{Dac, DeviceInfo};

type Result<T> = std::result::Result<T, Box<dyn Error>>;

unsafe extern "C" {
    fn up_stretch_tempo(
        input: *const f32,
        input_frames: c_int,
        output: *mut f32,
        output_frames: c_int,
        rate: c_int,
        channels: c_int,
        initial_speed: c_double,
        steady_frames: c_int,
        ramp_frames: c_int,
    ) -> c_int;
}

fn call<T: Default>(mut env: JNIEnv, run: impl FnOnce(&mut JNIEnv) -> Result<T>) -> T {
    match run(&mut env) {
        Ok(value) => value,
        Err(error) => {
            if !env.exception_check().unwrap_or(true) {
                let _ = env.throw_new("java/io/IOException", error.to_string());
            }
            T::default()
        }
    }
}

fn integers(env: &mut JNIEnv, array: &JIntArray) -> Result<Vec<jint>> {
    let mut values = vec![0; env.get_array_length(array)? as usize];
    env.get_int_array_region(array, 0, &mut values)?;
    Ok(values)
}

#[unsafe(no_mangle)]
extern "system" fn Java_com_moriafly_universeplayer_playback_NativePlayer_openAudioAnalyzer(
    env: JNIEnv,
    _receiver: JObject,
    decoder: jlong,
    rate: jint,
    channels: jint,
    from_dsd: jboolean,
    expected_frames: jlong,
    include_spectrogram: jboolean,
) -> jlong {
    call(env, |_| {
        if !(1..=64).contains(&channels) {
            return Err("The analysis requires a known number of channels".into());
        }
        if i64::from(rate) * i64::from(channels) > 3_072_000 {
            return Err("The decoded format exceeds the loudness analysis memory limit".into());
        }
        let decoder = unsafe { &*(decoder as *const Decoder) };
        let positions: Vec<_> = if from_dsd != 0 && channels == 2 {
            vec![0, 1]
        } else {
            (0..channels as u32)
                .map(|position| decoder.channel_position(position))
                .collect()
        };
        let bits = if from_dsd == 0 {
            decoder.integer_bits()
        } else {
            0
        };
        let analyzer = audio_analysis::AudioAnalyzer::new(
            rate.try_into()?,
            &positions,
            bits,
            expected_frames.try_into()?,
            include_spectrogram != 0,
        )?;
        Ok(Box::into_raw(Box::new(analyzer)) as jlong)
    })
}

#[unsafe(no_mangle)]
extern "system" fn Java_com_moriafly_universeplayer_playback_NativePlayer_measureAudioBlock(
    env: JNIEnv,
    _receiver: JObject,
    handle: jlong,
    buffer: JByteBuffer,
    bytes: jint,
) {
    call(env, |env| {
        let analyzer = unsafe { &mut *(handle as *mut audio_analysis::AudioAnalyzer) };
        let bytes = usize::try_from(bytes)?;
        let address = env.get_direct_buffer_address(&buffer)?.cast::<f32>();
        if bytes > env.get_direct_buffer_capacity(&buffer)?
            || bytes % (analyzer.channels() * size_of::<f32>()) != 0
            || !address.is_aligned()
        {
            return Err("The analysis needs aligned, complete PCM frames".into());
        }
        let samples = unsafe { slice::from_raw_parts_mut(address, bytes / size_of::<f32>()) };
        analyzer.add(samples)?;
        Ok(())
    })
}

#[unsafe(no_mangle)]
extern "system" fn Java_com_moriafly_universeplayer_playback_NativePlayer_finishAudioAnalysis(
    env: JNIEnv,
    _receiver: JObject,
    handle: jlong,
    levels: JDoubleArray,
) -> jlong {
    call(env, |env| {
        let analyzer = unsafe { &mut *(handle as *mut audio_analysis::AudioAnalyzer) };
        let count = audio_analysis::SUMMARY_VALUES + analyzer.channels() * 3;
        if env.get_array_length(&levels)? as usize != count {
            return Err("Unexpected audio analysis result size".into());
        }
        let mut result = vec![f64::NAN; count];
        let clipped = analyzer.finish(&mut result)?;
        env.set_double_array_region(&levels, 0, &result)?;
        Ok(clipped.try_into()?)
    })
}

#[unsafe(no_mangle)]
extern "system" fn Java_com_moriafly_universeplayer_playback_NativePlayer_finishAudioSpectrogram(
    env: JNIEnv,
    _receiver: JObject,
    handle: jlong,
    geometry: JDoubleArray,
) -> jbyteArray {
    call(env, |env| {
        let analyzer = unsafe { &mut *(handle as *mut audio_analysis::AudioAnalyzer) };
        let (pixels, metadata) = analyzer
            .spectrogram
            .as_mut()
            .ok_or("Spectrogram was not requested")?
            .finish();
        env.set_double_array_region(&geometry, 0, &metadata)?;
        Ok(env.byte_array_from_slice(&pixels)?.into_raw())
    })
}

#[unsafe(no_mangle)]
extern "system" fn Java_com_moriafly_universeplayer_playback_NativePlayer_audioWaveformPeaks(
    env: JNIEnv,
    _receiver: JObject,
    handle: jlong,
) -> jfloatArray {
    call(env, |env| {
        let analyzer = unsafe { &*(handle as *const audio_analysis::AudioAnalyzer) };
        let peaks = analyzer.waveform.peaks();
        let result = env.new_float_array(peaks.len().try_into()?)?;
        env.set_float_array_region(&result, 0, peaks)?;
        Ok(result.into_raw())
    })
}

#[unsafe(no_mangle)]
extern "system" fn Java_com_moriafly_universeplayer_playback_NativePlayer_audioLoudnessBlocks(
    env: JNIEnv,
    _receiver: JObject,
    handle: jlong,
) -> jintArray {
    call(env, |env| {
        let analyzer = unsafe { &*(handle as *const audio_analysis::AudioAnalyzer) };
        let Some(bins) = analyzer.loudness_blocks() else {
            return Ok(std::ptr::null_mut());
        };
        let result = env.new_int_array(bins.len().try_into()?)?;
        env.set_int_array_region(&result, 0, &bins)?;
        Ok(result.into_raw())
    })
}

#[unsafe(no_mangle)]
extern "system" fn Java_com_moriafly_universeplayer_playback_NativePlayer_closeAudioAnalyzer(
    _env: JNIEnv,
    _receiver: JObject,
    handle: jlong,
) {
    drop(unsafe { Box::from_raw(handle as *mut audio_analysis::AudioAnalyzer) });
}

#[unsafe(no_mangle)]
extern "system" fn Java_com_moriafly_universeplayer_playback_NativePlayer_openConvolver(
    env: JNIEnv,
    _receiver: JObject,
    impulse: JFloatArray,
    impulse_channels: jint,
    channels: jint,
    sample_rate: jint,
    gain: jfloat,
) -> jlong {
    call(env, |env| {
        let mut samples = vec![0.0; env.get_array_length(&impulse)? as usize];
        env.get_float_array_region(&impulse, 0, &mut samples)?;
        let convolver = convolver::Convolver::new(
            &samples,
            impulse_channels.try_into()?,
            channels.try_into()?,
            sample_rate.try_into()?,
            gain,
        )?;
        Ok(Box::into_raw(Box::new(convolver)) as jlong)
    })
}

#[unsafe(no_mangle)]
extern "system" fn Java_com_moriafly_universeplayer_playback_NativePlayer_processConvolver(
    env: JNIEnv,
    _receiver: JObject,
    handle: jlong,
    buffer: JByteBuffer,
    offset: jint,
    size: jint,
    mix: jfloat,
) -> jboolean {
    call(env, |env| {
        let convolver = unsafe { &mut *(handle as *mut convolver::Convolver) };
        let offset = usize::try_from(offset)?;
        let size = usize::try_from(size)?;
        let frame_bytes = convolver.channels() * size_of::<f32>();
        if offset.checked_add(size).ok_or("Invalid PCM range")?
            > env.get_direct_buffer_capacity(&buffer)?
            || size % frame_bytes != 0
        {
            return Err("Convolution requires a complete PCM frame range".into());
        }
        let data = unsafe { env.get_direct_buffer_address(&buffer)?.add(offset) }.cast::<f32>();
        if !data.is_aligned() {
            return Err("Convolution requires aligned 32-bit PCM".into());
        }
        let samples = unsafe { slice::from_raw_parts_mut(data, size / size_of::<f32>()) };
        Ok(convolver.process(samples, mix) as jboolean)
    })
}

#[unsafe(no_mangle)]
extern "system" fn Java_com_moriafly_universeplayer_playback_NativePlayer_closeConvolver(
    _env: JNIEnv,
    _receiver: JObject,
    handle: jlong,
) {
    drop(unsafe { Box::from_raw(handle as *mut convolver::Convolver) });
}

#[unsafe(no_mangle)]
extern "system" fn Java_com_moriafly_universeplayer_playback_NativePlayer_stretchTempo(
    env: JNIEnv,
    _receiver: JObject,
    input: JByteBuffer,
    output: JByteBuffer,
    sample_rate: jint,
    channels: jint,
    initial_speed: c_double,
    steady_frames: jint,
    ramp_frames: jint,
) -> jint {
    call(env, |env| {
        if !(1..=2).contains(&channels) {
            return Err("Tempo processing expects mono or stereo samples".into());
        }
        let stride = channels as usize * size_of::<f32>();
        let input_bytes = env.get_direct_buffer_capacity(&input)?;
        let output_bytes = env.get_direct_buffer_capacity(&output)?;
        if input_bytes % stride != 0 || output_bytes % stride != 0 {
            return Err("Tempo buffers must contain whole PCM frames".into());
        }
        let input_data = env.get_direct_buffer_address(&input)?.cast::<f32>();
        let output_data = env.get_direct_buffer_address(&output)?.cast::<f32>();
        if !input_data.is_aligned() || !output_data.is_aligned() {
            return Err("Tempo buffers must be aligned for 32-bit PCM".into());
        }
        decoder::check(unsafe {
            up_stretch_tempo(
                input_data,
                (input_bytes / stride).try_into()?,
                output_data,
                (output_bytes / stride).try_into()?,
                sample_rate,
                channels,
                initial_speed,
                steady_frames,
                ramp_frames,
            )
        })
    })
}

fn usb_info(
    env: &mut JNIEnv,
    identity: &JIntArray,
    product: &JString,
    manufacturer: &JString,
    device: &JString,
) -> Result<DeviceInfo> {
    let ids = integers(env, identity)?;
    let &[vendor_id, product_id] = ids.as_slice() else {
        return Err("USB identity requires a vendor ID and a product ID".into());
    };
    let product: String = env.get_string(product)?.into();
    let manufacturer: String = env.get_string(manufacturer)?.into();
    let device: String = env.get_string(device)?.into();
    Ok(DeviceInfo::new(
        u16::try_from(vendor_id)?,
        u16::try_from(product_id)?,
        product,
    )
    .with_manufacturer_name(manufacturer)
    .with_device_name(device))
}

#[unsafe(no_mangle)]
extern "system" fn Java_com_moriafly_universeplayer_playback_NativePlayer_openDecoder(
    env: JNIEnv,
    _receiver: JObject,
    fd: jint,
    cancel_fd: jint,
    raw_dsd: jboolean,
    start_ms: jlong,
    info: JLongArray,
    output_rate: jint,
    output_channels: jint,
    try_integer_pcm: jboolean,
) -> jlong {
    call(env, |env| {
        let (decoder, format) = Decoder::open(
            fd,
            cancel_fd,
            raw_dsd != 0,
            try_integer_pcm != 0,
            start_ms,
            output_rate,
            output_channels,
        )?;
        env.set_long_array_region(&info, 0, &format)?;
        Ok(Box::into_raw(Box::new(decoder)) as jlong)
    })
}

#[unsafe(no_mangle)]
extern "system" fn Java_com_moriafly_universeplayer_playback_NativePlayer_readDecoder(
    env: JNIEnv,
    _receiver: JObject,
    handle: jlong,
    buffer: JByteBuffer,
) -> jint {
    call(env, |env| {
        let capacity = env.get_direct_buffer_capacity(&buffer)?;
        let data = env.get_direct_buffer_address(&buffer)?;
        // The playback worker owns the handle and direct buffer until JNI returns.
        let decoder = unsafe { &mut *(handle as *mut Decoder) };
        decoder.read(unsafe { slice::from_raw_parts_mut(data, capacity) })
    })
}

#[unsafe(no_mangle)]
extern "system" fn Java_com_moriafly_universeplayer_playback_NativePlayer_closeDecoder(
    _env: JNIEnv,
    _receiver: JObject,
    handle: jlong,
) {
    // This is the only consumer of the Box created by openDecoder.
    drop(unsafe { Box::from_raw(handle as *mut Decoder) });
}

#[unsafe(no_mangle)]
extern "system" fn Java_com_moriafly_universeplayer_playback_NativePlayer_getDecoderTag(
    env: JNIEnv,
    _receiver: JObject,
    handle: jlong,
    key: JString,
) -> jstring {
    call(env, |env| {
        let name: String = env.get_string(&key)?.into();
        let decoder = unsafe { &*(handle as *const Decoder) };
        match decoder.tag(&name)? {
            Some(value) => Ok(env.new_string(value)?.into_raw()),
            None => Ok(std::ptr::null_mut()),
        }
    })
}

#[unsafe(no_mangle)]
extern "system" fn Java_com_moriafly_universeplayer_playback_NativePlayer_getDecoderReplayGain(
    env: JNIEnv,
    _receiver: JObject,
    handle: jlong,
    levels: JDoubleArray,
) {
    call(env, |env| {
        let decoder = unsafe { &*(handle as *const Decoder) };
        env.set_double_array_region(&levels, 0, &decoder.replay_gain())?;
        Ok(())
    });
}

#[unsafe(no_mangle)]
extern "system" fn Java_com_moriafly_universeplayer_playback_NativePlayer_usbPreflight(
    env: JNIEnv,
    _receiver: JObject,
    fd: jint,
    identity: JIntArray,
    product: JString,
    manufacturer: JString,
    device: JString,
    claimed: JIntArray,
) -> jintArray {
    call(env, |env| {
        let mut info = usb_info(env, &identity, &product, &manufacturer, &device)?;
        info.claimed_interfaces = integers(env, &claimed)?
            .into_iter()
            .map(u8::try_from)
            .collect::<std::result::Result<_, _>>()?;
        let (configuration, feedback) = Dac::feedback_preflight(fd, &info)?;
        let values: Vec<_> = std::iter::once(configuration)
            .chain(feedback)
            .map(jint::from)
            .collect();
        let result = env.new_int_array(values.len() as i32)?;
        env.set_int_array_region(&result, 0, &values)?;
        Ok(result.into_raw())
    })
}

#[unsafe(no_mangle)]
extern "system" fn Java_com_moriafly_universeplayer_playback_NativePlayer_openUsb(
    env: JNIEnv,
    _receiver: JObject,
    fd: jint,
    identity: JIntArray,
    product: JString,
    manufacturer: JString,
    device: JString,
    configuration: jint,
    claimed: JIntArray,
    unavailable: JIntArray,
    source_rate: jint,
    channels: jint,
    dop: jboolean,
    integer_bits: jint,
    format: JIntArray,
) -> jlong {
    call(env, |env| {
        let mut info = usb_info(env, &identity, &product, &manufacturer, &device)?;
        info.configuration_id = Some(configuration.try_into()?);
        info.claimed_interfaces = integers(env, &claimed)?
            .into_iter()
            .map(u8::try_from)
            .collect::<std::result::Result<_, _>>()?;
        info.unavailable_feedback_interfaces = integers(env, &unavailable)?
            .into_iter()
            .map(u8::try_from)
            .collect::<std::result::Result<_, _>>()?;
        let (output, negotiated) = UsbOutput::open(
            fd,
            info,
            source_rate.try_into()?,
            channels.try_into()?,
            dop != 0,
            integer_bits.try_into()?,
        )?;
        env.set_int_array_region(&format, 0, &negotiated)?;
        Ok(Box::into_raw(Box::new(output)) as jlong)
    })
}

#[unsafe(no_mangle)]
extern "system" fn Java_com_moriafly_universeplayer_playback_NativePlayer_usbPcmStatus(
    env: JNIEnv,
    _receiver: JObject,
    handle: jlong,
    reading: JLongArray,
) {
    call(env, |env| {
        let output = unsafe { &*(handle as *const UsbOutput) };
        env.set_long_array_region(&reading, 0, &output.pcm_status()?)?;
        Ok(())
    })
}

#[unsafe(no_mangle)]
extern "system" fn Java_com_moriafly_universeplayer_playback_NativePlayer_writeUsb(
    env: JNIEnv,
    _receiver: JObject,
    handle: jlong,
    buffer: JByteBuffer,
    offset: jint,
    size: jint,
) -> jint {
    call(env, |env| {
        let end = offset
            .checked_add(size)
            .ok_or("Invalid USB buffer extent")?;
        let capacity = env.get_direct_buffer_capacity(&buffer)?;
        if offset < 0 || size < 0 || end as usize > capacity {
            return Err("USB write exceeds direct buffer".into());
        }
        let data = env.get_direct_buffer_address(&buffer)?;
        let bytes = unsafe { slice::from_raw_parts(data.add(offset as usize), size as usize) };
        let output = unsafe { &mut *(handle as *mut UsbOutput) };
        output.write(bytes).and_then(|size| Ok(size.try_into()?))
    })
}

#[unsafe(no_mangle)]
extern "system" fn Java_com_moriafly_universeplayer_playback_NativePlayer_setUsbPlaying(
    env: JNIEnv,
    _receiver: JObject,
    handle: jlong,
    playing: jboolean,
) {
    call(env, |_| {
        let output = unsafe { &mut *(handle as *mut UsbOutput) };
        output.set_playing(playing != 0)
    });
}

#[unsafe(no_mangle)]
extern "system" fn Java_com_moriafly_universeplayer_playback_NativePlayer_drainUsb(
    env: JNIEnv,
    _receiver: JObject,
    handle: jlong,
) -> jboolean {
    call(env, |_| {
        let output = unsafe { &mut *(handle as *mut UsbOutput) };
        Ok(output.drain()?.into())
    })
}

#[unsafe(no_mangle)]
extern "system" fn Java_com_moriafly_universeplayer_playback_NativePlayer_closeUsb(
    env: JNIEnv,
    _receiver: JObject,
    handle: jlong,
) {
    call(env, |_| {
        unsafe { Box::from_raw(handle as *mut UsbOutput) }.close()
    });
}

#[unsafe(no_mangle)]
extern "system" fn Java_com_moriafly_universeplayer_playback_NativePlayer_usbRetired(
    env: JNIEnv,
    _receiver: JObject,
    fd: jint,
) -> jboolean {
    call(env, |_| {
        Ok(Dac::await_connection_retirement(fd, std::time::Duration::ZERO)?.into())
    })
}
