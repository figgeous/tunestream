# AGENTS.md — tunestream

Live Irish-tune detection from a phone mic in a pub session. A PC harness proves every change against ground-truth recordings before it goes near the app.

## The Session's data never goes through an LLM

Condition set by Jeremy Keith (thesession.org) on 14 Dec 2026, and in the data's licence (github.com/adactio/TheSession-data, LICENSE.md): none of The Session's data may be passed through a large language model. AI agents working here therefore:

- never read, print, grep or summarise the contents of `folkfriend-non-user-data.json`, `android/app/src/main/assets/next-tunes.json`, `core/dupes.json`, `docs/dupes-pairs.csv` or anything built from them (exclude them from repo-wide searches: `git grep … -- . ':!*.json' ':!docs/dupes-pairs.csv'`);
- run evals and builds with the per-tune output sent to a file for Thomas, and read only the summary line with the counts;
- do not read truth files, results files or label sheets, which hold tune names and ids from the index; scripts may process them.

Code that handles the data is fine to read and change. When in doubt, ask Thomas instead of looking.

## Layout

| Path | What |
|---|---|
| `core/` | `tunestream-core`: the detector (rolling window, FolkFriend decode + match, transposition shifts, announcer) and its JNI surface (`core/src/jni.rs`). Shared by the CLI and the app. |
| `cli/` | `tunestream`: streams an audio file through the detector, `eval` scores it against `truth.csv`, `--noise/--snr` mixes in background noise. |
| `android/` | Kotlin/Compose app. `ListenService` (foreground, `AudioRecord` 48 kHz mono float) feeds the core; `MainActivity` shows the announced tune, aliases, top-3, shift and timings. |
| `web/` | Cloudflare Worker + D1 serving shared tune lists at `https://tunestream.tunestream-web.workers.dev`: `POST /api/shares` (a session's list, ≤ 100 KB, ≤ 400 tunes, each `{t, name, tune_id?, key?, tempo?, dance?}`) → `{url, token}`, `PUT /api/shares/<id>` with the token replaces the list, `GET /s/<id>` HTML page (letter pills per tune type and a "Session analysis" `<details>`: headline numbers, tunes and tempo by type, keys pie, tunes per half hour, tempo over the evening per type with ≥ 5 tunes; all CSS/inline SVG, no chart library), `DELETE /api/shares/<id>`, `/privacy`. One table (`schema.sql`), no accounts, no audio. `npm test` (node:test) for validation/rendering/analysis; `npm run dev` runs it locally with a local D1 (`npx wrangler d1 execute tunestream --local --file schema.sql` first). The app's `Share.SERVER` must match the deployed host. Also serves labelling sheets (`src/label.js`, table `label_sheets`): `/label/<LABEL_KEY>` lists one sheet per recording, pre-filled by `scripts/label-sheets.py` from `scripts/run-unlabelled.sh` results; a listener marks each announcement right or wrong and adds missed tunes. The link with the key is in `~/.tunestream/label-url`. |
| `vendor/folkfriend` | Frozen vendored copy of FolkFriend (GPL-3, upstream `github.com/TomWyllie/folkfriend`), taken from our fork's `parallel-nw` branch at `f26a973`: rayon-parallel Needleman-Wunsch, CLI deps feature-gated so the lib cross-compiles. No longer a submodule; edit it in place. |
| `truth.csv`, `truth-kc.csv`, `truth-fs1.csv`, `truth-doolin.csv` | Ground truth: `file,start_sec,tune_ids,name`; `tune_ids` are thesession.org tune IDs, `|`-separated when the index has duplicates. `start_sec` of `?` means boundaries unknown: that file is scored in set mode (coverage, order, unexpected announcements). |
| `audio/` | Git-ignored recordings (see `audio/noise/SOURCES.txt`). `scripts/import-recordings.py <zip> audio/<dir>` imports a dump under ASCII names and records original name + sha256 in `MANIFEST.csv`, skipping recordings already there. |

Issue tracking is **beads** (`bd ready`, `bd show <id>`); see the open beads before starting.

## Commands

Everything runs inside `nix-shell` (cargo, ffmpeg, Android SDK/NDK, JDK, Gradle, cargo-ndk, rustup targets; first entry downloads a lot). `direnv allow` is done, so an interactive shell in this directory already has it.

```bash
cargo build --release                      # PC: cli + core
./target/release/tunestream audio/x.mp3    # live view, real-time pace (--speed 0 = as fast as possible)
./target/release/tunestream eval truth.csv # the regression test, ~6 min for 7 tunes
./target/release/tunestream eval truth.csv --noise audio/pub.mp3 --snr 0
cargo test --release -p tunestream-core
android/sync-native.sh                     # cargo ndk for arm64 + x86_64, stages .so and the tune index
cd android && gradle --no-daemon -q assembleDebug   # APK in app/build/outputs/apk/debug/
cd android && gradle --no-daemon -q recordRoborazziDebug --tests app.tunestream.ScreenshotTest   # UI screenshots -> android/app/screenshots/
android/release.sh                         # signed AAB for Play (see Shipping a build)
scripts/build-next-tunes.py                # rebuilds android/app/src/main/assets/next-tunes.json from thesession sets
```

The UI is a stateless composable (`Ui.kt`); `ScreenshotTest.kt` renders it in fixed states to PNG under Robolectric, so UI changes are reviewed from the PNGs without a device.

History is one card per session: a day splits where more than three hours pass between tunes (`historyDays`), and split cards are labelled with the session start time ("Today, 14:20"). History rows carry a 3 dp colour stripe per thesession dance type (`danceStyle` in `Ui.kt`: reel green, jig blue, hornpipe amber…), and the expanded row shows the same colour as a letter pill plus the type name. The type is stored on `HistoryEntry.dance` from the announced candidate, so entries from before it was stored have no stripe.

Play release details: `release.sh` runs `bundleRelease`, or `publishBundle` (gradle-play-publisher, internal track) once `~/.tunestream/play-service-account.json` exists. Play App Signing holds the release key; without the local keystore the release build is unsigned. R8 is off. Privacy policy: `/privacy` on the share worker. The app targets API 36 (Play's minimum for new uploads); `shell.nix` pins platform and build-tools 36.

Sharing: each History session card has a share icon; the app POSTs the session (with each tune's dance type) to `web/` and shares just the link (`shareText`), falling back to the plain-text list with thesession links, headed by a line saying the upload failed, when it does (15 s timeout, no retry). The app keeps `{id, token}` per session (SharedPreferences `shares`, keyed by the session's first tune time) and re-shares with `PUT`, so one session keeps one link that shows tunes added since; a 404 (page deleted) falls back to a new `POST`. The delete endpoint exists but has no UI.

`next-tunes.json` (committed, ~1 MB) maps a tune ID to the five tunes most often played directly after it in thesession.org member sets, with counts; the app shows one, weighted-random per announcement, as "Often followed by". Built from `csv/sets.csv` in github.com/adactio/TheSession-data (ODbL for the database, plus a contents licence that prohibits LLM use: agents must not read the contents of the bundled data files; see its LICENSE.md); 88% of truth-file tunes have an entry.

The tune index (35 MB JSON, thesession.org via FolkFriend) downloads once to `~/.folkfriend/`.

## Shipping a build

Nothing is attached to this machine; builds reach the user through two routes. Run Gradle from `android/` as `direnv exec .. bash -c 'gradle --no-daemon -q <task>'` when not already in the nix shell (`cargo`, `gradle`, `keytool` are only there).

**Sideload (quick tester builds, `tNN.apk`).** `android/sync-native.sh` once per core change, then `gradle --no-daemon -q assembleDebug`. Copy `app/build/outputs/apk/debug/app-debug.apk` to `tNN.apk` in the same directory, **a new number per build** (the phone browser caches by URL; last used: see `ls app/build/outputs/apk/debug/`). The directory is served over Tailscale by `python3 -m http.server 4000 --bind 100.103.234.21` run from it (a background task; it dies on reboot, restart it and check with `ss -ltn | grep :4000`), so the phone opens `http://100.103.234.21:4000/tNN.apk`. The user also wants a zip in the Downloads folder of their laptop `omarchy` (ssh host): `python3 -m zipfile -c ~/tunestream-tNN.zip <apk>` then `scp ~/tunestream-tNN.zip omarchy:Downloads/` (`zip` is not installed). `omarchy` is often off Tailscale; use `timeout 30 scp -o ConnectTimeout=10 …`, and if it fails say so and leave the file in `~` to copy later (`tailscale status | grep omarchy` shows when it was last seen). The on-screen version shows the git hash. The emulator needs the user in the `kvm` group.

**Play internal track (`0.1 (N)`).** `android/release.sh` (any shell; it re-enters nix itself) syncs native and builds the signed AAB; commit first, since `versionCode` is the git commit count and Play rejects a number it has seen. Until a service-account JSON exists the user uploads by hand: copy `app/build/outputs/bundle/release/app-release.aab` to `omarchy:Downloads/tunestream-release-N.aab` and give them the release name `0.1 (N)` plus release notes in `<en-GB>…</en-GB>` form, a few bullets of what changed for testers. Play Console warns about missing native debug symbols and a deobfuscation file on every upload; both are harmless (bead `tunestream-iax`). Package name is `app.tunestream.android` (`app.tunestream` is burnt: a deleted Play app keeps its name forever). Testers join once via the internal-testing opt-in link, then get updates from Play; anyone with a sideloaded APK must uninstall it first (different key). Keystore: `~/.tunestream/upload.jks`, password in `~/.gradle/gradle.properties` (`TUNESTREAM_KEYSTORE*`), never in the repo.

**Worker.** `cd web && npm test && npm run deploy` (wrangler is logged in on this machine; the login callback had to be relayed from the user's browser with `curl` to `localhost:8976` because it targets localhost). Check what the server has seen with `npx wrangler d1 execute tunestream --remote --command "SELECT id, datetime(created/1000,'unixepoch') c, deleted, length(json) FROM shares ORDER BY created DESC LIMIT 10"`; request counts per hour come from the Cloudflare GraphQL API (`workersInvocationsAdaptive`, account `ff9c4144c1af1d0489b88fb666e4697a`, bearer token from `~/.config/.wrangler/config/default.toml`), and rejected uploads are logged (Workers Logs are on) with method, path, status and reason.

**Tests.** `gradle --no-daemon -q testDebugUnitTest` (Robolectric, pinned to SDK 35 in `app/src/test/resources/robolectric.properties` because Robolectric 4.14 doesn't know 36); re-record screenshots with `gradle --no-daemon -q recordRoborazziDebug --tests app.tunestream.ScreenshotTest`, a plain test run doesn't write the PNGs. Look at the PNGs (`android/app/screenshots/`) before shipping a UI change.

## How the detector works

Audio → FolkFriend decodes a note string (absolute MIDI pitches, 20 s rolling window, 2 s hop) → the string is matched against every index setting (quad-gram prefilter, then NW alignment) → best tune per hop. On top of that, ours:

- **High-pass** (500 Hz, two cascaded Butterworth sections, `highpass_hz` / `--highpass`, 0 = off) on everything that enters the detector. Bouzouki and guitar chop sit below the melody and pull the pitch tracker into the bass for 10–20 s at a time; the melody survives through its harmonics (the decoder autocorrelates), so even the octave-low banjo recordings lose nothing. Doolin pub trio 79% → 93% correct hops, laptop→phone Copperplate 27% → 90%, Foinn Seisiún 84% → 87% stable.
- **Tempo** (`core/src/tempo.rs`): spectral-flux onset envelope (2048-pt FFT, 512 hop, ~94 fps) over the last 12 s, autocorrelated once per hop with a log-normal prior around 115 BPM, parabolic peak interpolation, then folded into the top candidate's tune-type range (reel 95–130, jig 100–140, hornpipe 60–100, polka 115–155, slide 125–165): octaves unconditionally, and 4/3, 3/4, 3/2, 2/3 only when the envelope has its own peak at the folded lag (a reel's three-quaver figures put a peak at 4/3 of the pulse, which read Cooley's as 155 one hop in four); of equal candidates the previous hop's reading is kept. Costs ~0.2 ms per hop against ~200–500 ms of matching. Truth set: irish_tune reels 106–108 (librosa 108), guitar reels 113–114 (librosa 112). Readings taken while a wrong tune type is on top fold wrongly (a hornpipe candidate keeps 57 for a 113 reel), which is why the app shows tempo only for announced tunes, rounded to 5, and stores the median per history entry.
- **Transposition**: the contour is matched at shifts `0, +12, −1, +1, +11, +13` (octave × semitone) and the best wins; after 3 consistent wins the shift locks (plus 0) and all six are re-probed every 5th hop. Needed because tenor banjo plays an octave below the index and recordings can be a semitone off; FolkFriend matches absolute pitch.
- **Tuning**: each hop estimates how far the recording is from A440 (circular mean of spectral-peak deviations) and compensates by declaring a different sample rate to the decoder; estimates a semitone apart are treated as equal. Session recordings a quarter-tone off went from 8/35 to 25/35 found.
- **Evidence rule**: a hop counts as evidence of a tune only if the top score ≥ 0.15, leads second place by ≥ 0.06, the window's tonality (tuner peak agreement) ≥ 0.15 and the contour has ≥ 40 notes. Pure chatter fails this (tonality ≤ 0.21, score gaps ~0.03), so silence and noise announce nothing.
- **Announcer**: a tune is shown after 3 evidence hops in a row name it, stays until another tune does the same, and clears after 16 s without any evidence hop (a tune's end clears the display in under 30 s). Hops are weighted: a hop scoring ≥ 0.35 counts 1.5 (a strong tune is announced after two hops, Foinn Seisiún changes 15.2 → 13.0 s), and while a tune is announced a challenger below 0.25 counts 0.5 (a weak run near the floor needs six hops to displace it). `--strong-score` / `--weak-score`. `Hop.stale_hops` counts hops in a row the announced tune has not been top-1, an evidence hop for another tune weighing 1 and a hop that fails the evidence gates (a sparse contour in a slow passage) 0.5, so two weak hops alone no longer fade the name mid-tune (Mountain Dew's slow opening did); the app dims the name at 2 and shows the pending candidate under it ("Changing"), so on Foinn Seisiún the display stops asserting the old tune 10.7 s after a change (9.0 s when every off-top hop counted 1, 12.0 s when only evidence hops counted) (eval's `dim` column) while the new one is announced at 13.0 s.
- **Duplicate tunes**: thesession has the same melody under several IDs (The Ballintore Fancy is 1437, 8690 and 6764); two of them in the top-3 fail the margin gate and the name flips between them. `core/dupes.json` maps 257 extra IDs onto 244 canonical ones; candidates are canonicalised and de-duplicated before the top-3 is taken, and `eval` canonicalises truth IDs the same way. Built offline by `tunestream dupes --min-score 0.5 > docs/dupes-pairs.csv` (queries the first 200 contour chars of one setting per tune against the index, ~80 min) and `python3 dupes.py docs/dupes-pairs.csv` (threshold 0.9, union-find, lowest ID is canonical). Stored contours encode rhythm, so a reel and a slide setting of the same melody score ~0.5–0.8 against each other even though the live detector alternates between them; such groups go in `MANUAL` in `dupes.py`. Regression sets: unchanged except one more wrong announcement on Foinn Seisiún (Britches Full of Stitches, a reordering effect, not a bad merge).
- **Onset cut**: when the last 4 s turn tonal after ≥ 2 quiet hops, the noise-filled window is dropped to those 4 s and the shift lock reset, so a tune starting after a pause is matched on its own audio.
- Hops with fewer notes than 60 × (window fill) are not matched at all (short contours inflate scores).
- Scores are NW alignment normalised to ~0–1, not probabilities.

## Numbers to beat

`eval truth-fs1.csv` (Comhaltas Foinn Seisiún 1, 115 single tunes concatenated, exact boundaries, ~45 min): **113/115 reach top-1, 112 announced, 87% stable raw / 80% announced, 2 false announcements, tune change median 8.3 s raw / 13.0 s announced**. Details in [`docs/album-fs1-findings.md`](docs/album-fs1-findings.md). This is the primary regression set for recognition and change speed.

`eval truth-kc.csv` (13-track flute/banjo session album, set mode, ~25 min): **26/35 tunes announced, 5 unexpected** (jittery near the floor: ±1 tune and ±3 unexpected between runs that differ only in the tuner's reading).

`eval truth-doolin.csv` (`audio/doolin_session.mp3`, Casey Driessen's "Pub Session" with Blackie O'Connell & Cyril O'Donoghue, youtube.com/watch?v=fQ5QTUblKlM, fetch with yt-dlp: pipes + fiddle + bouzouki in McGann's, Doolin, with pub chatter; set mode, ~10 min): **4/6 announced, 1 false**. The two misses are the intro excerpts under narration (Frieze Britches, Miller's Maggot); the false one is a 26 s "Prayer of Long Resolve" over that same narrated intro, which the two-hop strong rule lets through (it scores 0.42–0.48 there). Per-hop: Musical Priest 136–284 s, Toss the Feathers 286–392 s, Lucy Campbell's 394–582 s, Red Haired Boy 586 s–end; 94% of hops inside those announce the right tune. Before the high-pass it was 79% with a 70 s false announcement over the intro and a second one mid-Lucy Campbell's. Details and per-track notes in [`docs/album-kc-findings.md`](docs/album-kc-findings.md). File names there are not reliable ground truth.

`eval truth-md.csv` (`audio/yt/mountain_dew_set.webm`, youtube.com/watch?v=O9a8pVGa1Mo fetched with yt-dlp: Mountain Dew (slow start, accelerating) → Cooley's → The Wise Maid, boundaries from the uploader): **3/3 announced, 89% announced stable, 0 wrong, no mid-tune fade; bpm Cooley's 116 (115–117), Wise Maid 114 (114–120)**. Before the 4/3 fold Cooley's read 115–155.

`eval truth.csv` (window 20 s, hop 2 s, ~6 min):

Clean three-tune set: 89–94% stable announced (92–100% raw), announced within 6–10 s, 0 false; whole file 83% announced stable. Guitar/banjo video (semitone sharp, octave low): 67–80% via shift +11. Laptop-speaker→phone capture of the same video: 53–80% raw (was 27–29% before the high-pass), and that source is still **not the target**. Pub noise mixed in at 0 dB SNR costs almost nothing; −5 dB is the cliff. Per-hop query ≈ 500 ms on this box, ~200 ms on the test phone.

Negative tests (must announce nothing): `tunestream audio/pub.mp3 --speed 0` and `audio/noise/cafe_capucins.mp3`; sequence test `audio/silence_tune_silence.mp3` (noise 0–40 s, Sandymount 40–100 s, noise after): expect an announcement by ~62 s and a clear by ~126 s.

## Things tried and dropped (don't retry without new evidence)

- Shrinking FolkFriend's NW shortlist (2000 → 500): halves time, stability 95 → 77%.
- High-pass at 350 Hz vs 500 Hz: 500 wins slightly everywhere (Doolin 90 → 93%, Foinn Seisiún announced-never 5 → 3); 250–300 Hz is worse than either. An earlier attempt found no gain, but that was before any recording with a chordal rhythm instrument was in the set.
- Shift −12 (fiddle an octave above the index): no change on Doolin; the mixed-register hops are harmonics, not a transposed instrument, and the high-pass fixed them.
- Octave folding (pitch-class matching): lost both phone tunes, 9 false announcements.
- Hop 1 s vs 2 s: no accuracy difference; 2 s is the default.
- Holding the announced tune while it stays in the top-3 within 0.1 of the leader (so duplicate or part-sharing tunes don't count against it): on Foinn Seisiún it delayed a dozen tune changes by one hop (13.0 → 13.3 s, dim 10.7 → 11.2 s) and added a wrong announcement, with no gain anywhere; the duplicate map does the job without that cost.
- Window 30/40 s (a tester's idea: a 20 s window can sit inside one repeated part and match another tune's): on Foinn Seisiún the wrong tune is on top for 1.7% of hops after first recognition at 20 s, 1.5% at 30 s, 1.1% at 40 s, while the announcement after a change slows 13.0 → 16.0 → 18.9 s and wrong announcements stay at 2–3. Too little to gain for a two-stage window (20 s to find, longer to hold); revisit only with a recording where a part-mixup flips the announced tune.
- Window 12/15 s: no faster at tune changes, more false announcements. Score-collapse trigger (cut the window when the top score drops to 0.7× its recent best): ~1 s faster changes on Foinn Seisiún, but needs a full-window guard and two constants; removed as not worth it.

## Gotchas

- `Cargo.lock` is FolkFriend's old lockfile with a few crates bumped; a fresh `cargo update` will likely break the build (old `indicatif`/`console`, `wasm-bindgen`).
- `gradle` here is the nix one (no wrapper); AGP is pinned to build-tools 36.0.0 because the nix SDK is read-only. Changing SDK versions means editing `shell.nix` and `build.gradle.kts` together.
- Several agent sessions may work in this checkout at once; `git status` before committing and commit only your own hunks, or leave it to whoever owns the rest.
- `eval` prints "wrong announcements" excluding the previous tune lingering after a boundary (that is hysteresis lag, by design).
