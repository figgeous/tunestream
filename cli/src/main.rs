use std::collections::BTreeMap;
use std::process::Command;
use std::time::{Duration, Instant};
use tunestream_core::{Config, Detector, Hop, SAMPLE_RATE};

const INDEX_URL: &str = "https://folkfriend-app-data.web.app/folkfriend-non-user-data.json";

struct Args {
    input: String,
    eval: bool,
    cfg: Config,
    speed: f32,
    noise: Option<String>,
    snr_db: f32,
    /// TSV of `audio file, hop time, contour`: use these instead of FolkFriend's decoder.
    contours: Option<String>,
    /// TSV of `audio file, path to f32 frames (48 per frame)`: FolkFriend decodes these instead of its own features.
    features: Option<String>,
}

fn parse_args() -> Args {
    let mut args = Args { input: String::new(), eval: false, cfg: Config::default(), speed: 1.0, noise: None, snr_db: 10.0, contours: None, features: None };
    let mut it = std::env::args().skip(1);
    while let Some(a) = it.next() {
        let mut num = |a: &str| it.next().unwrap_or_else(|| panic!("{a} needs a value")).parse::<f32>().expect(a);
        match a.as_str() {
            "eval" => args.eval = true,
            "--window" => args.cfg.window_s = num("--window"),
            "--hop" => args.cfg.hop_s = num("--hop"),
            "--highpass" => args.cfg.highpass_hz = num("--highpass"),
            "--weak-score" => args.cfg.weak_score = num("--weak-score"),
            "--strong-score" => args.cfg.strong_score = num("--strong-score"),
            "--confirm" => args.cfg.confirm = num("--confirm") as usize,
            "--min-score" => args.cfg.min_score = num("--min-score"),
            "--min-notes" => args.cfg.min_notes = num("--min-notes") as usize,
            "--tune-cents" => args.cfg.tune_cents = Some(num("--tune-cents")),
            "--margin" => args.cfg.min_margin = num("--margin"),
            "--tonality" => args.cfg.min_tonality = num("--tonality"),
            "--clear-after" => args.cfg.clear_after_s = num("--clear-after"),
            "--shifts" => args.cfg.shifts = it.next().expect("--shifts").split(',').map(|x| x.parse().expect("shift")).collect(),
            "--half" => args.cfg.half_length = num("--half") != 0.0,
            "--speed" => args.speed = num("--speed"),
            "--snr" => args.snr_db = num("--snr"),
            "--noise" => args.noise = it.next(),
            "--contours" => args.contours = it.next(),
            "--features" => args.features = it.next(),
            _ if a.starts_with('-') => panic!("unknown flag {a}"),
            _ => args.input = a,
        }
    }
    if args.input.is_empty() {
        eprintln!("usage: tunestream <audio file> [--window 20] [--hop 2] [--confirm 3 --min-score 0.15] [--shifts 0,12,-1,1,11,13] [--min-notes 60] [--highpass 500] [--weak-score 0.25 --strong-score 0.35] [--half 1|0] [--speed 1|0=max] [--noise file --snr 10] [--contours file.tsv] [--features file.tsv]");
        eprintln!("       tunestream eval truth.csv [same flags]");
        std::process::exit(2);
    }
    args
}

fn decode_pcm(path: &str) -> Vec<f32> {
    let out = Command::new("ffmpeg")
        .args(["-v", "error", "-i", path, "-f", "f32le", "-ac", "1", "-ar", &SAMPLE_RATE.to_string(), "-"])
        .output()
        .expect("ffmpeg not found");
    assert!(out.status.success(), "ffmpeg: {}", String::from_utf8_lossy(&out.stderr));
    out.stdout.chunks_exact(4).map(|b| f32::from_le_bytes([b[0], b[1], b[2], b[3]])).collect()
}

fn rms(x: &[f32]) -> f32 {
    (x.iter().map(|v| v * v).sum::<f32>() / x.len().max(1) as f32).sqrt()
}

// Tiles the noise over the signal, scaling it per second so that block's
// signal RMS / noise RMS = snr_db; silent blocks fall back to the whole-file gain.
fn add_noise(signal: &mut [f32], noise: &[f32], snr_db: f32) {
    let block = SAMPLE_RATE as usize;
    let snr = 10f32.powf(snr_db / 20.0);
    let global_gain = rms(signal) / rms(noise) / snr;
    for (b, chunk) in signal.chunks_mut(block).enumerate() {
        let noise_block: Vec<f32> = (0..chunk.len()).map(|i| noise[(b * block + i) % noise.len()]).collect();
        let sig_rms = rms(chunk);
        let gain = if sig_rms < 1e-4 { global_gain } else { sig_rms / rms(&noise_block) / snr };
        for (s, n) in chunk.iter_mut().zip(&noise_block) {
            *s += gain * n;
        }
    }
}

fn load_pcm(args: &Args, path: &str) -> Vec<f32> {
    let mut pcm = decode_pcm(path);
    if let Some(n) = &args.noise {
        add_noise(&mut pcm, &decode_pcm(n), args.snr_db);
    }
    pcm
}

fn tune_index_json() -> String {
    let mut path = dirs::home_dir().unwrap();
    path.push(".folkfriend");
    std::fs::create_dir_all(&path).unwrap();
    path.push("folkfriend-non-user-data.json");
    if !path.exists() {
        eprintln!("downloading tune index to {}", path.display());
        let body = reqwest::blocking::get(INDEX_URL).unwrap().text().unwrap();
        std::fs::write(&path, body).unwrap();
    }
    std::fs::read_to_string(path).unwrap()
}

/// Feed the file through a fresh detector hop by hop, pacing to `speed` x real time (0 = as fast as possible).
fn load_contours(path: &str, file: &str) -> std::collections::HashMap<u64, String> {
    std::fs::read_to_string(path)
        .expect("contours tsv")
        .lines()
        .filter_map(|l| {
            let f: Vec<&str> = l.split('\t').collect();
            (f.len() == 3 && f[0] == file).then(|| Some(((f[1].parse::<f32>().ok()? * 10.0).round() as u64, f[2].to_string()))).flatten()
        })
        .collect()
}

fn load_features(path: &str, file: &str) -> Option<Vec<[f32; 48]>> {
    let bin = std::fs::read_to_string(path)
        .expect("features tsv")
        .lines()
        .find_map(|l| l.split_once('\t').filter(|(f, _)| *f == file).map(|(_, p)| p.to_string()))?;
    let bytes = std::fs::read(&bin).expect("features bin");
    Some(bytes.chunks_exact(4 * 48).map(|c| {
        let mut f = [0f32; 48];
        for (i, b) in c.chunks_exact(4).enumerate() {
            f[i] = f32::from_le_bytes([b[0], b[1], b[2], b[3]]);
        }
        f
    }).collect())
}

fn stream(index_json: &str, pcm: &[f32], cfg: Config, speed: f32, contours: Option<std::collections::HashMap<u64, String>>, features: Option<Vec<[f32; 48]>>, mut on_hop: impl FnMut(&Hop)) {
    let chunk = (cfg.hop_s * SAMPLE_RATE as f32) as usize;
    let mut det = Detector::new(index_json.to_string(), cfg);
    if let Some(c) = contours {
        det.set_external_contours(c);
    }
    if let Some(f) = features {
        det.set_external_features(f);
    }
    let start = Instant::now();
    let mut fed = 0;
    for piece in pcm.chunks(chunk) {
        fed += piece.len();
        for h in det.push(piece) {
            on_hop(&h);
        }
        if speed > 0.0 {
            let due = start + Duration::from_secs_f32(fed as f32 / SAMPLE_RATE as f32 / speed);
            std::thread::sleep(due.saturating_duration_since(Instant::now()));
        }
    }
    if let Some(h) = det.flush() {
        on_hop(&h);
    }
}

struct Truth {
    start: Option<f32>,
    tune_ids: Vec<String>,
    name: String,
}

fn load_truth(path: &str) -> BTreeMap<String, Vec<Truth>> {
    let mut by_file: BTreeMap<String, Vec<Truth>> = BTreeMap::new();
    for line in std::fs::read_to_string(path).expect("truth csv").lines().skip(1) {
        // Split from the right: file names may contain commas, the other fields never do.
        let mut f: Vec<&str> = line.rsplitn(4, ',').collect();
        f.reverse();
        if f.len() < 4 || line.trim().is_empty() {
            continue;
        }
        by_file.entry(f[0].to_string()).or_default().push(Truth {
            start: if f[1].trim() == "?" { None } else { Some(f[1].parse().expect("start_sec")) },
            // `?` = a tune was played here that nobody could name.
            tune_ids: f[2].split('|').filter(|id| *id != "?").map(|id| tunestream_core::canonical(id).map_or(id.to_string(), |c| c.0.clone())).collect(),
            name: f[3].to_string(),
        });
    }
    by_file
}

/// Set mode: tune order known, boundaries not. Scores what the app would show.
fn eval_set(file: &str, truths: &[Truth], hops: &[(f32, Option<String>, Option<String>)], names: &std::collections::HashMap<String, String>) -> (usize, usize, usize, usize) {
    // Announced sequence, deduped on change.
    let mut seq: Vec<(f32, String)> = Vec::new();
    for (t, _, a) in hops {
        if let Some(a) = a {
            if seq.last().map(|x| &x.1) != Some(a) {
                seq.push((*t, a.clone()));
            }
        }
    }
    let known = |id: &str| truths.iter().position(|tr| tr.tune_ids.iter().any(|x| x == id));
    let mut found = vec![None; truths.len()];
    for (t, a) in &seq {
        if let Some(i) = known(a) {
            found[i].get_or_insert(*t);
        }
    }
    // An unlisted announcement may be an unnamed tune when one sits, in playing order, between the
    // listed tunes announced just before and just after it: those are unverified, not false.
    let unverified = |t: f32| {
        let lo = (0..truths.len()).filter(|&i| found[i].map_or(false, |f| f <= t)).max().map_or(0, |i| i + 1);
        let hi = (0..truths.len()).filter(|&i| found[i].map_or(false, |f| f > t)).min().unwrap_or(truths.len());
        lo < hi && truths[lo..hi].iter().any(|tr| tr.tune_ids.is_empty())
    };
    let unlisted: Vec<&(f32, String)> = seq.iter().filter(|(_, a)| known(a).is_none()).collect();
    let false_ann = unlisted.iter().filter(|(t, _)| !unverified(*t)).count();
    // Longest in-order run of distinct truth tunes among the announcements.
    let order: Vec<usize> = seq.iter().filter_map(|(_, a)| known(a)).collect();
    // best[k] = length of the longest increasing run ending at order[k]; a greedy pass would be
    // cut short by one out-of-place announcement of a late tune.
    let mut best: Vec<usize> = vec![];
    for (k, &i) in order.iter().enumerate() {
        best.push(1 + (0..k).filter(|&j| order[j] < i).map(|j| best[j]).max().unwrap_or(0));
    }
    let lis = best.into_iter().max().unwrap_or(0);
    println!("{file}");
    let mut prev_end = 0.0;
    for (i, tr) in truths.iter().enumerate() {
        let shown = if tr.tune_ids.is_empty() { "unnamed".to_string() } else { found[i].map_or("never".to_string(), |t| format!("{:.0}s", t)) };
        println!("  {:<34} {:>7}", tr.name, shown);
        if let Some(t) = found[i] { prev_end = t; }
    }
    let _ = prev_end;
    for (t, a) in &unlisted {
        let why = if unverified(*t) { "announced where an unnamed tune was played" } else { "announced, not in the truth" };
        println!("  {:<34} {:>7}   ({why})", format!("? {} [{}]", names.get(a).map(String::as_str).unwrap_or(""), a), format!("{t:.0}s"));
    }
    let covered = found.iter().filter(|f| f.is_some()).count();
    let named = truths.iter().filter(|tr| !tr.tune_ids.is_empty()).count();
    println!("  -> {covered}/{named} named tunes announced, {} in order, {false_ann} false announcements, {} unverified ({} unnamed tunes)", lis, unlisted.len() - false_ann, truths.len() - named);
    (covered, named, lis, false_ann)
}

fn eval(args: &Args) {
    let index_json = tune_index_json();
    let cfg = args.cfg.clone();
    println!("{:<28} {:>7} {:>7} {:>8} {:>9} {:>9} {:>6} {:>6} {:>6}", "tune", "start", "first", "stable", "ann", "ann_stbl", "wrong", "hops", "dim");
    let (mut sum_first, mut sum_stable, mut n, mut misses) = (0.0, 0.0, 0, 0);
    let (mut sum_ann, mut sum_ann_stable, mut ann_misses, mut total_wrong) = (0.0, 0.0, 0, 0);
    let mut sum_dim = 0.0f32;
    let (mut set_cov, mut set_total, mut set_order, mut set_false) = (0, 0, 0, 0);
    for (file, truths) in load_truth(&args.input) {
        let pcm = load_pcm(args, &file);
        let mut hops: Vec<(f32, Option<String>, Option<String>)> = Vec::new();
        let mut stale: Vec<usize> = Vec::new();
        let mut tempos: Vec<(f32, Option<f32>)> = Vec::new();
        let mut tempo_ms = 0.0f32;
        let mut names: std::collections::HashMap<String, String> = std::collections::HashMap::new();
        let (mut dec, mut qry, mut max_hop, mut contour_len) = (0.0f32, 0.0f32, 0.0f32, 0usize);
        stream(&index_json, &pcm, cfg.clone(), 0.0, args.contours.as_deref().map(|p| load_contours(p, &file)), args.features.as_deref().and_then(|p| load_features(p, &file)), |h| {
            hops.push((h.t, h.top.first().map(|c| c.tune_id.clone()), h.announced.as_ref().map(|a| a.0.clone())));
            stale.push(h.stale_hops);
            if let Some(a) = &h.announced {
                names.entry(a.0.clone()).or_insert_with(|| a.1.clone());
            }
            tempos.push((h.t, h.tempo_bpm));
            tempo_ms += h.tempo_ms;
            dec += h.decode_ms;
            qry += h.query_ms;
            max_hop = max_hop.max(h.decode_ms + h.query_ms);
            contour_len += h.contour.len();
        });
        let end = pcm.len() as f32 / SAMPLE_RATE as f32;
        if truths.iter().any(|t| t.start.is_none()) {
            let (c, n, o, f) = eval_set(&file, &truths, &hops, &names);
            set_cov += c; set_total += n; set_order += o; set_false += f;
            continue;
        }
        println!(
            "{file}  decode {:.0} ms/hop, query {:.0} ms/hop, tempo {:.2} ms/hop, worst hop {:.0} ms, mean contour {} notes",
            dec / hops.len() as f32,
            qry / hops.len() as f32,
            tempo_ms / hops.len() as f32,
            max_hop,
            contour_len / hops.len()
        );
        for (i, tr) in truths.iter().enumerate() {
            let start = tr.start.unwrap();
            let seg_end = truths.get(i + 1).and_then(|t| t.start).unwrap_or(end);
            let seg: Vec<_> = hops.iter().filter(|(t, _, _)| *t > start && *t <= seg_end).collect();
            let correct = |id: &Option<String>| id.as_ref().map_or(false, |id| tr.tune_ids.contains(id));
            let first = seg.iter().find(|(_, id, _)| correct(id)).map(|(t, _, _)| t - start);
            let stable = seg.iter().filter(|(_, id, _)| correct(id)).count() as f32 / seg.len().max(1) as f32;
            let ann_first = seg.iter().find(|(_, _, a)| correct(a)).map(|(t, _, _)| t - start);
            // When the display stops asserting a wrong tune: it is cleared, correct, or dimmed (stale >= 2).
            let dim = hops.iter().zip(&stale).filter(|((t, _, _), _)| *t > start && *t <= seg_end)
                .find(|((_, _, a), st)| a.is_none() || correct(a) || **st >= 2).map(|((t, _, _), _)| t - start);
            let ann_stable = seg.iter().filter(|(_, _, a)| correct(a)).count() as f32 / seg.len().max(1) as f32;
            // The previous tune lingering after a boundary is hysteresis lag, not a false announcement.
            let prev: &[String] = if i > 0 { &truths[i - 1].tune_ids } else { &[] };
            let mut wrong: Vec<&String> =
                seg.iter().filter_map(|(_, _, a)| a.as_ref()).filter(|a| !tr.tune_ids.contains(a) && !prev.contains(a)).collect();
            wrong.dedup();
            let fmt = |x: Option<f32>| x.map_or("never".to_string(), |s| format!("{s:.1}s"));
            let mut bpms: Vec<f32> = tempos.iter().filter(|(t, _)| *t > start + 6.0 && *t <= seg_end).filter_map(|(_, b)| *b).collect();
            bpms.sort_by(|a, b| a.partial_cmp(b).unwrap());
            let (med, spread) = match bpms.as_slice() {
                [] => ("-".to_string(), "-".to_string()),
                _ => (format!("{:.0}", bpms[bpms.len() / 2]), format!("{:.0}-{:.0}", bpms[bpms.len() / 10], bpms[bpms.len() * 9 / 10])),
            };
            println!(
                "  {:<26} {:>6.0}s {:>7} {:>7.0}% {:>9} {:>8.0}% {:>6} {:>6} {:>6}   bpm {med} ({spread})",
                tr.name, start, fmt(first), stable * 100.0, fmt(ann_first), ann_stable * 100.0, wrong.len(), seg.len(), fmt(dim)
            );
            n += 1;
            sum_stable += stable;
            sum_ann_stable += ann_stable;
            total_wrong += wrong.len();
            match first {
                Some(s) => sum_first += s,
                None => misses += 1,
            }
            if let Some(d) = dim { sum_dim += d; }
            match ann_first {
                Some(s) => sum_ann += s,
                None => ann_misses += 1,
            }
        }
    }
    if set_total > 0 {
        println!("\nsets: {set_cov}/{set_total} tunes announced, {set_order} in order, {set_false} false announcements");
    }
    if n == 0 {
        return;
    }
    println!(
        "\n{n} tunes, window {}s hop {}s{}: raw first-correct {:.1}s ({misses} never), stable {:.0}% | announced (confirm {} min {}): first {:.1}s ({ann_misses} never), stable {:.0}%, wrong announcements {total_wrong}, display stops asserting the old tune {:.1}s",
        cfg.window_s,
        cfg.hop_s,
        args.noise.as_ref().map_or(String::new(), |n| format!(" noise {n} @ {} dB", args.snr_db)),
        sum_first / (n - misses).max(1) as f32,
        100.0 * sum_stable / n.max(1) as f32,
        cfg.confirm,
        cfg.min_score,
        sum_ann / (n - ann_misses).max(1) as f32,
        100.0 * sum_ann_stable / n.max(1) as f32,
        sum_dim / n.max(1) as f32,
    );
}

fn main() {
    let args = parse_args();
    if args.eval {
        return eval(&args);
    }
    if args.input == "dupes" {
        // `tunestream dupes [--min-score S]` prints `tune_id,name,other_id,other_name,score` for every
        // pair of tunes the matcher scores alike; `dupes.py` turns it into core/dupes.json.
        let index = tune_index_json();
        let det = Detector::new(index.clone(), args.cfg.clone());
        println!("tune_id,name,other_id,other_name,score");
        for (t, n, o, on, s) in det.duplicates(&index, args.cfg.min_score, |n| if n % 500 == 0 { eprintln!("{n} tunes") }) {
            println!("{t},{n:?},{o},{on:?},{s:.3}");
        }
        return;
    }
    let pcm = load_pcm(&args, &args.input);
    eprintln!("{}: {:.1}s", args.input, pcm.len() as f32 / SAMPLE_RATE as f32);
    stream(&tune_index_json(), &pcm, args.cfg.clone(), args.speed, args.contours.as_deref().map(|p| load_contours(p, &args.input)), args.features.as_deref().and_then(|p| load_features(p, &args.input)), |h| {
        if h.top.is_empty() {
            return println!("{:6.1}s  -", h.t);
        }
        let top: Vec<String> = h.top.iter().map(|c| format!("{:.2} {} [{}]", c.score, c.name, c.setting_id)).collect();
        let ann = h.announced.as_ref().map_or("-".to_string(), |a| a.1.clone());
        let ann = h.pending.as_ref().map_or(ann.clone(), |p| format!("{ann} ?{} {}/", p.1.chars().take(10).collect::<String>(), p.2));
        let bpm = h.tempo_bpm.map_or("  -".to_string(), |b| format!("{b:3.0}"));
        println!("{:6.1}s {bpm}bpm >> {ann:<28} {} [{:+} {:+.0}c T{:.2} S{}] | {}", h.t, top.join("  "), h.shift, h.tune_cents, h.tonality, h.stale_hops, h.contour);
    });
}
