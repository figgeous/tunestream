use folkfriend::FolkFriend;
use rayon::prelude::*;
use serde::Serialize;
use std::time::Instant;

pub mod jni;
pub mod tempo;

pub const SAMPLE_RATE: u32 = 48_000;
const LOCK_AFTER: usize = 3;
const PROBE_EVERY: usize = 5;
const RETUNE_CENTS: f32 = 10.0;
const TUNER_FRAME: usize = 4096;
const TUNER_MIN_AGREEMENT: f32 = 0.15;
const ONSET_QUIET_HOPS: usize = 2;
const ONSET_KEEP_S: f32 = 4.0;

#[derive(Clone, Debug)]
pub struct Config {
    pub window_s: f32,
    pub hop_s: f32,
    pub confirm: usize,
    pub min_score: f32,
    /// Semitone shifts tried when matching; the best-scoring one wins. Covers octave-down
    /// instruments (tenor banjo) and recordings a semitone off concert pitch.
    pub shifts: Vec<i32>,
    /// Hops with fewer decoded notes than this are not matched: short contours inflate alignment scores.
    pub min_notes: usize,
    /// Fixed tuning offset in cents (positive = sharp), compensated by lying to the decoder about the
    /// sample rate. `None` estimates it from the audio each hop.
    pub tune_cents: Option<f32>,
    /// A hop only counts as evidence of a tune if the top score leads second place by this much.
    pub min_margin: f32,
    /// ...and the window's tonality is at least this (noise sits below ~0.2), unless the score reaches `strong_score`.
    pub min_tonality: f32,
    /// ...and the contour has at least this many notes (short contours score high).
    pub min_evidence_notes: usize,
    /// Seconds without an evidence hop before the announced tune is cleared.
    pub clear_after_s: f32,
    /// While a tune is announced, a challenger scoring below this counts only half a hop
    /// towards displacing it, so a weak run near the floor needs twice the confirmation.
    pub weak_score: f32,
    /// A hop scoring at least this counts one and a half, so a strong tune is announced after two.
    pub strong_score: f32,
    /// High-pass cutoff applied to incoming audio (0 = off). Bouzouki and guitar chop sit
    /// below the melody and pull the pitch tracker down into the bass.
    pub highpass_hz: f32,
    /// Also match every window at half note length and keep whichever form scores higher.
    pub half_length: bool,
}

impl Default for Config {
    fn default() -> Config {
        Config { window_s: 20.0, hop_s: 2.0, confirm: 3, min_score: 0.15, shifts: vec![0, 12, -1, 1, 11, 13], min_notes: 60, tune_cents: None, min_margin: 0.06, min_tonality: 0.15, min_evidence_notes: 40, clear_after_s: 16.0, weak_score: 0.25, strong_score: 0.35, highpass_hz: 500.0, half_length: true }
    }
}

/// thesession has the same tune under several IDs (Ballintore Fancy is 1437, 8690 and 6764);
/// `dupes.json` (built by `tunestream dupes` + `dupes.py`) maps each extra ID to one canonical
/// `(tune_id, name)`, so a hop that switches between them is not a tune change.
fn dupes() -> &'static std::collections::HashMap<String, (String, String)> {
    static MAP: std::sync::OnceLock<std::collections::HashMap<String, (String, String)>> = std::sync::OnceLock::new();
    MAP.get_or_init(|| serde_json::from_str(include_str!("../dupes.json")).expect("dupes.json"))
}

pub fn canonical(tune_id: &str) -> Option<&'static (String, String)> {
    dupes().get(tune_id)
}

#[derive(Clone, Debug, Serialize)]
pub struct Candidate {
    pub score: f32,
    pub tune_id: String,
    pub setting_id: String,
    pub name: String,
    pub dance: String,
    /// Key as thesession writes it, e.g. "Edorian".
    pub mode: String,
}

#[derive(Clone, Debug, Serialize)]
pub struct Hop {
    pub t: f32,
    pub top: Vec<Candidate>,
    pub contour: String,
    pub announced: Option<(String, String)>, // tune_id, name
    /// Hops in a row the announced tune has not been top-1: 0 while it keeps winning,
    /// so the UI can dim a tune the detector is losing before the announcer gives it up.
    pub stale_hops: usize,
    /// Candidate being confirmed: tune_id, name, wins so far (absent once announced or when nothing qualifies).
    pub pending: Option<(String, String, usize)>,
    pub shift: i32,
    pub tune_cents: f32,
    /// How strongly the window's spectral peaks sit on a pitch grid (0 = noise, ~0.5+ = music).
    pub tonality: f32,
    /// Beats per minute from the onset envelope, folded into the top candidate's tune-type range.
    pub tempo_bpm: Option<f32>,
    pub tempo_ms: f32,
    pub decode_ms: f32,
    pub query_ms: f32,
}

// Announces a tune only after `confirm` evidence hops in a row name it, and keeps it until
// another tune does the same or no evidence has arrived for `clear_after_s`.
struct Announcer {
    confirm: usize,
    clear_after_s: f32,
    weak_score: f32,
    strong_score: f32,
    candidate: Option<String>,
    candidate_name: String,
    streak: f32,
    announced: Option<(String, String)>,
    last_evidence_t: f32,
}

impl Announcer {
    fn observe(&mut self, t: f32, evidence: Option<&Candidate>) -> &Option<(String, String)> {
        match evidence {
            Some(c) => {
                self.last_evidence_t = t;
                let weight = if self.announced.is_some() && c.score < self.weak_score {
                    0.5
                } else if c.score >= self.strong_score {
                    1.5
                } else {
                    1.0
                };
                if self.candidate.as_deref() == Some(&c.tune_id) {
                    self.streak += weight;
                } else {
                    self.candidate = Some(c.tune_id.clone());
                    self.candidate_name = c.name.clone();
                    self.streak = weight;
                }
                if self.streak >= self.confirm as f32 && self.announced.as_ref().map(|a| &a.0) != Some(&c.tune_id) {
                    self.announced = Some((c.tune_id.clone(), c.name.clone()));
                }
            }
            None if t - self.last_evidence_t > self.clear_after_s => {
                self.announced = None;
                self.candidate = None;
                self.streak = 0.0;
            }
            None => {}
        }
        &self.announced
    }
}

pub struct Detector {
    ff: FolkFriend,
    shifts: Vec<i32>,
    min_notes: usize,
    fixed_cents: Option<f32>,
    applied_cents: f32,
    tuner: Tuner,
    tempo: tempo::Tempo,
    highpass: Option<HighPass>,
    tonality: f32,
    quiet_hops: usize,
    min_score: f32,
    min_margin: f32,
    min_tonality: f32,
    min_evidence_notes: usize,
    half_length: bool,

    // Once a shift keeps winning, query only it (plus 0) and re-probe every PROBE_EVERY hops.
    locked_shift: Option<i32>,
    last_shift: i32,
    shift_streak: usize,
    hop_count: usize,
    window: usize,
    hop: usize,
    buf: Vec<f32>,
    since_hop: usize,
    consumed: usize,
    announcer: Announcer,
    stale_hops: usize,
    stale: f32,
    /// Contours supplied from outside (an alternative transcriber), keyed by hop time in
    /// tenths of a second; when set, FolkFriend's own decoder is bypassed.
    external_contours: Option<std::collections::HashMap<u64, String>>,
    /// Per-frame note energies from an outside front-end at FolkFriend's frame rate
    /// (SAMPLE_RATE / 1024); when set, FolkFriend's feature extraction is bypassed but its decoder runs.
    external_features: Option<Vec<[f32; 48]>>,
}

impl Detector {
    pub fn new(index_json: String, cfg: Config) -> Detector {
        let mut ff = FolkFriend::new();
        ff.load_index_from_json_string(index_json);
        ff.set_sample_rate(decoder_rate(cfg.tune_cents.unwrap_or(0.0))).unwrap();
        Detector {
            ff,
            shifts: if cfg.shifts.is_empty() { vec![0] } else { cfg.shifts.clone() },
            min_notes: cfg.min_notes,
            fixed_cents: cfg.tune_cents,
            applied_cents: cfg.tune_cents.unwrap_or(0.0),
            tuner: Tuner::new(),
            tempo: tempo::Tempo::new(),
            highpass: (cfg.highpass_hz > 0.0).then(|| HighPass::new(cfg.highpass_hz)),
            tonality: 0.0,
            quiet_hops: 0,
            locked_shift: None,
            last_shift: 0,
            shift_streak: 0,
            hop_count: 0,
            window: (cfg.window_s * SAMPLE_RATE as f32) as usize,
            hop: (cfg.hop_s * SAMPLE_RATE as f32) as usize,
            buf: Vec::new(),
            since_hop: 0,
            consumed: 0,
            external_contours: None,
            external_features: None,
            stale_hops: 0,
            stale: 0.0,
            announcer: Announcer { confirm: cfg.confirm, clear_after_s: cfg.clear_after_s, weak_score: cfg.weak_score, strong_score: cfg.strong_score, candidate: None, candidate_name: String::new(), streak: 0.0, announced: None, last_evidence_t: 0.0 },
            min_score: cfg.min_score,
            min_margin: cfg.min_margin,
            min_tonality: cfg.min_tonality,
            min_evidence_notes: cfg.min_evidence_notes,
            half_length: cfg.half_length,
        }
    }

    pub fn set_external_contours(&mut self, contours: std::collections::HashMap<u64, String>) {
        self.external_contours = Some(contours);
    }

    pub fn set_external_features(&mut self, frames: Vec<[f32; 48]>) {
        self.external_features = Some(frames);
    }

    pub fn version(&self) -> String {
        self.ff.version()
    }

    pub fn aliases(&self, tune_id: &str) -> Vec<String> {
        self.ff.aliases_from_tune_id(tune_id.to_string()).unwrap_or_default()
    }

    /// Queries the opening of one setting per tune against the index and reports every other
    /// tune scoring at least `min_score`: (tune_id, name, other_id, other_name, score).
    /// Offline pass behind `dupes.json`; ~0.5 s per tune.
    pub fn duplicates(&self, index_json: &str, min_score: f32, on_tune: impl FnMut(usize) + Send) -> Vec<(String, String, String, String, f32)> {
        let index = folkfriend::index::tune_index_from_string(&index_json.to_string());
        let mut first: std::collections::BTreeMap<&str, (&str, &str)> = std::collections::BTreeMap::new();
        for (sid, s) in &index.settings {
            let e = first.entry(s.tune_id.as_str()).or_insert((sid.as_str(), s.contour.as_str()));
            if sid.as_str() < e.0 {
                *e = (sid.as_str(), s.contour.as_str());
            }
        }
        let tunes: Vec<_> = first.into_iter().collect();
        let done = std::sync::atomic::AtomicUsize::new(0);
        let on_tune = std::sync::Mutex::new(on_tune);
        tunes
            .par_iter()
            .flat_map(|&(tid, (_, contour))| {
                let head: String = contour.chars().take(200).collect();
                let mut best: std::collections::BTreeMap<String, (String, f32)> = std::collections::BTreeMap::new();
                for r in self.ff.run_transcription_query(&head).unwrap_or_default().iter().filter(|r| r.setting.tune_id != tid && r.score >= min_score) {
                    let e = best.entry(r.setting.tune_id.clone()).or_insert((r.display_name.clone(), r.score));
                    if r.score > e.1 {
                        *e = (r.display_name.clone(), r.score);
                    }
                }
                let out: Vec<_> = best.into_iter().map(|(oid, (oname, score))| (tid.to_string(), oid, oname, score)).collect();
                let n = done.fetch_add(1, std::sync::atomic::Ordering::Relaxed) + 1;
                (on_tune.lock().unwrap())(n);
                out
            })
            .collect::<Vec<_>>()
            .into_iter()
            .map(|(tid, oid, oname, score)| (tid.clone(), self.aliases(&tid).first().cloned().unwrap_or_default(), oid, oname, score))
            .collect()
    }

    /// Feed PCM at SAMPLE_RATE; returns one Hop per hop boundary crossed.
    pub fn push(&mut self, pcm: &[f32]) -> Vec<Hop> {
        let filtered: Vec<f32>;
        let pcm = match &mut self.highpass {
            Some(hp) => {
                filtered = pcm.iter().map(|&x| hp.run(x)).collect();
                &filtered[..]
            }
            None => pcm,
        };
        let mut hops = Vec::new();
        let mut i = 0;
        while i < pcm.len() {
            let take = (self.hop - self.since_hop).min(pcm.len() - i);
            self.buf.extend_from_slice(&pcm[i..i + take]);
            self.tempo.feed(&pcm[i..i + take]);
            i += take;
            self.since_hop += take;
            self.consumed += take;
            if self.since_hop == self.hop {
                self.since_hop = 0;
                hops.push(self.analyse());
            }
        }
        hops
    }

    /// Analyse whatever is buffered now, e.g. at end of input.
    pub fn flush(&mut self) -> Option<Hop> {
        if self.since_hop == 0 {
            return None;
        }
        self.since_hop = 0;
        Some(self.analyse())
    }

    fn analyse(&mut self) -> Hop {
        if self.buf.len() > self.window {
            self.buf.drain(..self.buf.len() - self.window);
        }
        let t = self.consumed as f32 / SAMPLE_RATE as f32;
        let (tonality, estimate) = self.tuner.estimate(&self.buf);
        self.tonality = tonality;
        // Music starting after a pause: judged on the last few seconds so it is seen within a hop
        // or two, then the noise-filled window is dropped so the new tune is matched on its own.
        let keep = (ONSET_KEEP_S * SAMPLE_RATE as f32) as usize;
        let recent = self.tuner.estimate(&self.buf[self.buf.len().saturating_sub(keep)..]).0;
        if recent >= self.min_tonality && self.quiet_hops >= ONSET_QUIET_HOPS {
            if self.buf.len() > keep {
                self.buf.drain(..self.buf.len() - keep);
            }
            // Whatever shift the noise locked onto is meaningless for the new tune.
            self.locked_shift = None;
            self.shift_streak = 0;
        }
        self.quiet_hops = if recent < self.min_tonality { self.quiet_hops + 1 } else { 0 };
        if self.fixed_cents.is_none() {
            if let Some(c) = estimate {
                // A quarter-tone reads as +50 or -50 at random; a whole-semitone difference is
                // no difference at all (the shift search covers it), so compare modulo 100 cents.
                let diff = ((c - self.applied_cents + 50.0).rem_euclid(100.0)) - 50.0;
                if diff.abs() > RETUNE_CENTS {
                    self.applied_cents = c;
                    self.ff.set_sample_rate(decoder_rate(c)).unwrap();
                }
            }
        }
        self.ff.flush_pcm_buffer();
        match &self.external_features {
            Some(frames) => {
                let fps = SAMPLE_RATE as f32 / 1024.0;
                let hi = ((t * fps) as usize).min(frames.len());
                let lo = hi.saturating_sub((self.buf.len() as f32 / 1024.0) as usize);
                self.ff.feed_features(frames[lo..hi].to_vec());
            }
            None => self.ff.feed_entire_pcm_signal(self.buf.clone()),
        }
        let t0 = Instant::now();
        let transcribed = match &self.external_contours {
            Some(m) => m.get(&((t * 10.0).round() as u64)).filter(|c| c.len() > 3).cloned().ok_or(()),
            None => self.ff.transcribe_pcm_buffer().map_err(|_| ()),
        };
        let decode_ms = t0.elapsed().as_secs_f32() * 1000.0;
        let t1 = Instant::now();
        let mut shift = 0;
        let (contour, top) = match transcribed {
            Err(_) => (String::new(), vec![]),
            // While the window is still filling, require proportionally fewer notes; a full window
            // with few notes is a gap between tunes and stays gated.
            Ok(contour) if contour.len() < self.min_notes * self.buf.len() / self.window => (contour, vec![]),
            Ok(contour) => {
                self.hop_count += 1;
                let shifts: Vec<i32> = match self.locked_shift {
                    Some(l) if self.hop_count % PROBE_EVERY != 0 => if l == 0 { vec![0] } else { vec![l, 0] },
                    _ => self.shifts.clone(),
                };
                // A tune played at half the pace the decoder assumes comes out with every note doubled
                // (polkas do); every second note is then the tune as the index writes it.
                let halved: String = contour.chars().step_by(2).collect();
                let variants: Vec<(i32, bool)> = shifts.iter().flat_map(|&s| [(s, false)].into_iter().chain(self.half_length.then_some((s, true)))).collect();
                let best = variants
                    .par_iter()
                    .map(|&(shift, half)| {
                        let top: Vec<Candidate> = self
                            .ff
                            .run_transcription_query(&shift_contour(if half { &halved } else { &contour }, shift))
                            .unwrap_or_default()
                            .iter()
                            .map(|r| {
                                let (tune_id, name) = canonical(&r.setting.tune_id).cloned().unwrap_or((r.setting.tune_id.clone(), r.display_name.clone()));
                                Candidate { score: r.score, tune_id, setting_id: r.setting_id.clone(), name, dance: r.setting.dance.clone(), mode: r.setting.mode.clone() }
                            })
                            .scan(Vec::new(), |seen: &mut Vec<String>, c| {
                                let fresh = !seen.contains(&c.tune_id);
                                seen.push(c.tune_id.clone());
                                Some(fresh.then_some(c))
                            })
                            .flatten()
                            .take(3)
                            .collect();
                        (shift, half, top)
                    })
                    .max_by(|a, b| {
                        let score = |t: &Vec<Candidate>| t.first().map_or(0.0, |c| c.score);
                        score(&a.2).partial_cmp(&score(&b.2)).unwrap()
                    })
                    .unwrap_or((0, false, vec![]));
                shift = best.0;
                self.shift_streak = if shift == self.last_shift { self.shift_streak + 1 } else { 1 };
                self.last_shift = shift;
                if self.shift_streak >= LOCK_AFTER {
                    self.locked_shift = Some(shift);
                } else if self.locked_shift.is_some() && shifts.len() > 2 {
                    self.locked_shift = None;
                }
                // The matched form is what the evidence gate counts notes on.
                (if best.1 { halved } else { contour }, best.2)
            }
        };
        let query_ms = t1.elapsed().as_secs_f32() * 1000.0;
        let t2 = Instant::now();
        let tempo_bpm = self.tempo.estimate(top.first().map(|c| c.dance.as_str()));
        let tempo_ms = t2.elapsed().as_secs_f32() * 1000.0;
        let evidence = match top.as_slice() {
            [first, rest @ ..]
                if first.score >= self.min_score
                    && first.score - rest.first().map_or(0.0, |c| c.score) >= self.min_margin
                    // A strong match is music whatever the tonality reads: a loud room pulls it under the floor.
                    && (self.tonality >= self.min_tonality || first.score >= self.announcer.strong_score)
                    && contour.len() >= self.min_evidence_notes =>
            {
                Some(first)
            }
            _ => None,
        };
        let announced = self.announcer.observe(t, evidence).clone();
        // Losing the announced tune: an evidence hop for another tune counts one, a hop that fails
        // the evidence gates (a sparse contour in a slow passage) only half, so two weak hops
        // alone do not fade the name; any hop naming the announced tune on top resets.
        self.stale = match (&announced, evidence, top.first()) {
            (Some(a), _, Some(c)) if c.tune_id == a.0 => 0.0,
            (Some(a), Some(c), _) if c.tune_id != a.0 => self.stale + 1.0,
            (Some(_), None, Some(_)) => self.stale + 0.5,
            (Some(_), None, None) => self.stale,
            _ => 0.0,
        };
        self.stale_hops = self.stale as usize;
        let pending = match (&self.announcer.candidate, &announced) {
            (Some(c), ann) if self.announcer.streak > 0.0 && ann.as_ref().map(|a| &a.0) != Some(c) => {
                Some((c.clone(), self.announcer.candidate_name.clone(), self.announcer.streak as usize))
            }
            _ => None,
        };
        Hop { t, top, contour, announced, stale_hops: self.stale_hops, pending, shift, tune_cents: self.applied_cents, tonality: self.tonality, tempo_bpm, tempo_ms, decode_ms, query_ms }
    }
}

/// Transposes a FolkFriend contour string by `semitones`; notes that leave the supported range are dropped.
pub fn shift_contour(contour: &str, semitones: i32) -> String {
    if semitones == 0 {
        return contour.to_string();
    }
    let chars = &folkfriend::ff_config::CONTOUR_TO_QUERY_CHAR;
    contour
        .chars()
        .filter_map(|c| {
            let i = chars.iter().position(|&x| x == c)? as i32 + semitones;
            chars.get(usize::try_from(i).ok()?).copied()
        })
        .collect()
}

/// Two cascaded second-order Butterworth high-pass sections (24 dB/octave).
struct HighPass {
    b: [f32; 3],
    a: [f32; 2],
    state: [[f32; 2]; 2],
}

impl HighPass {
    fn new(cutoff_hz: f32) -> HighPass {
        let w = 2.0 * std::f32::consts::PI * cutoff_hz / SAMPLE_RATE as f32;
        let (sin, cos) = w.sin_cos();
        let alpha = sin / (2.0 * std::f32::consts::FRAC_1_SQRT_2);
        let a0 = 1.0 + alpha;
        HighPass {
            b: [(1.0 + cos) / 2.0 / a0, -(1.0 + cos) / a0, (1.0 + cos) / 2.0 / a0],
            a: [-2.0 * cos / a0, (1.0 - alpha) / a0],
            state: [[0.0; 2]; 2],
        }
    }

    fn run(&mut self, x: f32) -> f32 {
        let mut x = x;
        for s in &mut self.state {
            // Transposed direct form II.
            let y = self.b[0] * x + s[0];
            s[0] = self.b[1] * x - self.a[0] * y + s[1];
            s[1] = self.b[2] * x - self.a[1] * y;
            x = y;
        }
        x
    }
}

/// Sample rate to declare so that a recording `cents` sharp decodes at concert pitch.
fn decoder_rate(cents: f32) -> u32 {
    (SAMPLE_RATE as f32 * 2f32.powf(-cents / 1200.0)).round() as u32
}

/// Estimates how far the recording sits from equal temperament at A440, from the
/// deviation of spectral peaks to the nearest semitone (circular mean, so a
/// quarter-tone sharp and flat agree).
struct Tuner {
    fft: std::sync::Arc<dyn rustfft::Fft<f32>>,
    window: Vec<f32>,
}

impl Tuner {
    fn new() -> Tuner {
        let n = TUNER_FRAME;
        Tuner {
            fft: rustfft::FftPlanner::new().plan_fft_forward(n),
            window: (0..n).map(|i| 0.5 - 0.5 * (2.0 * std::f32::consts::PI * i as f32 / n as f32).cos()).collect(),
        }
    }

    /// Returns (agreement, cents offset if the agreement is strong enough).
    fn estimate(&self, pcm: &[f32]) -> (f32, Option<f32>) {
        let n = TUNER_FRAME;
        let bin_hz = SAMPLE_RATE as f32 / n as f32;
        let (lo, hi) = ((200.0 / bin_hz) as usize, (2000.0 / bin_hz) as usize);
        let (mut sx, mut sy, mut count) = (0.0f32, 0.0f32, 0usize);
        let mut buf = vec![rustfft::num_complex::Complex::new(0.0f32, 0.0); n];
        for frame in pcm.chunks_exact(n) {
            for (b, (x, w)) in buf.iter_mut().zip(frame.iter().zip(&self.window)) {
                *b = rustfft::num_complex::Complex::new(x * w, 0.0);
            }
            self.fft.process(&mut buf);
            let mag: Vec<f32> = buf[..n / 2].iter().map(|c| c.norm()).collect();
            let max = mag[lo..hi].iter().cloned().fold(0.0, f32::max);
            for i in lo..hi {
                if mag[i] > mag[i - 1] && mag[i] >= mag[i + 1] && mag[i] > 0.05 * max {
                    let (a, b, c) = (mag[i - 1], mag[i], mag[i + 1]);
                    let denom = a - 2.0 * b + c;
                    let p = if denom != 0.0 { 0.5 * (a - c) / denom } else { 0.0 };
                    let cents = 1200.0 * ((i as f32 + p) * bin_hz / 440.0).log2();
                    let angle = cents / 100.0 * 2.0 * std::f32::consts::PI;
                    sx += angle.cos();
                    sy += angle.sin();
                    count += 1;
                }
            }
        }
        if count == 0 {
            return (0.0, None);
        }
        let agreement = (sx * sx + sy * sy).sqrt() / count as f32;
        (agreement, (agreement >= TUNER_MIN_AGREEMENT).then(|| sy.atan2(sx) / (2.0 * std::f32::consts::PI) * 100.0))
    }
}

#[cfg(test)]
mod highpass_tests {
    use super::*;

    fn gain_db(hz: f32) -> f32 {
        let mut hp = HighPass::new(350.0);
        let n = SAMPLE_RATE as usize;
        let out: Vec<f32> = (0..n).map(|i| hp.run((2.0 * std::f32::consts::PI * hz * i as f32 / SAMPLE_RATE as f32).sin())).collect();
        let peak = out[n / 2..].iter().fold(0.0f32, |m, &x| m.max(x.abs()));
        20.0 * peak.log10()
    }

    #[test]
    fn passes_melody_and_cuts_bass() {
        assert!(gain_db(1000.0) > -1.0, "1 kHz {}", gain_db(1000.0));
        assert!(gain_db(100.0) < -40.0, "100 Hz {}", gain_db(100.0));
        assert!(gain_db(1000.0).is_finite());
    }
}

#[cfg(test)]
mod announcer_tests {
    use super::*;

    fn cand(id: &str, score: f32) -> Candidate {
        Candidate { score, tune_id: id.into(), setting_id: String::new(), name: id.into(), dance: String::new(), mode: String::new() }
    }

    #[test]
    fn weak_challenger_needs_twice_the_hops() {
        let mut a = Announcer { confirm: 3, clear_after_s: 16.0, weak_score: 0.25, strong_score: 0.35, candidate: None, candidate_name: String::new(), streak: 0.0, announced: None, last_evidence_t: 0.0 };
        let mut t = 0.0;
        for _ in 0..3 {
            t += 2.0;
            a.observe(t, Some(&cand("A", 0.2)));
        }
        assert_eq!(a.announced.as_ref().map(|x| x.0.as_str()), Some("A"), "first announcement takes 3 hops at any score");
        for _ in 0..5 {
            t += 2.0;
            a.observe(t, Some(&cand("B", 0.2)));
            assert_eq!(a.announced.as_ref().map(|x| x.0.as_str()), Some("A"));
        }
        t += 2.0;
        a.observe(t, Some(&cand("B", 0.2)));
        assert_eq!(a.announced.as_ref().map(|x| x.0.as_str()), Some("B"), "weak challenger displaces after 6 hops");
        for _ in 0..2 {
            t += 2.0;
            a.observe(t, Some(&cand("C", 0.4)));
        }
        assert_eq!(a.announced.as_ref().map(|x| x.0.as_str()), Some("C"), "strong challenger needs only 2");
    }
}
