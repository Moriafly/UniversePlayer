use crate::source_spectrogram::Spectrogram;
use crate::waveform_peaks::WaveformPeaks;
use ebur128::{Channel, EbuR128, Error, Mode};

pub const SUMMARY_VALUES: usize = 10;
const SILENCE: f32 = 0.001;
const LOUDNESS_BINS: usize = 1_701;

pub struct AudioAnalyzer {
    meter: EbuR128,
    pub spectrogram: Option<Spectrogram>,
    pub waveform: WaveformPeaks,
    measured_layout: bool,
    rate: u32,
    channels: usize,
    integer_bits: i32,
    positive_full_scale: f32,
    frames: u64,
    first_audible_frame: Option<u64>,
    after_last_audible_frame: u64,
    clipped_samples: u64,
    peaks: Vec<f32>,
    squares: Vec<f64>,
    sum_mid: f64,
    sum_side: f64,
    hop: usize,
    until_measurement: usize,
    momentary: f64,
    short_term: f64,
    loudness_blocks: [i32; LOUDNESS_BINS],
    crest_history: CrestHistory,
}

impl AudioAnalyzer {
    pub fn new(
        rate: u32,
        positions: &[i32],
        integer_bits: i32,
        expected_frames: u64,
        include_spectrogram: bool,
    ) -> Result<Self, Error> {
        let layout = positions
            .iter()
            .copied()
            .map(channel_position)
            .collect::<Option<Vec<_>>>();
        let mode = if layout.is_some() {
            Mode::I | Mode::LRA | Mode::TRUE_PEAK | Mode::HISTOGRAM
        } else {
            Mode::TRUE_PEAK
        };
        let channels = positions.len();
        let mut meter = EbuR128::new(channels as u32, rate, mode)?;
        let measured_layout = layout.is_some();
        if let Some(layout) = layout {
            meter.set_channel_map(&layout)?;
        }
        let hop = ((rate as usize + 5) / 10).max(1);
        let positive_full_scale = if (2..=24).contains(&integer_bits) {
            1.0 - 2.0f32.powi(1 - integer_bits)
        } else {
            1.0
        };
        Ok(Self {
            meter,
            spectrogram: include_spectrogram.then(|| Spectrogram::new(rate, channels)),
            waveform: WaveformPeaks::new(expected_frames),
            measured_layout,
            rate,
            channels,
            integer_bits,
            positive_full_scale,
            frames: 0,
            first_audible_frame: None,
            after_last_audible_frame: 0,
            clipped_samples: 0,
            peaks: vec![0.0; channels],
            squares: vec![0.0; channels],
            sum_mid: 0.0,
            sum_side: 0.0,
            hop,
            until_measurement: hop,
            momentary: f64::NEG_INFINITY,
            short_term: f64::NEG_INFINITY,
            loudness_blocks: [0; LOUDNESS_BINS],
            crest_history: CrestHistory::new(rate),
        })
    }

    pub fn channels(&self) -> usize {
        self.channels
    }

    pub fn add(&mut self, mut samples: &mut [f32]) -> Result<(), Error> {
        if samples.len() % self.channels != 0 {
            return Err(Error::InvalidChannelIndex);
        }
        while !samples.is_empty() {
            let frames = (samples.len() / self.channels).min(self.until_measurement);
            let (block, next) = samples.split_at_mut(frames * self.channels);
            for frame in block.chunks_exact_mut(self.channels) {
                let mut frame_peak = 0.0f32;
                let mut frame_energy = 0.0;
                for (i, value) in frame.iter_mut().enumerate() {
                    if !value.is_finite() {
                        *value = 0.0;
                    }
                    let absolute = value.abs();
                    let energy = f64::from(*value).powi(2);
                    frame_peak = frame_peak.max(absolute);
                    frame_energy += energy;
                    self.clipped_samples +=
                        u64::from(*value <= -1.0 || *value >= self.positive_full_scale);
                    self.peaks[i] = self.peaks[i].max(absolute);
                    self.squares[i] += energy;
                }
                self.crest_history
                    .add(frame_peak, frame_energy / self.channels as f64);
                self.waveform.add(self.frames, frame_peak);
                if self.channels == 2 {
                    let left = f64::from(frame[0]);
                    let right = f64::from(frame[1]);
                    self.sum_mid += (left + right).powi(2);
                    self.sum_side += (left - right).powi(2);
                }
                if frame_peak >= SILENCE {
                    self.first_audible_frame.get_or_insert(self.frames);
                    self.after_last_audible_frame = self.frames + 1;
                }
                self.frames += 1;
            }
            self.meter.add_frames_f32(block)?;
            if let Some(spectrogram) = &mut self.spectrogram {
                spectrogram.add(block);
            }
            self.until_measurement -= frames;
            if self.until_measurement == 0 {
                self.measure_windows(true)?;
                self.until_measurement = self.hop;
            }
            samples = next;
        }
        Ok(())
    }

    pub fn finish(&mut self, levels: &mut [f64]) -> Result<u64, Error> {
        self.measure_windows(false)?;
        let integrated = if self.measured_layout {
            self.meter.loudness_global()?
        } else {
            f64::NAN
        };
        let loudness_range = if self.frames >= self.hop as u64 * 30 && integrated.is_finite() {
            self.meter.loudness_range()?
        } else {
            f64::NAN
        };
        let rate = f64::from(self.rate);
        levels[..SUMMARY_VALUES].copy_from_slice(&[
            integrated,
            self.momentary,
            self.short_term,
            loudness_range,
            self.first_audible_frame.map_or(self.frames, |frame| frame) as f64 / rate,
            (self.frames - self.after_last_audible_frame) as f64 / rate,
            if self.channels == 2 {
                10.0 * (self.squares[0] / self.squares[1]).log10()
            } else {
                f64::NAN
            },
            10.0 * (self.sum_side / self.sum_mid).log10(),
            f64::from(self.integer_bits),
            self.crest_history.finish(),
        ]);

        // 先保存响度，再补零排空真峰值插值器，避免把补零计入节目内容
        self.meter.add_frames_f32(&vec![0.0; self.channels * 64])?;
        for (index, output) in levels[SUMMARY_VALUES..].chunks_exact_mut(3).enumerate() {
            output[0] = amplitude_db(f64::from(self.peaks[index]));
            output[1] = 10.0 * (self.squares[index] / self.frames as f64).log10();
            output[2] = amplitude_db(
                self.meter
                    .true_peak(index as u32)?
                    .max(f64::from(self.peaks[index])),
            );
        }
        Ok(self.clipped_samples)
    }

    pub fn loudness_blocks(&self) -> Option<Vec<i32>> {
        self.measured_layout.then(|| {
            self.loudness_blocks
                .iter()
                .enumerate()
                .filter(|&(_, &count)| count != 0)
                .flat_map(|(bin, &count)| [bin as i32, count])
                .collect()
        })
    }

    fn measure_windows(&mut self, full_hop: bool) -> Result<(), Error> {
        if self.measured_layout && self.frames >= self.hop as u64 * 4 {
            let loudness = self.meter.loudness_momentary()?;
            self.momentary = self.momentary.max(loudness);
            if full_hop && loudness >= -70.0 {
                let bin = (((loudness + 70.0) * 10.0) as usize).min(LOUDNESS_BINS - 1);
                self.loudness_blocks[bin] = self.loudness_blocks[bin].saturating_add(1);
            }
            if self.frames >= self.hop as u64 * 30 {
                self.short_term = self.short_term.max(self.meter.loudness_shortterm()?);
            }
        }
        Ok(())
    }
}

struct CrestHistory {
    window_frames: u32,
    frames: u32,
    peak: f32,
    energy: f64,
    crests: Vec<f64>,
}

impl CrestHistory {
    fn new(rate: u32) -> Self {
        Self {
            window_frames: rate * 3,
            frames: 0,
            peak: 0.0,
            energy: 0.0,
            crests: Vec::new(),
        }
    }

    fn add(&mut self, peak: f32, energy: f64) {
        self.frames += 1;
        self.peak = self.peak.max(peak);
        self.energy += energy;
        if self.frames == self.window_frames {
            self.save_window();
        }
    }

    fn save_window(&mut self) {
        if self.energy > 0.0 {
            let ratio = f64::from(self.peak).powi(2) * f64::from(self.frames) / self.energy;
            self.crests.push(10.0 * ratio.log10());
        }
        self.peak = 0.0;
        self.energy = 0.0;
        self.frames = 0;
    }

    fn finish(&mut self) -> f64 {
        self.save_window();
        if self.crests.is_empty() {
            return f64::NAN;
        }
        self.crests
            .sort_unstable_by(|left, right| right.total_cmp(left));
        let count = (self.crests.len() / 5).max(1);
        self.crests[..count].iter().sum::<f64>() / count as f64
    }
}

fn amplitude_db(value: f64) -> f64 {
    20.0 * value.log10()
}

fn channel_position(position: i32) -> Option<Channel> {
    Some(match position {
        0 | 29 => Channel::Left,
        1 | 30 => Channel::Right,
        2 => Channel::Center,
        3 | 35 => Channel::Unused,
        4 => Channel::Mp135,
        5 => Channel::Mm135,
        6 => Channel::MpSC,
        7 => Channel::MmSC,
        8 => Channel::Mp180,
        9 => Channel::LeftSurround,
        10 => Channel::RightSurround,
        11 => Channel::Tp000,
        12 => Channel::Up030,
        13 => Channel::Up000,
        14 => Channel::Um030,
        15 => Channel::Up135,
        16 => Channel::Up180,
        17 => Channel::Um135,
        31 => Channel::Mp060,
        32 => Channel::Mm060,
        36 => Channel::Up090,
        37 => Channel::Um090,
        38 => Channel::Bp000,
        39 => Channel::Bp045,
        40 => Channel::Bm045,
        41 => Channel::Mp090,
        42 => Channel::Mm090,
        43 => Channel::Up110,
        44 => Channel::Um110,
        _ => return None,
    })
}
