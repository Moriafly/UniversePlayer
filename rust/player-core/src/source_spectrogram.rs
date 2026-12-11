use realfft::{RealFftPlanner, RealToComplex, num_complex::Complex32};
use std::f32::consts::PI;
use std::ops::RangeInclusive;
use std::sync::Arc;

const BANDS: usize = 192;
const MAX_COLUMNS: usize = 1024;
const MAX_CHANNEL_VIEWS: usize = 8;

pub struct Spectrogram {
    fft: Arc<dyn RealToComplex<f32>>,
    ring: Vec<f32>,
    input: Vec<f32>,
    spectrum: Vec<Complex32>,
    scratch: Vec<Complex32>,
    window: Vec<f32>,
    window_gain_db: f32,
    channel_count: usize,
    channel_views: usize,
    ranges: Vec<RangeInclusive<usize>>,
    min_hz: f32,
    max_hz: f32,
    write_frame: usize,
    remaining: usize,
    columns: Vec<u8>,
    merged_windows: u64,
    windows: u64,
}

impl Spectrogram {
    pub fn new(rate: u32, channels: usize) -> Self {
        let size = (rate as usize / 12).next_power_of_two().clamp(256, 32_768);
        let fft = RealFftPlanner::new().plan_fft_forward(size);
        let window: Vec<_> = (0..size)
            .map(|index| 0.5 - 0.5 * (2.0 * PI * index as f32 / size as f32).cos())
            .collect();
        let normalization = 2.0 / window.iter().sum::<f32>();
        let max_hz = rate as f32 / 2.0;
        let min_hz = 20.0f32.min(max_hz / 2.0);
        let hz_per_bin = rate as f32 / size as f32;
        let edge = |index| min_hz * (max_hz / min_hz).powf(index as f32 / BANDS as f32);
        let ranges = (0..BANDS)
            .map(|index| {
                let low = (edge(index) / hz_per_bin).ceil() as usize;
                let high = (edge(index + 1) / hz_per_bin).floor() as usize;
                if low > high {
                    let nearby =
                        ((edge(index) * edge(index + 1)).sqrt() / hz_per_bin).round() as usize;
                    let nearby = nearby.clamp(1, size / 2);
                    nearby..=nearby
                } else {
                    low.max(1)..=high.min(size / 2).max(1)
                }
            })
            .collect();
        Self {
            ring: vec![0.0; size * channels],
            input: fft.make_input_vec(),
            spectrum: fft.make_output_vec(),
            scratch: fft.make_scratch_vec(),
            fft,
            window,
            window_gain_db: 20.0 * normalization.log10(),
            channel_count: channels,
            channel_views: if channels <= MAX_CHANNEL_VIEWS {
                channels
            } else {
                1
            },
            ranges,
            min_hz,
            max_hz,
            write_frame: size / 2,
            remaining: size / 2,
            columns: Vec::new(),
            merged_windows: 1,
            windows: 0,
        }
    }

    pub fn add(&mut self, mut samples: &[f32]) {
        let size = self.input.len();
        while !samples.is_empty() {
            let frames = (samples.len() / self.channel_count)
                .min(self.remaining)
                .min(size - self.write_frame);
            let offset = self.write_frame * self.channel_count;
            let count = frames * self.channel_count;
            self.ring[offset..offset + count].copy_from_slice(&samples[..count]);
            self.write_frame = (self.write_frame + frames) % size;
            self.remaining -= frames;
            if self.remaining == 0 {
                self.store_window();
                self.remaining = size / 2;
            }
            samples = &samples[count..];
        }
    }

    pub fn finish(&mut self) -> (Vec<u8>, [f64; 6]) {
        let hop = self.input.len() / 2;
        if self.remaining != hop {
            self.add(&vec![0.0; self.remaining * self.channel_count]);
        }
        let columns = std::mem::take(&mut self.columns);
        let metadata = [
            (columns.len() / (BANDS * self.channel_views)) as f64,
            BANDS as f64,
            self.channel_views as f64,
            f64::from(self.min_hz),
            f64::from(self.max_hz),
            self.merged_windows as f64 * hop as f64,
        ];
        (columns, metadata)
    }

    fn store_window(&mut self) {
        let stride = BANDS * self.channel_views;
        if self.windows / self.merged_windows == MAX_COLUMNS as u64 {
            // Merge adjacent time cells by maximum level so long files keep their full timeline
            // and transients that fall inside a cell survive downsampling.
            for column in 0..MAX_COLUMNS / 2 {
                for i in 0..stride {
                    self.columns[column * stride + i] = self.columns[column * 2 * stride + i]
                        .max(self.columns[(column * 2 + 1) * stride + i]);
                }
            }
            self.columns.truncate(MAX_COLUMNS / 2 * stride);
            self.merged_windows *= 2;
        }
        let column = (self.windows / self.merged_windows) as usize;
        let start = column * stride;
        if self.columns.len() <= start {
            self.columns.resize(start + stride, 0);
        }
        let size = self.input.len();
        for channel in 0..self.channel_count {
            for (index, sample) in self.input.iter_mut().enumerate() {
                let frame = (self.write_frame + index) % size;
                *sample = self.ring[frame * self.channel_count + channel] * self.window[index];
            }
            self.fft
                .process_with_scratch(&mut self.input, &mut self.spectrum, &mut self.scratch)
                .unwrap();
            // realfft leaves the input scratch available once the transform returns.
            let nyquist = size / 2;
            for (index, (level, coefficient)) in
                self.input.iter_mut().zip(&self.spectrum).enumerate()
            {
                let amplitude = coefficient.norm_sqr();
                *level = if index == nyquist {
                    amplitude * 0.25
                } else {
                    amplitude
                };
            }
            let channel_offset = if self.channel_views == 1 {
                0
            } else {
                channel * BANDS
            };
            for (band, bins) in self.ranges.iter().enumerate() {
                let power = self.input[bins.clone()].iter().copied().fold(0.0, f32::max);
                let db = 10.0 * power.log10() + self.window_gain_db;
                let quantized = ((db + 120.0) * 2.0).round().clamp(0.0, 255.0) as u8;
                let cell = &mut self.columns[start + channel_offset + band];
                *cell = (*cell).max(quantized);
            }
        }
        self.windows += 1;
    }
}
