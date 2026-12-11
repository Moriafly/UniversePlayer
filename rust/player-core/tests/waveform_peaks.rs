#[path = "../src/waveform_peaks.rs"]
mod waveform_peaks;

use waveform_peaks::WaveformPeaks;

#[test]
fn groups_known_and_unknown_lengths_without_losing_late_peaks() {
    let mut known = WaveformPeaks::new(1920);
    let mut unknown = WaveformPeaks::new(0);
    for frame in 0..1920 {
        let amplitude = match frame {
            5 => 0.25,
            1800 => 0.75,
            1919 => 2.0,
            _ => 0.0,
        };
        known.add(frame, amplitude);
        unknown.add(frame, amplitude);
    }
    assert_eq!(known.peaks().len(), 192);
    assert_eq!(known.peaks()[180], 0.75);
    assert_eq!(known.peaks()[191], 1.0);
    assert!(unknown.peaks().len() <= 192);
    assert_eq!(unknown.peaks()[0], 0.25);
    assert!(unknown.peaks().contains(&0.75));
    assert_eq!(*unknown.peaks().last().unwrap(), 1.0);
}
