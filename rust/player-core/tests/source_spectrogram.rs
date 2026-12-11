#[path = "../src/source_spectrogram.rs"]
mod source_spectrogram;

use source_spectrogram::Spectrogram;

#[test]
fn bounds_columns_and_preserves_the_last_frequency_change() {
    let mut graph = Spectrogram::new(1024, 1);
    let mut block = [0.0; 128];
    for index in 0..1040 {
        let frequency = if index < 1034 { 0 } else { 128 };
        for (i, sample) in block.iter_mut().enumerate() {
            *sample = (2.0 * std::f32::consts::PI * i as f32 * frequency as f32 / 1024.0).sin();
        }
        graph.add(&block);
    }
    let (pixels, [columns, bands, channels, min_hz, max_hz, span]) = graph.finish();
    assert_eq!(columns, 520.0);
    assert_eq!(channels, 1.0);
    assert_eq!(span, 256.0);
    assert!(pixels[..bands as usize].iter().all(|&value| value == 0));
    let last = &pixels[pixels.len() - bands as usize..];
    let peak = last
        .iter()
        .enumerate()
        .max_by_key(|(_, level)| *level)
        .unwrap()
        .0;
    let hz = min_hz * (max_hz / min_hz).powf((peak as f64 + 0.5) / bands);
    assert!((hz - 128.0).abs() < 4.0);
    assert!(last[peak] >= 239);
}
