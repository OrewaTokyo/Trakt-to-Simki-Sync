# Trakt-to-Simki-Sync

Personal tool: copies your **Trakt watch history to Simkl**, keeping the original
date and time of every watch. Press **Sync** and it does the rest.

Python 3.9+, standard library only (nothing to `pip install`).

## One-time setup

1. **Trakt app** - https://trakt.tv/oauth/applications/new
   - Redirect URI: `urn:ietf:wg:oauth:2.0:oob`
   - Copy the *Client ID* and *Client Secret*.
2. **Simkl app** - https://simkl.com/settings/developer/
   - Choose the OAuth 2.0 (AUTH V2) type; "TV, devices & command line" is enough.
   - Copy the *Client ID*.
3. Run the app and paste the three keys in:

```
python app.py
```

4. Press **Connect Trakt** and **Connect Simkl**. Each shows a code and a link;
   open it, approve, done. You only do this once.
5. Leave **Preview only** ticked and press the button first. It lists what would
   be sent and changes nothing. Untick it and press **Sync now** when it looks right.

Run `python app.py sync` for the same thing without the web page
(good for Task Scheduler), or `python app.py sync --dry-run` to preview.

## Windows .exe

Add `build-exe.yml` to `.github/workflows/`, run **Build EXE** from the Actions tab,
and download `TraktSimklSync` from the run's artifacts. Keep the exe in its own
folder - it stores its settings in a `data` folder next to itself.

## How it behaves

- Reads your full Trakt history each run and skips plays it already sent
  (tracked in `data/state.json`), so syncing twice is harmless.
- Sends the exact Trakt `watched_at` (UTC, to the second) for every movie and episode.
- Simkl ignores plays that are **already marked watched**, so existing dates on
  Simkl are not overwritten. Only new plays get the Trakt timestamp.
- Only adds. Deleting something on Trakt does not delete it on Simkl.
- Rewatches: only the first play of a title is sent. Simkl's rewatch tracking
  (Pro/VIP) is not used.
- Anime: Trakt numbers episodes the TVDB way, so shows are sent with Simkl's
  `use_tvdb_anime_seasons` flag. Set `"use_tvdb_anime_seasons": false` in
  `data/config.json` if anime episodes land on the wrong numbers.
- Titles Simkl can't match are listed in the log and retried on the next sync.

## Privacy

Everything stays in `./data` (keys, login tokens, state). It's in `.gitignore`.
This repo is public, so never upload that folder. The web page only listens on
`127.0.0.1`.
