//! Tempo from a spectral-flux onset envelope and its autocorrelation.
//!
//! The envelope runs at ~94 frames/s over its own small FFT, independent of the tune
//! window, so the estimate is not quantised by the detector's 2 s hop. Octave errors
//! (a reel read at 56 or 224) are folded into the plausible range for the tune type.

use rustfft::num_complex::Complex;
use std::collections::VecDeque;

const FRAME: usize = 2048;
const HOP: usize = 512;
const FPS: f32 = crate::SAMPLE_RATE as f32 / HOP as f32;
/// Seconds of envelope autocorrelated. Shorter tracks a change faster; longer is steadier.
const SPAN_S: f32 = 12.0;
const MIN_SPAN_S: f32 = 6.0;
const BPM_LO: f32 = 50.0;
const BPM_HI: f32 = 200.0;
/// Log-normal prior centre for breaking octave ties before the tune-type fold.
const PRIOR_BPM: f32 = 115.0;

pub struct Tempo {
    fft: std::sync::Arc<dyn rustfft::Fft<f32>>,
    window: Vec<f32>,
    pending: Vec<f32>,
    prev_mag: Vec<f32>,
    onsets: VecDeque<f32>,
    last_bpm: Option<f32>,
}

impl Tempo {
    pub fn new() -> Tempo {
        Tempo {
            fft: rustfft::FftPlanner::new().plan_fft_forward(FRAME),
            window: (0..FRAME).map(|i| 0.5 - 0.5 * (2.0 * std::f32::consts::PI * i as f32 / FRAME as f32).cos()).collect(),
            pending: Vec::with_capacity(FRAME),
            prev_mag: vec![0.0; FRAME / 2],
            onsets: VecDeque::new(),
            last_bpm: None,
        }
    }

    /// Consume new audio; keeps the last SPAN_S of onset strength.
    pub fn feed(&mut self, pcm: &[f32]) {
        self.pending.extend_from_slice(pcm);
        let mut buf = vec![Complex::new(0.0f32, 0.0); FRAME];
        let mut start = 0;
        while start + FRAME <= self.pending.len() {
            for (b, (x, w)) in buf.iter_mut().zip(self.pending[start..start + FRAME].iter().zip(&self.window)) {
                *b = Complex::new(x * w, 0.0);
            }
            self.fft.process(&mut buf);
            let mut flux = 0.0;
            for (i, c) in buf[..FRAME / 2].iter().enumerate() {
                let m = (1.0 + c.norm()).ln();
                flux += (m - self.prev_mag[i]).max(0.0);
                self.prev_mag[i] = m;
            }
            self.onsets.push_back(flux);
            start += HOP;
        }
        self.pending.drain(..start);
        let keep = (SPAN_S * FPS) as usize;
        while self.onsets.len() > keep {
            self.onsets.pop_front();
        }
    }

    /// Current tempo in BPM, folded into the range for `dance` when known. None until
    /// enough envelope has accumulated or when there is no periodicity to speak of.
    pub fn estimate(&mut self, dance: Option<&str>) -> Option<f32> {
        let bpm = self.estimate_once(dance);
        self.last_bpm = bpm;
        bpm
    }

    fn estimate_once(&self, dance: Option<&str>) -> Option<f32> {
        if self.onsets.len() < (MIN_SPAN_S * FPS) as usize {
            return None;
        }
        let n = self.onsets.len();
        let mean = self.onsets.iter().sum::<f32>() / n as f32;
        let x: Vec<f32> = self.onsets.iter().map(|v| v - mean).collect();
        let energy: f32 = x.iter().map(|v| v * v).sum();
        if energy <= 0.0 {
            return None;
        }
        let (lag_lo, lag_hi) = ((FPS * 60.0 / BPM_HI) as usize, (FPS * 60.0 / BPM_LO) as usize);
        let ac: Vec<f32> = (0..=lag_hi + 1)
            .map(|lag| if lag < n { x[lag..].iter().zip(&x[..n - lag]).map(|(a, b)| a * b).sum::<f32>() / energy } else { 0.0 })
            .collect();
        let weighted = |lag: usize| {
            let bpm = FPS * 60.0 / lag as f32;
            ac[lag] * (-0.5 * (bpm / PRIOR_BPM).log2().powi(2)).exp()
        };
        let best = (lag_lo..=lag_hi).max_by(|&a, &b| weighted(a).total_cmp(&weighted(b)))?;
        if ac[best] < 0.05 {
            return None;
        }
        // Parabolic interpolation around the peak so the result is not quantised to lag bins.
        let (a, b, c) = (ac[best - 1], ac[best], ac[best + 1]);
        let denom = a - 2.0 * b + c;
        let p = if denom != 0.0 { (0.5 * (a - c) / denom).clamp(-0.5, 0.5) } else { 0.0 };
        let bpm = FPS * 60.0 / (best as f32 + p);
        let (lo, hi) = dance_range(dance);
        let distance = |b: f32| if b < lo { (lo / b).ln() } else if b > hi { (b / hi).ln() } else { 0.0 };
        let ac_at = |b: f32| {
            let i = (FPS * 60.0 / b).round() as usize;
            if i >= 1 && i + 1 < ac.len() { ac[i - 1].max(ac[i]).max(ac[i + 1]) } else { 0.0 }
        };
        // A reel's three-quaver figures put a peak at 4/3 of the pulse and a jig's crotchets at 3/2;
        // those folds need their own peak in the envelope, the octave folds do not (a backbeat has none).
        let supported = |r: f32, b: f32| r == 1.0 || r == 2.0 || r == 0.5 || ac_at(b) >= 0.5 * ac[best];
        // Nearest the range wins; of equal candidates keep the one the last hop reported, then the stronger peak.
        let near_last = |b: f32| self.last_bpm.map_or(false, |l| (b / l).ln().abs() < 0.05);
        [1.0, 2.0, 0.5, 4.0 / 3.0, 0.75, 1.5, 2.0 / 3.0]
            .into_iter()
            .map(|r| (r, bpm * r))
            .filter(|&(r, b)| supported(r, b))
            .map(|(_, b)| b)
            .min_by(|&a, &b| {
                let key = |b: f32| (distance(b), if near_last(b) { 0.0 } else { 1.0 }, -ac_at(b));
                key(a).partial_cmp(&key(b)).unwrap()
            })
    }
}

/// Plausible beats-per-minute for a tune type, as a session player would count it.
fn dance_range(dance: Option<&str>) -> (f32, f32) {
    match dance.unwrap_or("") {
        "reel" => (95.0, 130.0),
        "jig" | "three-two" | "slip jig" => (100.0, 140.0),
        "hornpipe" | "barndance" | "strathspey" => (60.0, 100.0),
        "polka" => (115.0, 155.0),
        "slide" => (125.0, 165.0),
        "waltz" | "mazurka" => (80.0, 160.0),
        _ => (70.0, 160.0),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn clicks(bpm: f32, seconds: f32) -> Vec<f32> {
        let sr = crate::SAMPLE_RATE as f32;
        let period = (sr * 60.0 / bpm) as usize;
        let mut pcm = vec![0.0f32; (sr * seconds) as usize];
        let mut i = 0;
        while i < pcm.len() {
            for k in 0..200.min(pcm.len() - i) {
                pcm[i + k] = (1.0 - k as f32 / 200.0) * (k as f32 * 0.9).sin();
            }
            i += period;
        }
        pcm
    }

    #[test]
    fn finds_click_tempo_and_folds_octave() {
        let mut t = Tempo::new();
        t.feed(&clicks(112.0, 10.0));
        let bpm = t.estimate(Some("reel")).unwrap();
        assert!((bpm - 112.0).abs() < 1.5, "{bpm}");
        // Clicks at 56 read as 112 for a reel (half-time clicks are the backbeat).
        let mut t = Tempo::new();
        t.feed(&clicks(56.0, 12.0));
        let bpm = t.estimate(Some("reel")).unwrap();
        assert!((bpm - 112.0).abs() < 2.0, "{bpm}");
        // ...but a hornpipe at 57 is just a slow hornpipe.
        let bpm = t.estimate(Some("hornpipe")).unwrap();
        assert!((bpm - 56.0).abs() < 2.0, "{bpm}");
    }

    #[test]
    fn three_quaver_peak_folds_to_the_pulse() {
        // A reel at 115 whose melody also accents every third quaver: the 153 peak must read as 115.
        let mut t = Tempo::new();
        let a = clicks(115.0, 12.0);
        let b = clicks(115.0 * 4.0 / 3.0, 12.0);
        t.feed(&a.iter().zip(&b).map(|(x, y)| x + 1.3 * y).collect::<Vec<_>>());
        let bpm = t.estimate(Some("reel")).unwrap();
        assert!((bpm - 115.0).abs() < 2.0, "{bpm}");
        // Plain clicks at 153 have no pulse underneath them, so they are not folded.
        let mut t = Tempo::new();
        t.feed(&clicks(153.0, 12.0));
        let bpm = t.estimate(Some("reel")).unwrap();
        assert!((bpm - 153.0).abs() < 2.0, "{bpm}");
    }

    #[test]
    fn silence_gives_nothing() {
        let mut t = Tempo::new();
        t.feed(&vec![0.0; crate::SAMPLE_RATE as usize * 8]);
        assert!(t.estimate(None).is_none());
    }
}
