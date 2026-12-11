use crate::Result;
use std::os::fd::RawFd;
use std::sync::Arc;
use usbdac_core::playback::{PlaybackFidelity, PlaybackPolicy, PlaybackStream};
use usbdac_core::{Dac, DacConfig, DacEvent, DeviceInfo, Encoding, StreamRequest, StreamState};

pub(crate) struct UsbOutput {
    stream: PlaybackStream,
    dac: Dac,
}

impl UsbOutput {
    pub(crate) fn open(
        fd: RawFd,
        info: DeviceInfo,
        source_rate: u32,
        channels: u16,
        dop: bool,
        integer_bits: u8,
    ) -> Result<(Self, [i32; 4])> {
        let dac = Dac::open(fd, info, DacConfig::default())?;
        if integer_bits != 0 {
            let source = StreamRequest::pcm(source_rate, channels, integer_bits);
            let decision = dac.resolve_playback(
                &source,
                &PlaybackPolicy {
                    allow_lossless: true,
                    allow_widening: true,
                    allow_lossy: false,
                    allow_native_dsd: false,
                    allow_dop_pcm: false,
                    ..PlaybackPolicy::default()
                },
            )?;
            let format = &decision.format;
            if format.encoding != Encoding::Pcm
                || format.channels != channels
                || format.sample_rate != source_rate
                || format.valid_bits < integer_bits
                || !matches!(
                    decision.fidelity,
                    PlaybackFidelity::Exact | PlaybackFidelity::BitExact
                )
                || decision.source_frame_bytes
                    != usize::from(channels) * usize::from(integer_bits / 8)
            {
                return Err("DAC could not preserve the source PCM format".into());
            }
            let negotiated = [
                source_rate.try_into()?,
                0,
                i32::from(channels),
                i32::from(format.valid_bits),
            ];
            let stream = dac.open_playback(&decision, Arc::new(|_: DacEvent| {}))?;
            return Ok((Self { stream, dac }, negotiated));
        }

        let bit_rate = source_rate;
        let source = StreamRequest::dsd_native(source_rate, channels);
        let policy = PlaybackPolicy {
            allow_lossless: dop,
            allow_widening: false,
            allow_lossy: false,
            allow_native_dsd: !dop,
            dop_confirmed: dop,
            allow_dop_pcm: false,
            ..PlaybackPolicy::default()
        };
        let decision = dac.resolve_playback(&source, &policy)?;
        let format = &decision.format;
        let expected = if dop {
            Encoding::DoP
        } else {
            Encoding::DsdNative { bit_rate }
        };
        if format.encoding != expected
            || format.channels != channels
            || (dop && (bit_rate % 16 != 0 || format.sample_rate != bit_rate / 16))
        {
            return Err("DAC could not negotiate the requested DSD format".into());
        }
        let (carrier_sample_rate_hz, dsd_bit_rate) = match format.encoding {
            Encoding::DoP => (format.sample_rate.try_into()?, 0),
            Encoding::DsdNative { bit_rate } => (0, bit_rate.try_into()?),
            _ => unreachable!("format was checked before opening the USB stream"),
        };
        let negotiated = [
            carrier_sample_rate_hz,
            dsd_bit_rate,
            i32::from(format.channels),
            0,
        ];
        let stream = dac.open_playback(&decision, Arc::new(|_: DacEvent| {}))?;
        Ok((Self { stream, dac }, negotiated))
    }

    pub(crate) fn write(&mut self, data: &[u8]) -> Result<usize> {
        self.check_state()?;
        Ok(self.stream.write(data)?)
    }

    pub(crate) fn set_playing(&mut self, playing: bool) -> Result<()> {
        if playing {
            self.stream.play()?;
        } else {
            self.stream.pause()?;
        }
        Ok(())
    }

    pub(crate) fn drain(&mut self) -> Result<bool> {
        self.check_state()?;
        Ok(self.stream.drain()? && self.stream.is_drained())
    }

    pub(crate) fn pcm_status(&self) -> Result<[i64; 2]> {
        let stats = self.stream.stats();
        Ok([
            self.stream.played_frames().try_into()?,
            i64::from(stats.bit_perfect && stats.stable && stats.payload_verified),
        ])
    }

    fn check_state(&self) -> Result<()> {
        match self.stream.target_stats().state {
            StreamState::Failed | StreamState::Closed => Err("USB audio stream stopped".into()),
            _ => Ok(()),
        }
    }

    pub(crate) fn close(self) -> Result<()> {
        let stream = self.stream.close();
        let dac = self.dac.close();
        stream?;
        dac?;
        Ok(())
    }
}
