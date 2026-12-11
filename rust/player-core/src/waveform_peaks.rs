const PEAK_BINS: usize = 192;

pub struct WaveformPeaks {
    peaks: Vec<f32>,
    frames_per_bin: u64,
}

impl WaveformPeaks {
    pub fn new(expected_frames: u64) -> Self {
        Self {
            peaks: Vec::with_capacity(PEAK_BINS),
            frames_per_bin: expected_frames.div_ceil(PEAK_BINS as u64).max(1),
        }
    }

    pub fn add(&mut self, frame: u64, peak: f32) {
        if frame / self.frames_per_bin >= PEAK_BINS as u64 {
            for bin in 0..PEAK_BINS / 2 {
                self.peaks[bin] = self.peaks[bin * 2].max(self.peaks[bin * 2 + 1]);
            }
            self.peaks.truncate(PEAK_BINS / 2);
            self.frames_per_bin *= 2;
        }
        let index = (frame / self.frames_per_bin) as usize;
        if index == self.peaks.len() {
            self.peaks.push(0.0);
        }
        self.peaks[index] = self.peaks[index].max(peak.min(1.0));
    }

    pub fn peaks(&self) -> &[f32] {
        &self.peaks
    }
}
