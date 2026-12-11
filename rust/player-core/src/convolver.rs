use realfft::{ComplexToReal, RealFftPlanner, RealToComplex, num_complex::Complex32};
use std::sync::Arc;

const HEAD: usize = 64;
const BLOCK_SIZES: [usize; 4] = [HEAD, 256, 1024, 4096];

pub struct Convolver {
    channels: Vec<Channel>,
    mix: f32,
    mix_step: f32,
}

impl Convolver {
    pub fn new(
        impulse: &[f32],
        impulse_channels: usize,
        output_channels: usize,
        sample_rate: usize,
        gain: f32,
    ) -> Result<Self, &'static str> {
        if !(1..=2).contains(&impulse_channels)
            || !(1..=2).contains(&output_channels)
            || !(1_000..=192_000).contains(&sample_rate)
            || impulse.is_empty()
            || impulse.len() % impulse_channels != 0
            || impulse.len() / impulse_channels > sample_rate * 6
            || !gain.is_finite()
            || gain <= 0.0
        {
            return Err("Invalid convolution format");
        }

        let mut planner = RealFftPlanner::new();
        let channels = (0..output_channels)
            .map(|channel| {
                let coefficients: Vec<_> = impulse
                    .chunks_exact(impulse_channels)
                    .map(|frame| {
                        let level = if impulse_channels == 2 && output_channels == 1 {
                            (frame[0] + frame[1]) * 0.5
                        } else {
                            frame[channel % impulse_channels]
                        };
                        level * gain
                    })
                    .collect();
                Channel::new(&coefficients, &mut planner)
            })
            .collect();
        Ok(Self {
            channels,
            mix: 0.0,
            mix_step: 100.0 / sample_rate as f32,
        })
    }

    pub fn channels(&self) -> usize {
        self.channels.len()
    }

    pub fn process(&mut self, samples: &mut [f32], target_mix: f32) -> bool {
        let target_mix = target_mix.clamp(0.0, 1.0);
        for frame in samples.chunks_exact_mut(self.channels.len()) {
            let difference = target_mix - self.mix;
            if difference.abs() <= self.mix_step {
                self.mix = target_mix;
            } else {
                self.mix += difference.signum() * self.mix_step;
            }
            if self.mix == 0.0 {
                break;
            }
            for (sample, channel) in frame.iter_mut().zip(&mut self.channels) {
                let dry = if sample.is_finite() {
                    sample.clamp(-16.0, 16.0)
                } else {
                    0.0
                };
                let wet = channel.process(dry);
                *sample = dry + (wet - dry) * self.mix;
            }
        }
        self.mix > 0.0
    }
}

struct Channel {
    coefficients: Vec<f32>,
    history: [f32; 2 * HEAD],
    head: usize,
    tails: Vec<PartitionedTail>,
}

impl Channel {
    fn new(impulse: &[f32], planner: &mut RealFftPlanner<f32>) -> Self {
        let coefficients = impulse[..HEAD.min(impulse.len())].to_vec();
        let tails = BLOCK_SIZES
            .iter()
            .enumerate()
            .take_while(|&(_, &block_size)| block_size < impulse.len())
            .map(|(level, &block_size)| {
                let end = BLOCK_SIZES.get(level + 1).copied().unwrap_or(impulse.len());
                PartitionedTail::new(
                    block_size,
                    &impulse[block_size..end.min(impulse.len())],
                    planner,
                )
            })
            .collect();
        Self {
            coefficients,
            history: [0.0; 2 * HEAD],
            head: 0,
            tails,
        }
    }

    #[inline]
    fn process(&mut self, input: f32) -> f32 {
        self.head = (self.head + HEAD - 1) % HEAD;
        self.history[self.head] = input;
        self.history[self.head + HEAD] = input;
        let mut output = self
            .coefficients
            .iter()
            .zip(&self.history[self.head..])
            .map(|(coefficient, sample)| coefficient * sample)
            .sum::<f32>();
        for tail in &mut self.tails {
            output += tail.process(input);
        }
        output
    }
}

// 每组的脉冲响应起点等于块大小，因此第一块可以在其输出开始前算完
struct PartitionedTail {
    block_size: usize,
    forward: Arc<dyn RealToComplex<f32>>,
    inverse: Arc<dyn ComplexToReal<f32>>,
    kernels: Vec<Vec<Complex32>>,
    history: Vec<Vec<Complex32>>,
    forward_scratch: Vec<Complex32>,
    inverse_scratch: Vec<Complex32>,
    input: Vec<f32>,
    mixed: Vec<Complex32>,
    result: Vec<f32>,
    ready: Vec<f32>,
    overlap: Vec<f32>,
    fill: usize,
    history_slot: usize,
}

impl PartitionedTail {
    fn new(block_size: usize, impulse: &[f32], planner: &mut RealFftPlanner<f32>) -> Self {
        let fft_size = 2 * block_size;
        let forward = planner.plan_fft_forward(fft_size);
        let inverse = planner.plan_fft_inverse(fft_size);
        let mut input = forward.make_input_vec();
        let mut forward_scratch = forward.make_scratch_vec();
        let kernels: Vec<_> = impulse
            .chunks(block_size)
            .map(|partition| {
                input.fill(0.0);
                input[..partition.len()].copy_from_slice(partition);
                let mut spectrum = forward.make_output_vec();
                forward
                    .process_with_scratch(&mut input, &mut spectrum, &mut forward_scratch)
                    .unwrap();
                for value in &mut spectrum {
                    *value /= fft_size as f32;
                }
                spectrum
            })
            .collect();
        Self {
            block_size,
            history: vec![forward.make_output_vec(); kernels.len()],
            inverse_scratch: inverse.make_scratch_vec(),
            mixed: inverse.make_input_vec(),
            result: inverse.make_output_vec(),
            input: forward.make_input_vec(),
            ready: vec![0.0; block_size],
            overlap: vec![0.0; block_size],
            forward_scratch,
            forward,
            inverse,
            kernels,
            fill: 0,
            history_slot: 0,
        }
    }

    #[inline]
    fn process(&mut self, input: f32) -> f32 {
        let output = self.ready[self.fill];
        self.input[self.fill] = input;
        self.fill += 1;
        if self.fill == self.block_size {
            self.fill = 0;
            self.next_block();
        }
        output
    }

    fn next_block(&mut self) {
        self.input[self.block_size..].fill(0.0);
        self.forward
            .process_with_scratch(
                &mut self.input,
                &mut self.history[self.history_slot],
                &mut self.forward_scratch,
            )
            .unwrap();
        self.mixed.fill(Complex32::default());
        for (offset, kernel) in self.kernels.iter().enumerate() {
            let index = (self.history_slot + self.history.len() - offset) % self.history.len();
            for ((output, coefficient), sample) in
                self.mixed.iter_mut().zip(kernel).zip(&self.history[index])
            {
                *output += coefficient * sample;
            }
        }
        self.inverse
            .process_with_scratch(&mut self.mixed, &mut self.result, &mut self.inverse_scratch)
            .unwrap();
        for i in 0..self.block_size {
            self.ready[i] = self.result[i] + self.overlap[i];
        }
        self.overlap
            .copy_from_slice(&self.result[self.block_size..]);
        self.history_slot = (self.history_slot + 1) % self.history.len();
    }
}
