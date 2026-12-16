# Play Console answers for production

Store listing text lives in `android/app/src/main/play/` (gradle-play-publisher layout: `gradle publishListing` uploads it once `~/.tunestream/play-service-account.json` exists; until then paste it in). Screenshots are not in the repo.

When the share server moves to its own domain, change `contact-website.txt`, the privacy policy URL below and `Share.SERVER` together.

## App content

| Form | Answer |
|------|--------|
| Privacy policy | https://tunestream.tunestream-web.workers.dev/privacy |
| App access | All functionality is available without special access (no login). |
| Ads | No ads. |
| Content rating | Questionnaire category "Utility, productivity, communication or other". No violence, sexuality, language, drugs or gambling. Users can share content (a tune list published at a link) but cannot interact or chat; no location is shared with other users. Expected result: Everyone / PEGI 3. |
| Target audience | 18 and over is simplest (avoids the Families policy). The app is not aimed at children. |
| News app | No. |
| Government app | No. |
| Financial features | None. |
| Health | None. |
| Source code (GPL) | The full description links https://github.com/figgeous/tunestream. |

## Data safety

Audio never leaves the phone, so it is **not** collected. Play's own crash reports and vitals are not the app's collection. If Sentry is added (tunestream-why.7), add "Crash logs" and "Diagnostics", collected, not shared, App functionality and Analytics.

Does the app collect or share any of the required user data types? **Yes.**
Is all of the user data collected by your app encrypted in transit? **Yes** (HTTPS only, to this server and to thesession.org).
Do you provide a way for users to request that their data is deleted? **Yes**: Remove the shared link in the app, the Report link on a shared page, or email (privacy page).

| Data type | Collected | Shared | Ephemeral | Required | Purpose |
|-----------|-----------|--------|-----------|----------|---------|
| Location → Approximate location | Yes | No (sent to thesession.org only when the user taps for nearby sessions: a user-initiated transfer, exempt from "shared") | Yes, not stored | Optional | App functionality |
| App activity → Other user-generated content (the shared tune list: tune names, times, keys, tempos, the chosen session) | Yes | No (published at the user's request) | No, stored until removed | Optional | App functionality |

Not collected: name, email, user IDs, contacts, photos, audio files, voice recordings, files, calendar, messages, web history, installed apps, device IDs, health, financial info.

The server keeps a hashed count of writes per network per day for abuse prevention (privacy page). An IP address is not a Data safety data type; it is disclosed in the privacy policy.

## Permissions declarations

- Microphone, foreground service type `microphone`: the app identifies tunes from live audio while the user has started listening, including with the screen off. Play asks for a short video of the feature in use for the foreground-service declaration.
- Approximate location: optional, only to list nearby sessions from thesession.org when sharing.
