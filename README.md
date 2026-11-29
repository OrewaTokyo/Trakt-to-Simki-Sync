# Trakt-to-Simki-Sync (Android)

Personal Android app: copies your **Trakt watch history to Simkl**, keeping the
original date and time of every watch. Open the app, tap **Sync**.

No extra libraries: plain Kotlin + the Android SDK. Android 7.0+.

## Build the APK

1. Put `.github/workflows/build-apk.yml` in the repo (add it through the GitHub web page).
2. Actions tab -> **Build APK** -> *Run workflow*.
3. Download `TraktSimklSync-apk` from the run's Artifacts, unzip, install the APK.

Optional signing (a signed build can update over the previous install). Add these
repository secrets: `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`.
Without them the workflow builds a debug-signed APK, which installs fine.
A debug-signed and a release-signed build can't update each other - uninstall first when switching.

## One-time setup

1. **Trakt app** - https://trakt.tv/oauth/applications/new
   - Redirect URI: `urn:ietf:wg:oauth:2.0:oob`
   - Copy the *Client ID* and *Client Secret*.
2. **Simkl app** - https://simkl.com/settings/developer/
   - OAuth 2.0 (AUTH V2) type. Copy the *Client ID*.
3. In the app, paste the three keys and tap **Save keys**.
4. Tap **Connect Trakt** and **Connect Simkl**. Each shows a code: tap **Open link**,
   sign in, approve, come back. You only do this once.
5. Leave **Preview only** ticked and tap the button first. It lists what would be sent
   and changes nothing. Untick it and tap **Sync now** when it looks right.

## How it behaves

- Reads your full Trakt history each time and skips plays already sent.
- Sends the exact Trakt `watched_at` (UTC, to the second) for every movie and episode.
- Simkl ignores plays that are **already marked watched**, so existing dates on Simkl
  are not overwritten. Only new plays get the Trakt timestamp.
- Only adds. Deleting something on Trakt does not delete it on Simkl.
- Rewatches: only the first play of a title is sent.
- Anime: shows are sent with Simkl's `use_tvdb_anime_seasons` flag (checkbox in the app).
  Untick it if anime episodes land on the wrong numbers.
- Titles Simkl can't match are listed in the log and retried on the next sync.
- Keep the app open until the log says Done. If interrupted, the next sync carries on.

## Privacy

Keys, login tokens and sync state stay in the app's private storage on your phone
(no cloud backup). **Do not put your Trakt/Simkl keys in GitHub secrets or in the code:**
this repo is public and the APK artifact can be downloaded by anyone.
