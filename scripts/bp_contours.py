"""Basic Pitch -> FolkFriend contour TSV (file, hop time, contour) for tunestream --contours."""
import sys, os, subprocess, numpy as np
from basic_pitch.inference import predict
from basic_pitch import ICASSP_2022_MODEL_PATH

CHARS = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUV"  # MIDI 48..95
WINDOW, HOP = 20.0, 2.0
LOW_CUT = int(os.environ.get("BP_LOW", "0"))        # drop notes below this MIDI (0 = keep all)
ONSET, FRAME = float(os.environ.get("BP_ONSET", "0.5")), float(os.environ.get("BP_FRAME", "0.3"))
MIN_LEN = float(os.environ.get("BP_MINLEN", "0.058"))
MELODY = os.environ.get("BP_MELODY", "0") == "1"    # keep only the loudest note at any instant

def quantise(notes):
    """FolkFriend's tempo search: pick the quaver length that explains the durations best."""
    if len(notes) <= 3:
        return ""
    best = (-1e9, None)
    for bpm in range(60, 240, 5):
        quaver = 60.0 / bpm / 2.0
        q = []
        for p, dur, amp in notes:
            exact = dur / quaver
            n = max(1, round(exact)) if exact > 0.2 else 0
            q.append((p, exact, n, amp))
        total = sum(d for _, d, _ in notes)
        err = sum(abs(e - n) * a for _, e, n, a in q)
        quant_score = 1.0 - err * quaver / total
        prob = sum(3.0 - 0.5 * n for _, _, n, _ in q) / len(q)
        score = prob * quant_score
        if score > best[0]:
            best = (score, q)
    return "".join(CHARS[p - 48] * n for p, _, n, _ in best[1])

def main(path):
    # Basic Pitch wants 22.05 kHz mono; decode with ffmpeg to a temp wav.
    wav = os.path.join(os.environ["S"], "bp_tmp.wav")
    subprocess.run(["ffmpeg", "-y", "-v", "error", "-i", path, "-ac", "1", "-ar", "22050", wav], check=True)
    _, _, events = predict(wav, ICASSP_2022_MODEL_PATH, onset_threshold=ONSET, frame_threshold=FRAME,
                           minimum_note_length=MIN_LEN * 1000, minimum_frequency=None, maximum_frequency=None)
    # events: (start_s, end_s, midi, amplitude, bends)
    ev = sorted((s, e, int(p), a) for s, e, p, a, _ in events if 48 <= p <= 95 and p >= LOW_CUT)
    dur = max(e for _, e, _, _ in ev) if ev else 0
    out = sys.stdout
    t = HOP
    while t <= dur + HOP:
        lo = max(0.0, t - WINDOW)
        win = [(s, e, p, a) for s, e, p, a in ev if e > lo and s < t]
        if MELODY:
            # ponytail: greedy loudest-note-wins on overlap; a proper melody line would track register
            kept = []
            for s, e, p, a in win:
                if kept and s < kept[-1][1] and a <= kept[-1][3]:
                    continue
                if kept and s < kept[-1][1]:
                    kept[-1] = (kept[-1][0], s, kept[-1][2], kept[-1][3])
                kept.append((s, e, p, a))
            win = kept
        notes = [(p, min(e, t) - max(s, lo), a) for s, e, p, a in win]
        out.write(f"{path}\t{t:.1f}\t{quantise(notes)}\n")
        t += HOP

for p in sys.argv[1:]:
    main(p)
