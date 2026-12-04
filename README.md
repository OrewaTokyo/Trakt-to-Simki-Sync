# Trakt-to-Simki-Sync (Android)

Personal Android app: copies your **Trakt watch history to Simkl**, keeping the
original date and time of every watch. Open the app, tap **Sync**.

No extra libraries: plain Kotlin + the Android SDK. Android 7.0+.

## The app

Four tabs along the bottom:
- **Sync**: connection chips, a status card with the big *Preview* / *Sync now* buttons (and *Stop* while running), and three stat tiles.
- **Log**: the activity log of the current or last run, with Copy and Share.
- **Tools**: Verify, unmatched titles, sync memory (re-read / forget), backup and restore, diagnostics.
- **Settings**: accounts and API keys, sync options, the Discord report, and an About card.

## Build the APK

1. Put `.github/workflows/build-apk.yml` in the repo (add it through the GitHub web page).
2. Actions tab -> **Build APK** -> *Run workflow*.
3. Download `TraktSimklSync-apk` from the run's Artifacts, unzip, install the APK.

Optional signing (a signed build can update over the previous install). Add these
repository secrets: `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`.
Without them the workflow builds a debug-signed APK, which installs fine.
A debug-signed and a release-signed build can't update each other - uninstall first when switching.

## One-time setup

1. **Trakt app** - https://developer.trakt.tv/apps
   - Copy the *Client ID*. New Trakt apps have **no Client Secret**, and this app doesn't need one
     (leave that field empty; older apps that still have one can paste it).
   - Sign-in uses Trakt's device code, so the app's redirect URI isn't used for it. If Trakt asks you to
     enter one, put the same value in the app's *Trakt redirect URI* box; it is only used to renew the login.
2. **Simkl app** - https://simkl.com/settings/developer/
   - OAuth 2.0 (AUTH V2) type. Copy the *Client ID*.
3. In the app, paste the Trakt and Simkl Client IDs and tap **Save keys**.
4. Tap **Connect Trakt** and **Connect Simkl**. Each shows a code: tap **Open link**,
   sign in, approve, come back. You only do this once.
5. Leave **Preview only** ticked and tap the button first. It lists what would be sent
   and changes nothing. Untick it and tap **Sync now** when it looks right.

## Read-only on Trakt

The app never writes to your Trakt account. Every network request passes one check
(`Guard` in `Net.kt`) before it is sent:

- `api.trakt.tv`: only reads: `GET /sync/history`, `/sync/last_activities`, `/users/settings`, `/users/me/watched/movies` and
  `/users/me/watched/shows`. Anything else is blocked.
- `auth.trakt.tv`: only the sign-in calls (device code, device token, renew login).
- Simkl, and your own Discord webhook (`POST /api/webhooks/...` only), are the only other places it may talk to.
- Any other Trakt address, any non-https address and any unknown host is blocked.

The sync log ends with a line like "Trakt: 3 read request(s), 0 changes made".
Trakt can't limit a login to read-only on its side, so this protection is in the app's code.
Disconnecting only forgets the login on your phone; to cut the app off completely, remove it
in your Trakt account's connected apps.

## How it behaves

- **Sync cache:** the first sync reads your whole Trakt history and remembers how far it got.
  Every later sync first asks Trakt one small question (`/sync/last_activities`: anything new?). If not,
  it stops there. If yes, it reads only the plays since the last sync, not the whole list again.
  About once a week, when something changed, it also does a full read to catch plays added on Trakt with an old date.
  *Settings > Re-read full Trakt history* forces a full read. If Trakt reports a change but no newer
  plays, the app checks the full list once, so back-dated plays are not missed.
- Sends the exact Trakt `watched_at` (UTC, to the second) for every movie and episode.
- Simkl ignores plays that are **already marked watched**, so existing dates on Simkl
  are not overwritten. Only new plays get the Trakt timestamp.
- Only adds. Deleting something on Trakt does not delete it on Simkl.
- Rewatches: only the first play of a title is sent.
- Anime: shows are sent with Simkl's `use_tvdb_anime_seasons` flag (checkbox in the app).
  Untick it if anime episodes land on the wrong numbers.
- Titles Simkl can't match are listed in the log and retried on the next sync.
- Keep the app open until the log says Done. If interrupted, the next sync carries on.

## Features

- **Stop button and background sync.** A real sync runs as a foreground service with a progress notification
  and a Stop button, so it keeps going if you leave the app or the screen turns off.
- **Auto-sync about once a day** (Settings), on Wi-Fi only by default (untick to allow mobile data). Retries soon if there was no internet. Runs only after your first full sync. It makes one cheap Trakt check
  and only contacts Simkl when Trakt has new plays. It posts a notification only when something was added or it failed.
- **Discord report.** Paste a webhook URL in Settings and every sync (manual or auto, including failures) posts a short
  embed: what was added, plays read, requests used, Simkl requests left, and titles Simkl couldn't match.
  Mentions are disabled. "Send test" checks the webhook. Untick "Also report when nothing is new" to skip empty syncs.
- **Unmatched titles** list (Settings) with Copy / Share, and **Copy log / Share log** buttons under the log.
  The log of the last sync is kept, so it is still there after Android closes the app.
- **Encrypted storage.** Login tokens, the Trakt client secret and the webhook URL are encrypted with the Android Keystore.
- **Account-switch safety.** If you connect a different Trakt or Simkl account, the sync memory is reset automatically.

- **Unmatched-title retry.** When Simkl lists a title in `not_found`, the app re-sends just that title in other forms the
  Simkl docs describe, one step at a time, and stops at the first one that works: (1) every episode also carries Trakt's
  TVDB episode id (Simkl: episode-level `ids.tvdb` takes precedence over season/number), (2) the other season numbering
  (`use_tvdb_anime_seasons` flipped), (3) without specials / season 0 (Simkl does not map them), (4) movies re-sent as an
  anime title. The form that worked is remembered and used first from then on. The log shows a `not_found sample` line
  with Simkl's raw answer, so a stubborn title can be diagnosed. It never searches Simkl title by title: the docs say to
  send ids plus title and year in the write itself. Turn it off in Settings if episodes ever land wrong.
- **Better reports.** The Discord report lists the titles sent (with episode counts) and the shows fixed by the retry.
  The preview lists every title that would be sent, with the watch-date range.
- **Verify (Trakt vs Simkl).** Settings > Tools. Reads your Trakt watched movies and shows (2 read-only requests) and checks
  each title on Simkl (100 per request). Shows complete / partly watched / missing, the biggest gaps, and missing movies.
  The last result is kept and can be shared; it is also sent to Discord.
- **Backup / restore.** Settings > Tools. Saves the sync memory (what was sent, unmatched titles, cache markers, options) to a
  .json file you choose. No tokens, secrets or webhook. Restoring warns if it belongs to different accounts.
- **Diagnostics.** Settings > Diagnostics. The app keeps `diagnostics.log` (events, every request's timing, errors, crashes,
  why Android closed the app, background job starts/stops) and `perf.csv` (one row per run: durations, request counts,
  memory, network, battery state). After a few days tap *Save diagnostics file* (one .zip) and send it for analysis.
  It contains no tokens, keys or webhook, but it does list the titles Simkl couldn't match.

- **Doctor** (Tools). Checks internet, API keys, both logins (2 small requests), notification permission, battery limits,
  the daily job, sync memory, open gaps and recent crashes, and gives a one-tap fix for each problem.
- **Fix gaps** (Tools). After Verify finds missing episodes or movies, one tap re-sends exactly those titles
  (reads the full Trakt history once, then sends only them). Run Verify again afterwards.
- **Widget, tile and shortcuts.** A home-screen widget (last sync + Sync now / Stop), a Quick Settings tile
  (add it from the tile editor: tap to sync, tap again to stop), and long-press shortcuts on the app icon (Sync now, Preview).
- **Automated tests.** The build runs unit tests first (date handling, batching, matching, the retry forms, the read-only Trakt guard, webhook and
  backup checks) and prints a short summary in the "Test results" step. A failing test does not block the APK.

## API usage (follows the official Trakt and Simkl guidance)

- **Trakt:** reads are gated by `/sync/last_activities` and then limited with `start_at`. Pagination
  follows the response headers, `Retry-After` is honoured, and pages are paced. Trakt allows about
  1000 reads per 5 minutes; a normal sync uses 1 to 3.
- **Simkl:** writes are batched (300 plays per request) and sent at most 1 per second, which is Simkl's
  write limit. Free accounts get 500 requests a day (PRO 1000, VIP 10000), shared with other apps
  connected to the same account. The app reads `X-RateLimit-Remaining`, shows it in the log, and stops
  cleanly before the quota runs out. A short burst limit is retried after about a second; the daily
  limit is never retried: it stops and tells you.
- Plays Simkl can't match are remembered and **not re-sent on every sync**. *Settings > Retry unmatched
  plays* tries them again.
- The app never polls in the background. It only talks to the services when you tap the button.
- The sync log ends with the number of requests made.

## Privacy

Keys, login tokens, the webhook and sync state stay in the app's private storage on your phone
(secrets encrypted, no cloud backup). **Do not put your Trakt/Simkl keys in GitHub secrets or in the code:**
this repo is public and the APK artifact can be downloaded by anyone.
