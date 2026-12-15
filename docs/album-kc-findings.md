# Findings: Kevin Crawford & Paraic Mac Donnchadha session album (`audio/kc`, `truth-kc.csv`)

13 tracks, 35 tunes (flute + tenor banjo), tune names from the file names, boundaries unknown
(`?` in `truth-kc.csv`, scored in set mode: coverage / order / unexpected announcements).

## Result (window 20 s, hop 2 s, confirm 3, min-score 0.15, auto tuner)

26/35 tunes announced, all in order, 15 unexpected announcements.
Before the tuning compensation it was 8/35: the recordings sit about a quarter-tone off A440
(spectral peaks cluster at ±45–50 cents), so every note snapped to a random neighbour semitone.

## Per track

| Track | Found | Never | Unexpected (time) |
|---|---|---|---|
| 01 | Jim Donoghue's | | |
| 02 | MW No 2, Musical Priest, Sweeney's Buttermilk | Martin Wynne's No 1 | Follies Sean Nós 284 s |
| 03 | Aughacashel (file says "The Sligo"), MW No 3 | Ivy Leaf | Back Stitch 198 s |
| 04 | all three | | Yn Bollan Bane 40 s, Stoney Steps 140 s, Cooley's 314 s, Little One 432 s |
| 05 | Limestone Rock, Humours of Loughrea, Paddy Mill's | Coleman's Cross | Illusionary World 172 s |
| 06 | Tuttle's | Jolly Tinker | |
| 07 | John Watt Henry's, Handsome Sally, Boys of Portaferry | | |
| 08 | Noon Lasses, Crib of Perches | | Britches 72 s and 144 s, Heather Breeze 216 s |
| 09 | all three | | Morning Dew 178 s, Mannin Veg Veen 202 s |
| 10 | none | all three | Turnpike Gate 208 s |
| 11 | The Galway | | |
| 12 | Old Road to Garry | Farewell to Milltown, Crosses of Annagh | Undershamphered Fipple 14 s, Down the Broom 92 s |
| 14 | all three | | |

## Interpretation

- File names are not ground truth. "The Sligo" on 03 is almost certainly The Aughacashel
  (alias "Kevin Crawford's", held at 0.45 for the whole track); "John Henry's" on 07 is
  John Watt Henry's [2209]. Unchecked candidates: Back Stitch for Ivy Leaf (03), Down the Broom
  for Farewell to Milltown (12), Turnpike Gate / Killanin's Fancy for Castle Kelly (10).
- Track 10 never settles: the tuner wobbles between −40 and −50 c and the shift flails; the
  expected tunes top out at 0.19. Known weak case, not tuned for.
- The unexpected announcements on 04 and 08 are short-lived, near the 0.15 floor, at or
  inside tune boundaries. Likely fix: require the winner to lead the runner-up by a margin
  (untested).
- Runs near the floor are jittery: track 12 swung 3/3 ↔ 1/3 between two runs that differed
  only in the tuner's ±4 c reading.

## Commands

```bash
./target/release/tunestream eval truth-kc.csv            # ~25 min
./target/release/tunestream "audio/kc/04 - "* --speed 0  # live view of one track
```
