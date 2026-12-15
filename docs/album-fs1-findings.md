# Findings: Comhaltas Foinn Seisiún 1 (`audio/albums/foinn-seisiun-1*`, `truth-fs1.csv`)

115 session standards, one tune per ~60 s track, concatenated into one continuous file with no gaps
(`audio/albums/foinn-seisiun-1-continuous.mp3`, 2 h 21 min). Boundaries are exact (cumulative track
durations), so every tune gets per-tune metrics and every boundary is a tune-change measurement.

## Result (window 20 s, hop 2 s, confirm 3, min-score 0.15, auto tuner)

- **113/115 tunes reach top-1** (never: Ballydesmond No. 3, Kerry Reel; both have uncertain index IDs).
  112 announced (Armagh Polka reaches top-1 but never clears confirmation).
- Stability inside a tune: 83% raw, 79% announced.
- **22 false announcements** in 2 h 21 min (one per ~6.5 min).
- Tune change: raw top-1 **median 9.2 s** after the boundary (p90 12.2 s); announced **median 13.5 s** (p90 18.5 s).
  Slower than the three-tune set (1–2 s / 4–5 s): here the outgoing tune is well matched and keeps scoring
  until it slides out of the 20 s window. A score-collapse trigger (shrink the window when the current
  winner's score halves) is the untested lever; this album is the place to measure it.
- Query 262 ms/hop on this box.

## Evidence rule (margin 0.06, tonality 0.15, 40 notes) + 16 s expiry + onset cut

False announcements 22 → 4; announced 112 → 110 (Pay the Reckoning blocked by near-duplicate settings splitting the lead, see bead d4o); announced median 13.5 → 14.9 s. Session album: false 15 → 6, announced 26 → 25. Pure chatter: 0 announcements.

## Collapse trigger (tried, removed)

Cut the window to 4 s when the top score falls below 0.7× its best over the previous two hops, full window only: raw change median 9.2 → 8.2 s (p90 12.2 → 11.3), announced 13.5 → 12.3 s (p90 18.5 → 16.4), stability 83 → 85%, false 22 → 23. Ratio 0.5 never fires; without the full-window guard it misfires during refill (clean set announced 5 → 11 s).

## Mapping lessons

The detector corrected five of my tune-ID mappings by naming the tune steadily under another alias:
Ships in Full Sail = 261, Joe Cooley's Jig = 414 (Seamus Cooley's), Leitrim Jig = 467 (Leitrim Fancy),
Tom Billy's = 1283 (Tom Billy's Favourite / Flowers of Spring), Armagh Polka ≈ 4824 (John Brosnan's, unverified).
When a tune is "never found" but one name is announced for its whole duration, check the alias list first.

## Lowest-stability tunes (< 50%)

Maids of Ardath 38%, Britches Full of Stitches 43%, Sonny's Mazurka 41%, Sackow's Jig 46%: polkas, a
mazurka and a jig with several close variants in the index.

## Commands

```bash
./target/release/tunestream eval truth-fs1.csv     # ~45 min
```
Segments for a single tune: cut with `ffmpeg -ss <start> -t <len> -c copy` from the continuous file.
