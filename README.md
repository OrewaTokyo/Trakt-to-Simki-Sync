# Trakt-to-Simki-Sync (Android)

Personal Android app: copies your **Trakt watch history to Simkl** (one or **several Simkl accounts at once**), keeping the
original date and time of every watch. Open the app, tap **Sync**.

It can also **back up your AniList, MyAnimeList and Trakt data** into one zip file that you save to Google Drive (or anywhere) with Android's file picker (see *Anime backup* below).

No extra libraries: plain Kotlin + the Android SDK. Android 7.0+.

## The app

Five tabs along the bottom (with icons):
- **Sync**: connection chips, a status card with the big *Preview* / *Sync now* buttons (and *Stop* with a progress percentage while running), a *Last sync* card, and three stat tiles.
- **Dashboard**: today's Simkl requests against your plan's daily allowance (500 free, 1000 PRO, 10000 VIP, or the figure Simkl reports for you; resets at
  midnight US Eastern) and Trakt reads, a bar chart of requests per day (7 or 30 days), totals for the period (movies and
  episodes added, syncs, success rate), library health (plays remembered, unmatched titles, gaps, last sync, auto-sync, next
  deep check) and the history of every run (sync, auto-sync, preview, verify, repair) with its result, time, requests and
  duration. Tap a run for its details. *Export CSV* saves the whole history; *Clear history* resets it. Every HTTP attempt is
  counted, retries included, because the services count them too; the counters keep 90 days and the history the latest 300 runs.
  **With two or more Simkl accounts a tab row on top (All | account 1 | account 2 ...) gives each account its own dashboard:** its
  Simkl requests against its own plan's allowance, its requests per day, the movies and episodes it got, its success rate, its
  health (connection, requests left, plays remembered, unmatched titles, gaps, last result, next deep check) and only the runs
  it took part in (with its own result and request count). *All* adds everything up and shows one line per account in every run.
  Per-account history starts with the first sync after this update.
- **Log**: the activity log of the current or last run, shown in a list (fast even when it is long) and colour-coded. On top
  a **summary card** (the running job with its progress, or the last run: result, added, time, requests and one line per Simkl
  account), **filter chips** (*All*, one per Simkl account, *Problems*), a **search box**, and with several accounts a
  **Sections** switch that groups the lines under *General* and one heading per account (every line keeps its account name,
  so the interleaved lines of accounts sent at the same time stay readable). Copy and Share give the whole log.
- **Tools**: Doctor, Verify / Fix gaps, unmatched titles, the Letterboxd file, **Anime backup** (make the backup zip, then save it), sync memory (re-read / forget), backup and restore, diagnostics.
- **Settings**: accounts and API keys, sync options (including how often the deep check runs), **Anime backup** (AniList / MyAnimeList names, what to include), the Discord report, and an About card.

## Project layout

Everything is under `app/src/main/java/com/orewa/traktsimklsync/`, one folder per kind of thing:

```
core/            the sync logic (no Android screens here)
  util/            small helpers: dates, labels
  model/           Play, WatchedTitle, SyncResult
  batch/           building Simkl requests, reading not_found answers
  retry/           retry forms (RetryShape), the retry steps (RetryLadder), the piece-by-piece check (Salvage), wait times (Cooldown)
  engine/          SyncEngine (runs one job at a time), SyncRun, ReadPlan (what to read from Trakt), VerifyRun, LetterboxdRun,
                   CloudBackupRun (the anime backup zip)
  letterboxd/      LetterboxdCsv: Trakt movie plays -> Letterboxd import file
  cloudbackup/     BackupPlan (which files a backup makes), JsonPages (joins result pages into one JSON array)
data/            everything the app remembers
  accounts/        the Simkl accounts: SimklAccounts (the list), SimklAccount (own key, login, counters),
                   AccountFiles (own sync memory files)
  store/           shared settings + Trakt login (Store), IdSet, safe file writes, request counters (Usage),
                   run history (RunLog), last log (StateFiles)
  security/        Keystore encryption
  backup/          backup / restore file
  export/          the last Letterboxd import file, kept until you save it; CloudBackupExport (the last anime backup zip, kept until you save it)
net/             everything that talks to the internet
  http/            Net, Guard (read-only rule), Cancel (instant Stop), errors
  trakt/           Trakt client, the streaming reader for Verify, TraktBackup (pages of your lists -> one JSON file)
  simkl/           Simkl client
  anilist/         AniList list reader (anime backup)
  mal/             MyAnimeList list reader (anime backup)
  auth/            device-code sign-in (Trakt, Simkl), account-switch check
background/      things that run without the screen
  service/         foreground sync service
  job/             daily auto-sync
  surface/         widget and Quick Settings tile
  notify/          notifications
report/          reporting
  discord/         Discord reports
  diag/            diagnostics log and export
  doctor/          health checks
ui/              the screen
  theme/           colours
  kit/             shared view builders (cards, buttons, switches) and the bar chart
  tabs/            Sync, Dashboard, Log, Tools, Settings
  MainActivity.kt  navigation and button actions
```

Unit tests mirror this layout under `app/src/test/java/...`.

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
   - **Connect** uses Trakt's device code, which needs no redirect URI. **One-tap sign in** needs `traktsimklsync://trakt`
     among the app's redirect URIs.
2. **Simkl app** - https://simkl.com/settings/developer/
   - OAuth 2.0 (AUTH V2) type. Copy the *Client ID*.
   - **One app per Simkl account**: each Simkl account uses its own Client ID (API key).
3. In the app, paste the Trakt Client ID (Settings > Trakt > API keys) and tap **Save keys**. Under **Simkl accounts** tap
   **Add Simkl account**, paste that account's Client ID (it is saved when you tap Connect). Repeat for every account.
4. Tap **Connect** on Trakt and on each Simkl account. Each shows a code: tap **Open link**,
   sign in (with the right Simkl user for that card), approve, come back. You only do this once.
5. Leave **Preview only** ticked and tap the button first. It lists what would be sent
   and changes nothing. Untick it and tap **Sync now** when it looks right.

## Several Simkl accounts

Add as many Simkl accounts as you like (Settings > Simkl accounts). One **Sync** reads Trakt **once** and sends what is
new to **every connected account**, **at the same time, at most 2 at once** (*Settings > Sync options > Send to all Simkl accounts at the same
time*, on by default; turn it off to send one account after the other).

- Every account has its **own Client ID, login, plan and daily allowance** (the Dashboard adds the allowances up).
- Every account has its **own sync memory** (plays sent, unmatched titles, how far Trakt was read). An account you add
  later, or one that failed last time, catches up by itself; the others are not touched. The first sync of a new account
  reads your full Trakt history once, for all accounts; later syncs only read from the oldest account's marker.
- If one account fails (login expired, daily limit...) the others are still synced, and the failure is shown separately in
  the log, the Sync tab, the notification and the Discord report (one line per account).
- Auto-sync updates every account that already finished its first sync; a new account waits for its first manual sync.
- Tools (Verify, Fix gaps, unmatched titles, re-read, forget, retry) work on every account; results are listed per account.
- The same Simkl user added twice is detected (Doctor and a note when connecting): it would only get every play twice.
- Backups hold one block per account; an older single-account backup is restored into the first account.
- **Updating from the single-account version:** your Client ID, login and sync memory are moved into the first account
  (named *Simkl 1*) the first time the new version starts. Nothing needs to be entered or synced again.

## Letterboxd import file

Letterboxd has no public API for personal projects, but it accepts a CSV at letterboxd.com/import. **Tools > Export > Create file**
reads your full Trakt history (read-only) and writes that CSV; **Save file** puts it wherever you choose. Then upload it at
letterboxd.com/import (Chrome works best) and check the importer's summary before confirming.

Rules taken from Letterboxd's import page (https://letterboxd.com/about/importing-data/):

- **Date only.** `WatchedDate` is `YYYY-MM-DD`; Letterboxd cannot store the time of day. The day is worked out in the phone's
  time zone (Trakt stores UTC), so a late-night film lands on the day you watched it.
- **Films only.** Episodes are left out.
- Films are matched by TMDB / IMDb id (exact); title and year are only a fallback.
- The same film on the same day is one diary entry; any later day of the same film is flagged `Rewatch`.
- Max 1 MB per file: a very large history is split into several complete files in one .zip.
- There is **no undo** on Letterboxd's side, and a film already in your diary on a *different* date is added as a new entry.

## Anime backup (AniList, MyAnimeList, Trakt -> one zip)

**Tools > Anime backup > Back up now** reads your lists and puts them in ONE zip file. When it is ready tap **Save** and pick
where it goes. To keep it in **Google Drive**, choose Drive in Android's file picker (left list or the three-line menu), pick
a folder and save. No Google login, no Google Cloud project, no keys: Android's own picker does the upload.

```
anime-backup-2026-12-10_143012.zip
├─ AniList/        anilist_anime.json, anilist_manga.json
├─ MyAnimeList/    mal_anime.json, mal_manga.json
├─ Trakt/          trakt_watched_movies.json, trakt_watched_shows.json, trakt_ratings.json, trakt_watchlist.json,
│                   trakt_collection_movies.json, trakt_collection_shows.json, trakt_favorites.json,
│                   trakt_history.json, trakt_lists.json
└─ backup-info.json   what was saved (counts, sizes) and what failed; no logins, keys or names
```

Set it up under **Settings > Anime backup** (everything is optional; a service you leave empty is skipped):

1. **Trakt**: nothing to enter; it uses your Trakt login. Use the switch to leave it out.
2. **AniList**: your username. Public lists need no key; paste an access token to include private entries.
3. **MyAnimeList**: your username and a Client ID from https://myanimelist.net/apiconfig (App Type: other). The list must be
   public (MAL's API can't read a private list with only a Client ID).

- **Safe by design:** AniList, MyAnimeList and Trakt are only read (`Guard` allows nothing else). The app never talks to
  Google at all.
- **Big histories are fine:** every list is written to a temporary file, put in the zip and deleted before the next one starts,
  and Trakt pages are streamed into the file, so nothing big is held in memory.
- **The zip stays in the app** (Tools shows "Ready to save") until the next backup replaces it, so you can save it again or in
  another place. Saving copies it in pieces to the place you pick.
- **One service failing does not stop the others.** The log, the notification and the Discord report (if set) say what is in the
  zip and what failed. No internet ends the run so you can start it again.
- Runs as a foreground service like a sync (progress notification, Stop button, keeps going if you leave the app). It is
  manual only: saving needs you to pick a place, so there is no daily backup.
- Uses a few dozen Trakt reads for a normal library (well under Trakt's 500 per 5 minutes) and no Simkl requests.
- The run appears in the Dashboard history as *Anime backup*. The AniList token is encrypted with the Android Keystore like the
  other logins. The *Backup* in Tools (sync memory) does not include these settings.

## Fixing stuck titles by hand

**Tools > Unmatched titles** lists what Simkl could not match. Tap a title to:

- **Match it to a Simkl title:** edit the name, search Simkl's catalog (movies, TV and anime), pick the right result. From then on
  that title is sent with its Simkl id only, which is the most reliable way to name a title to Simkl. The next sync re-reads Trakt
  once and sends it.
- **Ignore it:** its plays are skipped and it is no longer listed. Ignored titles stay on Trakt and are never sent.

The **Rules** button lists your matches and ignored titles; tap one to undo it. Rules are shared by every Simkl account. A title is
tappable once it has failed in a sync after this update (tap *Retry them now* and sync to refresh the older ones).

## Ratings and watchlist

**Tools > Ratings and watchlist** sends your Trakt ratings (1-10, with their date) and your watchlist (as *Plan to watch*) to every
connected Simkl account. Trakt is only read (`GET /users/me/ratings`, `/users/me/watchlist`). Each account remembers what it
already got, so only new titles (or a changed rating) are sent; Simkl overwrites an old rating. Seasons and episodes are not
sent. Titles you ignore are skipped, and titles you matched by hand are sent with their Simkl id. Turn on *Also send ratings /
the watchlist after every sync* under Settings > Sync options to do it automatically. Both appear in the Dashboard history.

## More options

- **Auto-sync:** every 6, 12 or 24 hours, optionally on Wi-Fi only and/or only while charging, and a *Quiet auto-sync* switch that
  skips the notification when nothing new was found (problems are always shown).
- **Your Trakt in numbers** (Dashboard, *All* view): hours watched, movies, shows, episodes, days of viewing and ratings from one
  Trakt read (`GET /users/me/stats`), refreshed with the Refresh button.
- **Save settings / Load settings** (Tools > Memory): your options (switches, intervals, AniList and MyAnimeList names) and your
  title rules in a small file, to move to a new phone. Logins, secrets, the Discord webhook and the sync memory are never in it.

## GitHub Releases

The build workflow also publishes every good build on `main` as a GitHub Release (tag `build-<number>`, the APK attached, the last
commit message as notes), so the newest APK has a stable download link. It needs `permissions: contents: write`, which the
workflow file declares. The Unzip workflow never changes `.github/`, so copy `.github/workflows/build-apk.yml` by hand.

## Sync tools, safety and app features (1.2)

**Tools > Sync tools**

- **Review and send:** lists what a sync would send; untick titles to skip once or ignore for good.
- **Undo last sync:** removes what the newest sync added. Removing a movie on Simkl also removes its rating, and anything that
  was already on Simkl before that sync goes too. Undone items stay held back until **Send undone again**.
- **Deleted on Trakt:** reads your full history and offers to remove from Simkl what is no longer on Trakt. Nothing is removed
  without your tick. It only knows plays recorded by this version (a full read records the earlier ones still on Trakt).
- **Send dropped shows** (also a Settings switch): shows dropped on Trakt become *Dropped* on Simkl. Un-dropping is not mirrored.
- **Was it synced?**, **Year stats**, **Upcoming episodes** (next 14 days).

**Settings**

- **Filters** (on each Simkl account card): movies, shows, anime, and a watched-date range (UTC dates). They apply to watch
  history, not to ratings or the watchlist. After saving, tap Sync once.
- **Automatic backup** to a folder, daily or weekly, newest 5 kept.
- **Login warnings**, **new version notice** (GitHub releases), **AMOLED black**, **app lock** (your screen lock).

Daily checks run when Android allows, so they can be late on phones that restrict background work.

**Not possible:** Simkl has no field for season or episode ratings, only movie and show ratings. Trakt's season and episode
ratings are still saved by the anime backup.

## Added in 1.3

- **One-tap sign in** (Settings > Trakt): sign in through the browser with PKCE instead of typing a code. Add
  `traktsimklsync://trakt` to your Trakt app's redirect URIs once. Trakt warns about custom addresses; the **Connect** code
  sign-in still works.
- **Fix gaps** lets you choose which titles to re-send.
- **Review and send** lets you untick single episodes: tap a show.
- **Verify** follows each account's filters. With a date filter it can miss a gap, because Simkl only reports how many
  episodes of a show are watched, not which dates.
- **New episodes today** (Settings): one notification a day. The daily check runs when Android allows, so it may arrive late
  in the day.
- Plain messages for a locked, limited or unapproved Trakt account.

**Do once on Trakt:** link your GitHub account at developer.trakt.tv/apps before 1 January 2027, or your app is treated as
unapproved.

## Read-only on Trakt

The app never writes to your Trakt account. Every network request passes one check
(`Guard` in `net/http/Guard.kt`) before it is sent:

- `api.trakt.tv`: only reads: `GET /sync/history`, `/sync/last_activities`, `/users/settings`, `/users/me/watched/movies` and
  `/users/me/watched/shows`; and, for the anime backup only, `GET /users/me/ratings`, `/watchlist`, `/collection/movies`,
  `/collection/shows`, `/favorites`, `/lists` and `/lists/<number>/items`; for dropped shows and upcoming episodes,
  `GET /users/hidden/dropped` and `/calendars/my/shows/<date>/<days>`. Anything else is blocked.
- `api.github.com`: only `GET` of this repo's latest release, for the new-version check.
- `auth.trakt.tv`: only the sign-in calls (device code, device token, renew login).
- Simkl, and your own Discord webhook (`POST /api/webhooks/...` only), are the other places it may talk to. The anime backup adds
  exactly these: AniList (`POST` of the one list query) and MyAnimeList (`GET /v2/users/...`).
- Any other Trakt address, any non-https address and any unknown host is blocked.

The sync log ends with a line like "Trakt: 3 read request(s), 0 changes made".
Trakt can't limit a login to read-only on its side, so this protection is in the app's code.
Disconnecting only forgets the login on your phone; to cut the app off completely, remove it
in your Trakt account's connected apps.

## How it behaves

- **Sync cache:** the first sync reads your whole Trakt history and remembers how far it got.
  Every later sync first asks Trakt one small question (`/sync/last_activities`: anything new?). If not,
  it stops there. If yes, it reads only the plays since the last sync, not the whole list again.
  By default about once a week, when something changed, it also does a full read to catch plays added on Trakt with an old date.
  *Tools > Re-read full history* forces a full read. *Settings > Deep check* chooses how often it happens by itself (weekly, monthly or only on request). If Trakt reports a change but no newer
  plays, the app checks the full list once, so back-dated plays are not missed.
- Sends the exact Trakt `watched_at` (UTC, to the second) for every movie and episode.
- Simkl ignores plays that are **already marked watched**, so existing dates on Simkl
  are not overwritten. Only new plays get the Trakt timestamp.
- Only adds. Deleting something on Trakt does not delete it on Simkl.
- Rewatches: only the first play of a title is sent.
- Anime: shows are sent with Simkl's `use_tvdb_anime_seasons` flag (checkbox in the app).
  Untick it if anime episodes land on the wrong numbers.
- Titles Simkl can't match are listed in the log. They are not re-sent every sync: each waits 3 days, then 7, then 14 before the next try (and new plays of such a title are held back meanwhile). *Tools > Retry them now* skips the wait.
- Keep the app open until the log says Done. If interrupted, the next sync carries on.

### Engine: faster, fewer requests, more reliable

- **Faster:** accounts are sent to at the same time (at most 2 at once, started 0.8 s apart, because Simkl flags 3 or more
  requests a second from one connection as a burst), each on its own thread with its own pace (Simkl allows 1 write a second *per
  user*, so two accounts no longer wait for each other). The pace is adaptive: it slows down when Simkl pushes back (429/412)
  and speeds up again after 25 clean answers. Stop works on every thread at once.
- **Fewer Simkl requests:**
  - A retry step that would need several requests (more than 600 episodes in all) first asks Simkl about every big title with
    **one episode each, in one request**, and sends in full only the titles Simkl knows in that form. Titles that fail a form no
    longer cost a request per 600 episodes for every step.
  - When a Simkl account has fewer than 40 requests left today, the extra retry steps wait for tomorrow so new plays can still be sent.
  - Unmatched titles keep their 3 / 7 / 14 day wait, and the retry steps and the piece-by-piece check are each capped at 40 requests per account and run.
- **Trakt and AniList are paced:** every Trakt read waits when 450 have been made in the last 5 minutes (Trakt allows about
  500), and AniList reads are at least 2.1 s apart (its API has been running at 30 requests a minute).
- **Real daily allowance:** the allowance and the requests left come from Simkl's own headers, so the dashboard also counts
  requests other apps made with the same Simkl account. The account check uses `GET /users/settings` as the Simkl docs say
  (POST only if Simkl answers 405).
- **More reliable:**
  - A short connection problem while sending is retried (up to twice, 10 s apart) and carries on with what is not sent yet.
  - If the app or Android ends a sync or repair before it finished, the next start says so (Sync tab, log and run history,
    *Interrupted*) and carries on: every batch is saved as soon as Simkl has answered it.
  - One account failing never stops the others.

## Features

- **Stop button and background sync.** A real sync runs as a foreground service with a progress notification
  and a Stop button, so it keeps going if you leave the app or the screen turns off.
- **Auto-sync about once a day** (Settings), on Wi-Fi only by default (untick to allow mobile data). Retries soon if there was no internet. Runs only after your first full sync. It makes one cheap Trakt check
  and only contacts Simkl when Trakt has new plays. It posts a notification only when something was added or it failed.
- **Discord report.** Paste a webhook URL in Settings and every sync (manual or auto, including failures) posts a short
  embed (empty "nothing new" syncs are skipped unless you tick *Also report when nothing is new*): what was added, plays read, requests used, Simkl requests left, and titles Simkl couldn't match.
  Mentions are disabled. "Send test" checks the webhook. 
- **Unmatched titles** list (Tools) with Copy / Share, and **Copy log / Share log** buttons under the log.
  The log of the last sync is kept, so it is still there after Android closes the app.
- **Encrypted storage.** Login tokens, the Trakt client secret and the webhook URL are encrypted with the Android Keystore.
- **Account-switch safety.** If you connect a different Trakt account, every account's sync memory is reset; a different Simkl user on one card resets only that account.

- **Unmatched-title retry.** When Simkl lists a title in `not_found`, the app re-sends just that title in other forms the
  Simkl docs describe, one step at a time, and stops at the first one that works: (1) every episode also carries Trakt's
  TVDB episode id, (2) the other season numbering (`use_tvdb_anime_seasons` flipped), (3) without specials / season 0,
  (4) the show in Simkl's `anime` list, (5-7) only the IMDb, only the TVDB or only the TMDB id (one wrong id can sink the
  whole item), (8) title and year with no ids, (9) movies re-sent as an anime title. The form that worked is remembered and
  used first from then on. The log shows a `not_found sample` line with Simkl's raw answer, so a stubborn title can be
  diagnosed. A title only counts as matched when Simkl answered properly (it must contain an `added` section) and did not list it in
  `not_found`; if a rejected item can't be traced to a title, the other items of that kind in the batch are checked again
  instead of being assumed fine. Turn the whole retry off in Settings if episodes ever land wrong.
  Some forms are also tried on top of the other season numbering (`+flip` steps: a title can need both, for example
  "without specials" AND TVDB numbering).
- **Stubborn titles are checked piece by piece.** One season or episode Simkl can't map (a brand new episode of a
  long-running anime, say) can get the whole show reported as not found. After every retry form failed, the show is sent
  again season by season; a season Simkl refuses is cut in half, and so on down to single episodes. The parts Simkl accepts
  count as sent; only the episodes it really refuses stay in the unmatched list. The log says which ones
  (for example `One Piece (1999): 1090 of 1100 episodes accepted; Simkl would not take S21E5-9`). A title with no
  accepted piece in the first two rounds is given up on, and the check uses at most 40 Simkl requests per account and run.
- **Better reports.** The Discord report lists the titles sent (with episode counts) and the shows fixed by the retry.
  The preview lists every title that would be sent, with the watch-date range.
- **Verify (Trakt vs Simkl).** Tools > Verify. Reads your Trakt watched movies and shows (2 read-only requests) and checks
  each title on Simkl (100 per request). Shows complete / partly watched / missing, the biggest gaps, and missing movies.
  The last result is kept and can be shared; it is also sent to Discord. The lists are read page by page (Trakt only returns the first 100 titles per request since July 2026, and season details need `extended=progress`) and as a stream, so even a huge library does not fill the phone's memory. Titles that *Fix gaps* already re-sent and that still differ (usually different episode numbering on Simkl) are not offered again.
- **Backup / restore.** Tools > Backup. Saves the sync memory (what was sent, unmatched titles and their waits, cache markers, options) to a
  .json file you choose. No logins, secrets or webhook; it does include your Client IDs. Restoring warns if it belongs to different accounts.
- **Diagnostics.** Tools > Diagnostics. The app keeps `diagnostics.log` (events, every request's timing, errors, crashes,
  why Android closed the app, background job starts/stops) and `perf.csv` (one row per run: durations, request counts,
  memory, network, battery state). After a few days tap *Save diagnostics file* (one .zip) and send it for analysis.
  It contains no tokens, keys or webhook, but it does list the titles Simkl couldn't match.

- **Doctor** (Tools). Checks internet, API keys, both logins (2 small requests), notification permission, battery limits,
  the daily job, sync memory, open gaps and recent crashes, and gives a one-tap fix for each problem.
- **Fix gaps** (Tools). After Verify finds missing episodes or movies, one tap re-sends exactly those titles
  (reads the full Trakt history once, then sends only them). Run Verify again afterwards.
- **Widget, tile and shortcuts.** A home-screen widget (last sync + Sync now / Stop), a Quick Settings tile
  (add it from the tile editor: tap to sync, tap again to stop), and long-press shortcuts on the app icon (Sync now, Preview).
- **Automated tests.** The build runs unit tests first (dates, batching, matching, the retry forms, hold-back and wait times, the saved id lists and safe file writes, instant Stop, the read-only Trakt guard, webhook and
  backup checks) and prints a short summary in the "Test results" step. A failing test does not block the APK.

## API usage (follows the official Trakt and Simkl guidance)

- **Trakt:** reads are gated by `/sync/last_activities` and then limited with `start_at`. Pagination
  follows the response headers, `Retry-After` is honoured, and pages are paced. Trakt allows about
  500 reads per 5 minutes; a normal sync uses 1 to 3.
- **Simkl:** writes are batched (300 plays per request) and sent at most 1 per second, which is Simkl's
  write limit. Free accounts get 500 requests a day (PRO 1000, VIP 10000), shared with other apps
  connected to the same account. The app reads `X-RateLimit-Remaining`, shows it in the log, and stops
  cleanly before the quota runs out. A short burst limit is retried after about a second; the daily
  limit is never retried: it stops and tells you.
- Plays Simkl can't match are remembered and **not re-sent on every sync** (see the waits above). *Tools > Retry them now*
  tries them again right away.
- The only background activity is the optional daily auto-sync (Settings). With it off, the app only talks to the services when you tap a button.
- The sync log ends with the number of requests made.

## Privacy

Keys, login tokens, the webhook and sync state stay in the app's private storage on your phone
(secrets encrypted, no cloud backup). **Do not put your Trakt/Simkl keys in GitHub secrets or in the code:**
this repo is public and the APK artifact can be downloaded by anyone.

## Updating the project through GitHub

This repo is updated by pushing a `.zip` to the repo root (the *Unzip* workflow extracts it). Two things to know:
- Zip the *contents* of the project folder, so `app/`, `build.gradle` and `README.md` sit at the top of the zip.
- If a zip holds a `REMOVE_FILES.txt`, the (updated) *Unzip* workflow deletes the old files it lists, so moved files do not
  leave stale copies. Workflow files are not touched by the unzip step: paste `.github/workflows/unzip.yml` into the repo through
  the GitHub web page once.

## Android and build

- The app targets Android 16 (API 36, compile SDK 36, Android Gradle Plugin 8.13.2, Kotlin 2.2.21, Gradle 8.13). Android 15
  draws apps edge-to-edge, so the main screen keeps its content clear of the status bar, the gesture bar and the keyboard.
  A sync that runs as a foreground service stops cleanly when Android's 6-hours-a-day limit for such services (`onTimeout`)
  is reached, and says so instead of crashing. Android 16 predictive back is handled; none of this has been tried on a phone
  by the author of the change.
- The Unzip workflow never changes `.github/`, so edit `.github/workflows/build-apk.yml` on GitHub by hand when it changes
  (it installs platform 36 and Gradle 8.13, which this version needs).
- AniList takes read queries only: `Guard.checkBody` refuses any other GraphQL document (a mutation).
