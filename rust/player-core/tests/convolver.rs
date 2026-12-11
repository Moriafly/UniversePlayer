#[path = "../src/convolver.rs"]
mod convolution;

use convolution::Convolver;

#[test]
fn matches_direct_convolution_across_every_fft_partition_and_buffer_boundary() {
    let taps = [
        (0, 0.2),
        (63, -0.2),
        (64, 0.3),
        (255, 0.4),
        (256, -0.1),
        (1024, 0.2),
        (4095, 0.1),
        (4096, -0.1),
        (8193, 0.3),
        (287_999, -0.1),
    ];
    let mut impulse = vec![0.0; taps.last().unwrap().0 + 1];
    for (frame, gain) in taps {
        impulse[frame] = gain;
    }
    let mut convolver = Convolver::new(&impulse, 1, 2, 48_000, 1.0).unwrap();
    assert_eq!(convolver.channels(), 2);
    convolver.process(&mut [0.0; 1_200], 1.0);

    let input: Vec<_> = (0..295_000)
        .map(|index| (index as f32 * 0.013).sin() * 0.3)
        .collect();
    let mut output: Vec<_> = input.iter().flat_map(|value| [*value, -*value]).collect();
    for chunk in output.chunks_mut(318) {
        convolver.process(chunk, 1.0);
    }
    for (frame, samples) in output.chunks_exact(2).enumerate() {
        let expected: f32 = taps
            .iter()
            .filter_map(|&(delay, gain)| {
                frame.checked_sub(delay).map(|source| input[source] * gain)
            })
            .sum();
        assert!(
            (samples[0] - expected).abs() < 0.00005,
            "left sample {frame}"
        );
        assert!(
            (samples[1] + expected).abs() < 0.00005,
            "right sample {frame}"
        );
    }
}

#[test]
fn keeps_stereo_kernels_separate_and_ramps_from_and_to_dry_audio() {
    let mut convolver = Convolver::new(&[0.25, 0.5], 2, 2, 1_000, 1.0).unwrap();
    let mut audio = [1.0; 32];
    assert!(convolver.process(&mut audio, 1.0));
    assert!((audio[0] - 0.925).abs() < 0.000_01);
    assert!((audio[1] - 0.95).abs() < 0.000_01);
    assert_eq!(&audio[30..], &[0.25, 0.5]);
    audio.fill(1.0);
    assert!(!convolver.process(&mut audio, 0.0));
    assert_eq!(&audio[30..], &[1.0, 1.0]);

    let mut mono = Convolver::new(&[0.25, 0.5], 2, 1, 1_000, 1.0).unwrap();
    let mut frames = [1.0; 16];
    mono.process(&mut frames, 1.0);
    assert_eq!(frames[15], 0.375);
}
