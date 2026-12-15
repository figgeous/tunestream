"""PESTO activations -> FolkFriend feature frames (48 energies per frame, MIDI 48-95, at
48000/1024 fps) as little-endian f32, plus a TSV line `audio file<TAB>bin path` for --features.
usage: pesto_features.py OUT_DIR audio... > features.tsv"""
import sys, os, subprocess
import numpy as np, torch, soundfile, pesto

STEP_MS = 1024 / 48000 * 1000
HIGHPASS = os.environ.get("PESTO_HP", "500")
LOW, HIGH = 48, 95

def main(out_dir, path):
    wav = os.path.join(out_dir, "tmp.wav")
    af = f"highpass=f={HIGHPASS}:poles=2,highpass=f={HIGHPASS}:poles=2" if HIGHPASS != "0" else "anull"
    subprocess.run(["ffmpeg", "-y", "-v", "error", "-i", path, "-ac", "1", "-ar", "48000", "-af", af, wav], check=True)
    x, sr = soundfile.read(wav, dtype="float32")
    with torch.no_grad():
        ts, f0, conf, act = pesto.predict(torch.from_numpy(x), sr, step_size=STEP_MS, convert_to_freq=False)
    act = act.numpy()                       # (frames, 384): 3 bins per semitone, MIDI 0..127
    bps = act.shape[1] // 128
    # Energy per semitone = activation mass around that semitone's centre bin, scaled by the
    # frame's RMS so silence stays quiet (FolkFriend drops low-power notes).
    frames = np.zeros((len(ts), HIGH - LOW + 1), dtype=np.float32)
    for m in range(LOW, HIGH + 1):
        c = m * bps
        frames[:, m - LOW] = act[:, max(0, c - 1):c + 2].sum(axis=1)
    hop = int(sr * STEP_MS / 1000)
    rms = np.array([np.sqrt(np.mean(x[i * hop:(i + 1) * hop] ** 2)) if (i + 1) * hop <= len(x) else 0.0 for i in range(len(ts))], dtype=np.float32)
    frames *= rms[:, None]
    out = os.path.join(out_dir, os.path.basename(path) + ".f32")
    frames.astype("<f4").tofile(out)
    sys.stdout.write(f"{path}\t{out}\n")

out_dir = sys.argv[1]
for p in sys.argv[2:]:
    main(out_dir, p)
