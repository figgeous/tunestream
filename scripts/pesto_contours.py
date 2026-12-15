"""PESTO per-frame pitch -> FolkFriend contour TSV (file, hop time, contour), mirroring
notes_from_lattice_path + contour_from_notes with confidence standing in for note power."""
import sys, os, subprocess
import numpy as np, torch, soundfile, pesto
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from bp_contours import quantise, CHARS, WINDOW, HOP

STEP_MS = float(os.environ.get("PESTO_STEP", "21.33"))      # FolkFriend: 1024 samples @ 48 kHz
MIN_CONF = float(os.environ.get("PESTO_CONF", "0.1"))        # stands in for MIN_NOTE_POWER
MIN_FRAMES = int(os.environ.get("PESTO_MINFRAMES", "3"))     # MIN_NOTE_DURATION
HIGHPASS = os.environ.get("PESTO_HP", "500")
MEDIAN = int(os.environ.get("PESTO_MEDIAN", "1"))        # frames; smooths flicker between neighbouring semitones

def frames_to_notes(midi, conf):
    notes = []  # (pitch, n_frames, power)
    for p, c in zip(midi, conf):
        if notes and notes[-1][0] == p:
            notes[-1][1] += 1; notes[-1][2] += c
        else:
            notes.append([p, 1, c])
    return [(p, n, e / n) for p, n, e in notes if e / n > MIN_CONF and n >= MIN_FRAMES and 48 <= p <= 95]

def main(path):
    wav = os.path.join(os.environ["S"], "pesto_tmp.wav")
    af = f"highpass=f={HIGHPASS}:poles=2,highpass=f={HIGHPASS}:poles=2" if HIGHPASS != "0" else "anull"
    subprocess.run(["ffmpeg", "-y", "-v", "error", "-i", path, "-ac", "1", "-ar", "48000", "-af", af, wav], check=True)
    data, sr = soundfile.read(wav, dtype='float32')
    x = torch.from_numpy(data)[None, :]
    with torch.no_grad():
        ts, f0, conf, _ = pesto.predict(x[0], sr, step_size=STEP_MS, convert_to_freq=True)
    ts = ts.numpy() / 1000.0; f0 = f0.numpy(); conf = conf.numpy()
    midi = np.where(f0 > 0, np.rint(69 + 12 * np.log2(np.maximum(f0, 1e-6) / 440.0)), 0).astype(int)
    if MEDIAN > 1:
        k = MEDIAN // 2
        pad = np.pad(midi, k, mode='edge')
        midi = np.array([int(np.median(pad[i:i + MEDIAN])) for i in range(len(midi))])
    step = STEP_MS / 1000.0
    t = HOP
    while t <= ts[-1] + HOP:
        sel = (ts > max(0.0, t - WINDOW)) & (ts <= t)
        notes = [(p, n * step, a) for p, n, a in frames_to_notes(midi[sel], conf[sel])]
        sys.stdout.write(f"{path}\t{t:.1f}\t{quantise(notes)}\n")
        t += HOP

for p in sys.argv[1:]:
    main(p)
