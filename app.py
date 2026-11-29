#!/usr/bin/env python3
"""Trakt -> Simkl watch-history sync. Personal tool, standard library only.

    python app.py                 open the local web page (press Sync there)
    python app.py sync            run one sync headless (Task Scheduler / cron)
    python app.py sync --dry-run  show what would be sent, send nothing
    python app.py --no-browser    start the web page without opening a browser

Every Trakt play is copied to Simkl with its original watched_at timestamp.
Keys, tokens and sync state live in the ./data folder - never commit it.
"""
from __future__ import annotations

import http.server
import json
import os
import sys
import threading
import time
import traceback
import urllib.error
import urllib.parse
import urllib.request
import webbrowser
from datetime import datetime, timezone

APP_NAME = "trakt-simkl-sync"
APP_VERSION = "1.0"
USER_AGENT = f"{APP_NAME}/{APP_VERSION}"
TRAKT_BASE = os.environ.get("TRAKT_BASE", "https://api.trakt.tv").rstrip("/")
SIMKL_BASE = os.environ.get("SIMKL_BASE", "https://api.simkl.com").rstrip("/")
PORT = int(os.environ.get("SYNC_PORT", "8765"))
CHUNK = 300  # Trakt plays per Simkl request


def _base_dir() -> str:
    if getattr(sys, "frozen", False):  # PyInstaller exe
        return os.path.dirname(sys.executable)
    return os.path.dirname(os.path.abspath(__file__))


DATA_DIR = os.environ.get("SYNC_DATA_DIR") or os.path.join(_base_dir(), "data")


class SyncError(Exception):
    """A problem we can explain to the user in one line."""


# --------------------------------------------------------------------------
# Small JSON file store (config, tokens, state)
# --------------------------------------------------------------------------
_file_lock = threading.RLock()
_token_lock = threading.RLock()


def load_json(name: str, default):
    path = os.path.join(DATA_DIR, name)
    with _file_lock:
        try:
            with open(path, encoding="utf-8") as f:
                return json.load(f)
        except FileNotFoundError:
            return default
        except json.JSONDecodeError:
            try:
                os.replace(path, path + ".bad")
            except OSError:
                pass
            return default


def save_json(name: str, data) -> None:
    with _file_lock:
        os.makedirs(DATA_DIR, exist_ok=True)
        path = os.path.join(DATA_DIR, name)
        tmp = path + ".tmp"
        with open(tmp, "w", encoding="utf-8") as f:
            json.dump(data, f, indent=2)
        try:
            os.chmod(tmp, 0o600)
        except OSError:
            pass
        os.replace(tmp, path)


def get_config() -> dict:
    cfg = load_json("config.json", {})
    cfg.setdefault("use_tvdb_anime_seasons", True)
    return cfg


# --------------------------------------------------------------------------
# HTTP helper (retries 429 / 5xx, never raises on HTTP status)
# --------------------------------------------------------------------------
def call(method, url, headers=None, body=None, form=None, retries=4):
    h = {"User-Agent": USER_AGENT, "Accept": "application/json"}
    h.update(headers or {})
    data = None
    if body is not None:
        data = json.dumps(body).encode()
        h["Content-Type"] = "application/json"
    elif form is not None:
        data = urllib.parse.urlencode(form).encode()
        h["Content-Type"] = "application/x-www-form-urlencoded"
    for attempt in range(retries + 1):
        req = urllib.request.Request(url, data=data, headers=h, method=method)
        try:
            with urllib.request.urlopen(req, timeout=60) as r:
                raw = r.read().decode("utf-8", "replace")
                return r.status, r.headers, (json.loads(raw) if raw.strip() else None)
        except urllib.error.HTTPError as e:
            raw = e.read().decode("utf-8", "replace")
            try:
                parsed = json.loads(raw)
            except ValueError:
                parsed = raw
            if e.code in (429, 502, 503, 504) and attempt < retries:
                try:
                    wait = float(e.headers.get("Retry-After") or 0)
                except ValueError:
                    wait = 0
                time.sleep(min(wait or 2 ** (attempt + 1), 60))
                continue
            return e.code, e.headers, parsed
        except (urllib.error.URLError, TimeoutError, ConnectionError) as e:
            if attempt < retries:
                time.sleep(2 ** attempt)
                continue
            raise SyncError(f"Network error talking to {urllib.parse.urlparse(url).netloc}: {e}")
    raise SyncError("unreachable")


def short(data, n=300) -> str:
    s = data if isinstance(data, str) else json.dumps(data)
    return s[:n]


# --------------------------------------------------------------------------
# Trakt
# --------------------------------------------------------------------------
def trakt_headers(cfg: dict, token: str | None = None) -> dict:
    h = {"trakt-api-version": "2", "trakt-api-key": cfg.get("trakt_client_id", "")}
    if token:
        h["Authorization"] = "Bearer " + token
    return h


def _trakt_tokens(resp: dict) -> dict:
    created = int(resp.get("created_at") or time.time())
    return {
        "access_token": resp["access_token"],
        "refresh_token": resp.get("refresh_token"),
        "expires_at": created + int(resp.get("expires_in", 86400)),
    }


def ensure_trakt_token(force: bool = False) -> str:
    with _token_lock:
        cfg = get_config()
        tokens = load_json("tokens.json", {})
        t = tokens.get("trakt")
        if not t:
            raise SyncError("Trakt is not connected. Press 'Connect Trakt'.")
        if not force and t["expires_at"] - time.time() > 300:
            return t["access_token"]
        if not t.get("refresh_token"):
            raise SyncError("Trakt login expired. Press 'Connect Trakt' again.")
        status, _, data = call("POST", TRAKT_BASE + "/oauth/token", headers=trakt_headers(cfg), body={
            "refresh_token": t["refresh_token"],
            "client_id": cfg.get("trakt_client_id"),
            "client_secret": cfg.get("trakt_client_secret"),
            "redirect_uri": "urn:ietf:wg:oauth:2.0:oob",
            "grant_type": "refresh_token",
        })
        if status != 200 or not isinstance(data, dict) or "access_token" not in data:
            raise SyncError(f"Trakt token refresh failed ({status}). Press 'Connect Trakt' again.")
        tokens["trakt"] = _trakt_tokens(data)
        save_json("tokens.json", tokens)
        return tokens["trakt"]["access_token"]


def trakt_get(path: str, params: dict):
    cfg = get_config()
    for attempt in (0, 1):
        token = ensure_trakt_token(force=bool(attempt))
        url = f"{TRAKT_BASE}{path}?{urllib.parse.urlencode(params)}"
        status, headers, data = call("GET", url, headers=trakt_headers(cfg, token))
        if status == 401 and attempt == 0:
            continue
        if status != 200:
            raise SyncError(f"Trakt {path} returned {status}: {short(data)}")
        return headers, data
    raise SyncError("Trakt rejected the login. Press 'Connect Trakt' again.")


def trakt_history(log) -> list:
    entries, page = [], 1
    while True:
        headers, data = trakt_get("/sync/history", {"page": page, "limit": 1000})
        entries.extend(data or [])
        pages = int(headers.get("X-Pagination-Page-Count") or 1)
        log(f"Trakt history page {page}/{pages} ({len(entries)} plays so far)")
        if page >= pages:
            return entries
        page += 1


# --------------------------------------------------------------------------
# Simkl (AUTH V2: device flow, 7-day access token, refresh token)
# --------------------------------------------------------------------------
def ensure_simkl_token(force: bool = False) -> str:
    with _token_lock:
        cfg = get_config()
        tokens = load_json("tokens.json", {})
        t = tokens.get("simkl")
        if not t:
            raise SyncError("Simkl is not connected. Press 'Connect Simkl'.")
        if not force and t["expires_at"] - time.time() > 86400:
            return t["access_token"]
        if not t.get("refresh_token"):
            raise SyncError("Simkl login expired. Press 'Connect Simkl' again.")
        status, _, data = call("POST", SIMKL_BASE + "/oauth2/token", form={
            "grant_type": "refresh_token",
            "client_id": cfg.get("simkl_client_id"),
            "refresh_token": t["refresh_token"],
        })
        if status != 200 or not isinstance(data, dict) or "access_token" not in data:
            raise SyncError(f"Simkl token refresh failed ({status}). Press 'Connect Simkl' again.")
        t["access_token"] = data["access_token"]
        t["refresh_token"] = data.get("refresh_token") or t["refresh_token"]
        t["expires_at"] = int(time.time()) + int(data.get("expires_in", 604800))
        tokens["simkl"] = t
        save_json("tokens.json", tokens)
        return t["access_token"]


def simkl_post(path: str):
    """Returns a function that POSTs JSON with the required Simkl params."""
    def send(body: dict):
        cfg = get_config()
        params = urllib.parse.urlencode({
            "client_id": cfg.get("simkl_client_id", ""),
            "app-name": APP_NAME,
            "app-version": APP_VERSION,
        })
        for attempt in (0, 1):
            token = ensure_simkl_token(force=bool(attempt))
            status, _, data = call("POST", f"{SIMKL_BASE}{path}?{params}",
                                   headers={"Authorization": "Bearer " + token}, body=body)
            if status == 401 and attempt == 0:
                continue
            return status, data
        raise SyncError("Simkl rejected the login. Press 'Connect Simkl' again.")
    return send


# --------------------------------------------------------------------------
# Device-code login (runs in a background thread, UI polls AUTH)
# --------------------------------------------------------------------------
AUTH: dict = {"trakt": None, "simkl": None}
_auth_lock = threading.Lock()
_auth_gen = {"trakt": 0, "simkl": 0}


def _set_auth(svc: str, gen: int, **info) -> None:
    with _auth_lock:
        if _auth_gen[svc] == gen:
            AUTH[svc] = info


def _auth_trakt(gen: int) -> None:
    cfg = get_config()
    cid, secret = cfg.get("trakt_client_id"), cfg.get("trakt_client_secret")
    status, _, d = call("POST", TRAKT_BASE + "/oauth/device/code", headers=trakt_headers(cfg), body={"client_id": cid})
    if status != 200 or not isinstance(d, dict):
        return _set_auth("trakt", gen, state="error", message=f"Trakt refused the Client ID ({status}). Check it.")
    deadline = time.time() + int(d.get("expires_in", 600))
    interval = int(d.get("interval", 5))
    _set_auth("trakt", gen, state="pending", user_code=d["user_code"], url=d["verification_url"],
              message="Open the link, sign in to Trakt, and enter the code.")
    while time.time() < deadline:
        time.sleep(interval)
        if _auth_gen["trakt"] != gen:
            return
        status, _, r = call("POST", TRAKT_BASE + "/oauth/device/token", headers=trakt_headers(cfg),
                            body={"code": d["device_code"], "client_id": cid, "client_secret": secret})
        if status == 200 and isinstance(r, dict) and "access_token" in r:
            with _token_lock:
                tokens = load_json("tokens.json", {})
                tokens["trakt"] = _trakt_tokens(r)
                save_json("tokens.json", tokens)
            return _set_auth("trakt", gen, state="done", message="Trakt connected.")
        if status == 400:
            continue
        if status == 429:
            interval += 1
            continue
        msgs = {404: "Trakt didn't recognise the code or Client Secret.", 409: "That code was already used.",
                410: "The code expired. Press Connect again.", 418: "Access was denied on Trakt."}
        return _set_auth("trakt", gen, state="error", message=msgs.get(status, f"Trakt error {status}: {short(r)}"))
    _set_auth("trakt", gen, state="error", message="The code expired. Press Connect again.")


def _auth_simkl(gen: int) -> None:
    cfg = get_config()
    cid = cfg.get("simkl_client_id")
    status, _, d = call("POST", SIMKL_BASE + "/oauth2/device", form={"client_id": cid, "scope": "media:read media:write"})
    if status == 401:
        return _set_auth("simkl", gen, state="error", message="This Simkl app isn't an OAuth 2.0 (AUTH V2) app. "
                         "Register a new one at simkl.com/settings/developer and use its Client ID.")
    if status != 200 or not isinstance(d, dict):
        return _set_auth("simkl", gen, state="error", message=f"Simkl refused the Client ID ({status}): {short(d)}")
    deadline = time.time() + min(int(d.get("expires_in", 900)), 900)
    interval = int(d.get("interval", 5))
    _set_auth("simkl", gen, state="pending", user_code=d["user_code"],
              url=d.get("verification_uri_complete") or d["verification_uri"],
              message="Open the link, sign in to Simkl, and press Allow.")
    while time.time() < deadline:
        time.sleep(interval)
        if _auth_gen["simkl"] != gen:
            return
        status, _, r = call("POST", SIMKL_BASE + "/oauth2/token", form={
            "grant_type": "urn:ietf:params:oauth:grant-type:device_code",
            "client_id": cid, "device_code": d["device_code"]})
        if status == 200 and isinstance(r, dict) and "access_token" in r:
            scope = r.get("scope", "")
            with _token_lock:
                tokens = load_json("tokens.json", {})
                tokens["simkl"] = {"access_token": r["access_token"], "refresh_token": r.get("refresh_token"),
                                   "expires_at": int(time.time()) + int(r.get("expires_in", 604800)), "scope": scope}
                save_json("tokens.json", tokens)
            if "media:write" not in scope:
                return _set_auth("simkl", gen, state="error", message=f"Connected, but Simkl only granted '{scope}'. "
                                 "Writing history needs media:write - connect again.")
            return _set_auth("simkl", gen, state="done", message="Simkl connected.")
        err = r.get("error") if isinstance(r, dict) else None
        if err == "authorization_pending":
            continue
        if err == "slow_down":
            interval += 5
            continue
        if err == "expired_token":
            break
        return _set_auth("simkl", gen, state="error", message=f"Simkl error {status}: {short(r)}")
    _set_auth("simkl", gen, state="error", message="The code expired. Press Connect again.")


def start_auth(svc: str) -> str | None:
    cfg = get_config()
    need = ("trakt_client_id", "trakt_client_secret") if svc == "trakt" else ("simkl_client_id",)
    if any(not cfg.get(k) for k in need):
        return "Save your API keys first."
    with _auth_lock:
        _auth_gen[svc] += 1
        gen = _auth_gen[svc]
        AUTH[svc] = {"state": "starting", "message": "Contacting " + svc.title() + "..."}

    def run():
        try:
            (_auth_trakt if svc == "trakt" else _auth_simkl)(gen)
        except Exception as e:  # noqa: BLE001
            _set_auth(svc, gen, state="error", message=str(e))
    threading.Thread(target=run, daemon=True).start()
    return None


# --------------------------------------------------------------------------
# Converting Trakt plays into a Simkl /sync/history payload
# --------------------------------------------------------------------------
def norm_ts(s: str) -> str | None:
    """Trakt watched_at -> Simkl's documented format, in UTC (YYYY-MM-DDTHH:MM:SSZ)."""
    try:
        d = datetime.fromisoformat(s.replace("Z", "+00:00"))
        if d.tzinfo is None:
            d = d.replace(tzinfo=timezone.utc)
        return d.astimezone(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
    except (ValueError, AttributeError):
        return None


def simkl_ids(ids: dict) -> dict:
    out = {k: str(ids[k]) for k in ("imdb", "tmdb", "tvdb") if ids.get(k)}
    if ids.get("slug"):
        out["traktslug"] = ids["slug"]
    return out


def build_batch(entries: list, tvdb_anime: bool):
    """Returns (payload, index, hist_by_key, skipped_hist_ids)."""
    movies: dict = {}
    shows: dict = {}
    skipped: list = []
    for e in entries:
        ts = norm_ts(e.get("watched_at") or "")
        typ = e.get("type")
        if not ts or typ not in ("movie", "episode"):
            skipped.append(e.get("id"))
            continue
        if typ == "movie":
            m = e.get("movie") or {}
            ids = m.get("ids") or {}
            key = ("movie", ids.get("trakt") or ids.get("imdb"))
            rec = movies.setdefault(key, {"title": m.get("title"), "year": m.get("year"), "ids": simkl_ids(ids),
                                          "watched_at": ts, "hist": []})
            rec["hist"].append(e["id"])
            rec["watched_at"] = min(rec["watched_at"], ts)  # plays of the same movie: keep the first
        else:
            s, ep = e.get("show") or {}, e.get("episode") or {}
            ids = s.get("ids") or {}
            if ep.get("season") is None or ep.get("number") is None:
                skipped.append(e.get("id"))
                continue
            key = ("show", ids.get("trakt") or ids.get("imdb"))
            rec = shows.setdefault(key, {"title": s.get("title"), "year": s.get("year"), "ids": simkl_ids(ids),
                                         "eps": {}, "hist": []})
            rec["hist"].append(e["id"])
            k = (ep["season"], ep["number"])
            rec["eps"][k] = min(rec["eps"].get(k, ts), ts)

    payload: dict = {"movies": [], "shows": []}
    index: dict = {}
    hist_by_key: dict = {}
    for key, r in movies.items():
        item = {"ids": r["ids"], "watched_at": r["watched_at"]}
        if r["title"]:
            item["title"] = r["title"]
        if r["year"]:
            item["year"] = r["year"]
        payload["movies"].append(item)
        hist_by_key[key] = r["hist"]
        for k, v in r["ids"].items():
            index[("movie", k, v)] = key
    for key, r in shows.items():
        seasons: dict = {}
        for (sn, en), ts in sorted(r["eps"].items()):
            seasons.setdefault(sn, []).append({"number": en, "watched_at": ts})
        item = {"ids": r["ids"], "seasons": [{"number": sn, "episodes": eps} for sn, eps in sorted(seasons.items())]}
        if r["title"]:
            item["title"] = r["title"]
        if r["year"]:
            item["year"] = r["year"]
        if tvdb_anime:
            item["use_tvdb_anime_seasons"] = True
        payload["shows"].append(item)
        hist_by_key[key] = r["hist"]
        for k, v in r["ids"].items():
            index[("show", k, v)] = key
    payload = {k: v for k, v in payload.items() if v}
    return payload, index, hist_by_key, skipped


def failed_keys(resp, index: dict):
    """Which of our items did Simkl put in not_found?"""
    failed, notes, unmatched = set(), [], 0
    nf = (resp or {}).get("not_found") or {}
    for bucket, kind in (("movies", "movie"), ("shows", "show"), ("episodes", "show")):
        for it in nf.get(bucket) or []:
            ids = it.get("ids") or (it.get("show") or {}).get("ids") or {}
            hit = next((index[(kind, k, str(v))] for k, v in ids.items() if (kind, k, str(v)) in index), None)
            label = it.get("title") or (it.get("show") or {}).get("title") or json.dumps(ids)
            notes.append(label)
            if hit:
                failed.add(hit)
            else:
                unmatched += 1
    return failed, notes, unmatched


# --------------------------------------------------------------------------
# The sync itself
# --------------------------------------------------------------------------
SUMMARY: dict = {"synced_count": 0, "last_sync": None, "last_result": None}


def refresh_summary() -> None:
    st = load_json("state.json", {})
    SUMMARY["synced_count"] = len(st.get("synced_ids", []))
    SUMMARY["last_sync"] = st.get("last_sync")
    SUMMARY["last_result"] = st.get("last_result")


def run_sync(dry_run: bool, log) -> dict:
    cfg = get_config()
    for k, label in (("trakt_client_id", "Trakt Client ID"), ("trakt_client_secret", "Trakt Client Secret"),
                     ("simkl_client_id", "Simkl Client ID")):
        if not cfg.get(k):
            raise SyncError(f"Missing {label}. Fill in and save your API keys first.")
    state = load_json("state.json", {})
    synced = set(state.get("synced_ids", []))

    log("Reading your Trakt history...")
    entries = trakt_history(log)
    new = sorted((e for e in entries if e.get("id") not in synced), key=lambda e: e.get("watched_at") or "")
    log(f"Trakt has {len(entries)} plays; {len(new)} not synced yet.")
    totals = {"plays": len(new), "added_movies": 0, "added_episodes": 0, "added_shows": 0,
              "not_found": [], "skipped": 0, "dry_run": dry_run}
    if not new:
        log("Nothing to do - Simkl is already up to date.")
    send = simkl_post("/sync/history")

    for i in range(0, len(new), CHUNK):
        chunk = new[i:i + CHUNK]
        payload, index, hist_by_key, skipped = build_batch(chunk, bool(cfg.get("use_tvdb_anime_seasons", True)))
        totals["skipped"] += len(skipped)
        n_ep = sum(len(s["episodes"]) for sh in payload.get("shows", []) for s in sh["seasons"])
        n_mov = len(payload.get("movies", []))
        if dry_run:
            log(f"[preview] batch {i // CHUNK + 1}: {n_mov} movies, {n_ep} episodes")
            if i == 0:
                for m in payload.get("movies", [])[:3]:
                    log(f"    {m['watched_at']}  {m.get('title')} ({m.get('year')})")
                for sh in payload.get("shows", [])[:3]:
                    s0 = sh["seasons"][0]
                    log(f"    {s0['episodes'][0]['watched_at']}  {sh.get('title')} S{s0['number']:02d}E{s0['episodes'][0]['number']:02d}")
            totals["added_movies"] += n_mov
            totals["added_episodes"] += n_ep
            continue
        if not payload:
            continue
        status, data = send(payload)
        if status not in (200, 201) or not isinstance(data, dict):
            raise SyncError(f"Simkl returned {status}: {short(data)}")
        added = data.get("added") or {}
        totals["added_movies"] += int(added.get("movies") or 0)
        totals["added_shows"] += int(added.get("shows") or 0)
        totals["added_episodes"] += int(added.get("episodes") or 0)
        failed, notes, unmatched = failed_keys(data, index)
        for n in notes:
            log(f"    Simkl could not match: {n}")
        totals["not_found"].extend(notes)
        if unmatched:
            log(f"    ({unmatched} unmatched item(s) could not be traced back; they are treated as done)")
        for key, hist in hist_by_key.items():
            if key not in failed:
                synced.update(hist)
        state["synced_ids"] = sorted(synced)
        save_json("state.json", state)
        log(f"Batch {i // CHUNK + 1}/{-(-len(new) // CHUNK)}: Simkl added {added.get('movies', 0)} movies, "
            f"{added.get('episodes', 0)} episodes")
        time.sleep(0.5)

    if not dry_run:
        state["last_sync"] = datetime.now(timezone.utc).strftime("%Y-%m-%d %H:%M:%S UTC")
        state["last_result"] = {k: totals[k] for k in ("plays", "added_movies", "added_episodes", "skipped")}
        state["last_result"]["not_found"] = len(totals["not_found"])
        save_json("state.json", state)
        refresh_summary()
    if dry_run:
        log(f"Preview done: would send about {totals['added_movies']} movies and {totals['added_episodes']} episodes. "
            "Nothing was changed.")
    else:
        log(f"Done. Simkl added {totals['added_movies']} movies and {totals['added_episodes']} episodes "
            f"({len(totals['not_found'])} not matched).")
        if totals["added_movies"] + totals["added_episodes"] == 0 and len(new):
            log("Note: Simkl ignores plays that are already marked watched, so their existing dates are kept.")
    return totals


class Runner:
    def __init__(self) -> None:
        self.lock = threading.Lock()
        self.running = False
        self.lines: list[str] = []
        self.result: dict | None = None

    def log(self, msg: str) -> None:
        line = f"{time.strftime('%H:%M:%S')}  {msg}"
        with self.lock:
            self.lines.append(line)
            del self.lines[:-400]
        print(line, flush=True)

    def start(self, dry_run: bool) -> bool:
        with self.lock:
            if self.running:
                return False
            self.running = True
            self.lines = []
            self.result = None
        threading.Thread(target=self._run, args=(dry_run,), daemon=True).start()
        return True

    def _run(self, dry_run: bool) -> None:
        try:
            res = run_sync(dry_run, self.log)
            self.result = {"ok": True, "dry_run": dry_run, "plays": res["plays"]}
        except SyncError as e:
            self.log(f"ERROR: {e}")
            self.result = {"ok": False}
        except Exception:  # noqa: BLE001
            self.log("ERROR:\n" + traceback.format_exc())
            self.result = {"ok": False}
        finally:
            self.running = False


RUNNER = Runner()


# --------------------------------------------------------------------------
# Local web UI (127.0.0.1 only)
# --------------------------------------------------------------------------
def status_json() -> dict:
    cfg = get_config()
    tokens = load_json("tokens.json", {})
    with _auth_lock:
        auth = {k: dict(v) if v else None for k, v in AUTH.items()}
    return {
        "config": {"trakt_client_id": cfg.get("trakt_client_id", ""), "simkl_client_id": cfg.get("simkl_client_id", ""),
                   "has_trakt_secret": bool(cfg.get("trakt_client_secret"))},
        "connected": {"trakt": "trakt" in tokens, "simkl": "simkl" in tokens},
        "auth": auth,
        "sync": {"running": RUNNER.running, "log": list(RUNNER.lines), "result": RUNNER.result},
        "summary": SUMMARY,
    }


class Handler(http.server.BaseHTTPRequestHandler):
    server_version = "TraktSimklSync"

    def log_message(self, *args) -> None:  # keep the console clean
        pass

    def _host_ok(self) -> bool:
        return (self.headers.get("Host") or "").lower() in (f"127.0.0.1:{PORT}", f"localhost:{PORT}")

    def _send(self, code: int, body, ctype: str = "application/json") -> None:
        raw = body if isinstance(body, bytes) else json.dumps(body).encode()
        self.send_response(code)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(raw)))
        self.send_header("Cache-Control", "no-store")
        self.send_header("X-Content-Type-Options", "nosniff")
        self.end_headers()
        self.wfile.write(raw)

    def do_GET(self) -> None:
        if not self._host_ok():
            return self._send(403, {"error": "bad host"})
        if self.path in ("/", "/index.html"):
            return self._send(200, PAGE.encode("utf-8"), "text/html; charset=utf-8")
        if self.path == "/api/status":
            return self._send(200, status_json())
        self._send(404, {"error": "not found"})

    def do_POST(self) -> None:
        # The custom header can't be sent cross-site without a CORS preflight, which we never grant.
        if not self._host_ok() or self.headers.get("X-Requested-With") != "sync-app":
            return self._send(403, {"error": "forbidden"})
        try:
            n = min(int(self.headers.get("Content-Length") or 0), 65536)
            body = json.loads(self.rfile.read(n) or b"{}")
        except (ValueError, OSError):
            return self._send(400, {"error": "bad json"})
        p = self.path
        if p == "/api/config":
            cfg = get_config()
            for k in ("trakt_client_id", "simkl_client_id"):
                if isinstance(body.get(k), str):
                    cfg[k] = body[k].strip()
            if isinstance(body.get("trakt_client_secret"), str) and body["trakt_client_secret"].strip():
                cfg["trakt_client_secret"] = body["trakt_client_secret"].strip()
            save_json("config.json", cfg)
            return self._send(200, {"ok": True})
        if p in ("/api/auth/trakt", "/api/auth/simkl"):
            err = start_auth(p.rsplit("/", 1)[1])
            return self._send(200 if not err else 400, {"ok": not err, "error": err})
        if p in ("/api/disconnect/trakt", "/api/disconnect/simkl"):
            svc = p.rsplit("/", 1)[1]
            with _token_lock:
                tokens = load_json("tokens.json", {})
                tokens.pop(svc, None)
                save_json("tokens.json", tokens)
            with _auth_lock:
                _auth_gen[svc] += 1
                AUTH[svc] = None
            return self._send(200, {"ok": True})
        if p == "/api/sync":
            return self._send(200, {"ok": RUNNER.start(bool(body.get("dry_run")))})
        if p == "/api/reset":
            if RUNNER.running:
                return self._send(409, {"ok": False})
            st = load_json("state.json", {})
            st.update(synced_ids=[], last_sync=None, last_result=None)
            save_json("state.json", st)
            refresh_summary()
            return self._send(200, {"ok": True})
        self._send(404, {"error": "not found"})


PAGE = r"""<!doctype html>
<html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Trakt to Simkl sync</title>
<style>
:root{color-scheme:light dark;--bg:#f6f5f2;--fg:#1c1b19;--mut:#6b6860;--line:#d9d6cf;--panel:#fff;--acc:#1f4fd8;--accfg:#fff;--ok:#1b7a3d;--err:#b3261e;--log:#201f1c;--logfg:#e8e5dc}
@media(prefers-color-scheme:dark){:root{--bg:#171715;--fg:#ece9e1;--mut:#9b978c;--line:#34332f;--panel:#201f1d;--acc:#7da2ff;--accfg:#10131c;--ok:#5dc984;--err:#ff8a80;--log:#0f0f0e;--logfg:#d9d6cc}}
*{box-sizing:border-box}
body{margin:0;background:var(--bg);color:var(--fg);font:16px/1.5 system-ui,-apple-system,"Segoe UI",sans-serif}
main{max-width:46rem;margin:0 auto;padding:2rem 1.25rem 4rem}
h1{font-size:1.6rem;margin:0 0 .25rem;letter-spacing:-.01em}
.sub{color:var(--mut);margin:0 0 2rem}
section{border-top:1px solid var(--line);padding:1.5rem 0}
h2{font-size:1.05rem;margin:0 0 .9rem}
label{display:block;font-size:.9rem;color:var(--mut);margin:.7rem 0 .25rem}
input[type=text],input[type=password]{width:100%;padding:.55rem .7rem;border:1px solid var(--line);border-radius:6px;background:var(--panel);color:var(--fg);font:inherit}
button{font:inherit;padding:.55rem 1rem;border-radius:6px;border:1px solid var(--line);background:var(--panel);color:var(--fg);cursor:pointer}
button.primary{background:var(--acc);color:var(--accfg);border-color:var(--acc);font-weight:600}
button:disabled{opacity:.5;cursor:default}
:focus-visible{outline:2px solid var(--acc);outline-offset:2px}
.row{display:flex;gap:.6rem;align-items:center;flex-wrap:wrap;margin-top:.9rem}
.acct{display:flex;justify-content:space-between;align-items:center;gap:1rem;padding:.6rem 0;flex-wrap:wrap}
.acct+.acct{border-top:1px solid var(--line)}
.ok{color:var(--ok)}.err{color:var(--err)}.mut{color:var(--mut)}
.code{font:700 1.5rem/1.2 ui-monospace,Consolas,monospace;letter-spacing:.08em}
.pair{padding:.6rem .8rem;border:1px dashed var(--line);border-radius:6px;margin:.4rem 0 .2rem;width:100%}
#sync{font-size:1.15rem;padding:.8rem 2rem}
pre{background:var(--log);color:var(--logfg);padding:.9rem 1rem;border-radius:6px;min-height:9rem;max-height:22rem;overflow:auto;font:.82rem/1.45 ui-monospace,Consolas,monospace;white-space:pre-wrap;margin:1rem 0 0}
</style></head><body><main>
<h1>Trakt to Simkl sync</h1>
<p class="sub">Copies your Trakt watch history to Simkl with the original watch dates and times.</p>

<section><h2>API keys</h2>
<label for="tid">Trakt Client ID</label><input id="tid" type="text" autocomplete="off">
<label for="tsec">Trakt Client Secret <span id="tsecnote" class="mut"></span></label><input id="tsec" type="password" autocomplete="off">
<label for="sid">Simkl Client ID</label><input id="sid" type="text" autocomplete="off">
<div class="row"><button id="save">Save keys</button><span id="savemsg" class="mut"></span></div></section>

<section><h2>Accounts</h2>
<div class="acct"><div><strong>Trakt</strong> <span id="tstate" class="mut"></span><div id="tauth"></div></div>
<div class="row" style="margin:0"><button id="tcon">Connect Trakt</button><button id="tdis" hidden>Disconnect</button></div></div>
<div class="acct"><div><strong>Simkl</strong> <span id="sstate" class="mut"></span><div id="sauth"></div></div>
<div class="row" style="margin:0"><button id="scon">Connect Simkl</button><button id="sdis" hidden>Disconnect</button></div></div></section>

<section><h2>Sync</h2>
<div class="row" style="margin-top:0"><button id="sync" class="primary">Sync now</button>
<label style="margin:0;display:flex;gap:.4rem;align-items:center"><input id="dry" type="checkbox" checked> Preview only (change nothing)</label></div>
<p id="summary" class="mut"></p>
<pre id="log" aria-live="polite">Ready.</pre>
<div class="row"><button id="reset">Forget what was synced</button><span class="mut">Next sync will send everything again. Simkl skips plays it already has.</span></div></section>
</main>
<script>
const $=id=>document.getElementById(id);
let filled=false,last=null;
async function api(path,body){
  const opt=body===undefined?{}:{method:"POST",headers:{"Content-Type":"application/json","X-Requested-With":"sync-app"},body:JSON.stringify(body)};
  const r=await fetch(path,opt);return r.json();
}
function authBox(el,a){
  el.replaceChildren();
  if(!a)return;
  const p=document.createElement("div");p.className="pair";
  const m=document.createElement("div");m.textContent=a.message||"";
  m.className=a.state==="error"?"err":a.state==="done"?"ok":"mut";p.append(m);
  if(a.state==="pending"){
    const c=document.createElement("div");c.className="code";c.textContent=a.user_code;p.append(c);
    if(/^https:\/\//.test(a.url||"")){const l=document.createElement("a");l.href=a.url;l.target="_blank";l.rel="noopener";l.textContent=a.url;p.append(l);}
  }
  el.append(p);
}
function render(s){
  last=s;
  if(!filled){$("tid").value=s.config.trakt_client_id;$("sid").value=s.config.simkl_client_id;filled=true;}
  $("tsecnote").textContent=s.config.has_trakt_secret?"(saved - leave blank to keep)":"";
  for(const [k,ids] of [["trakt",["tstate","tcon","tdis","tauth"]],["simkl",["sstate","scon","sdis","sauth"]]]){
    const on=s.connected[k];
    $(ids[0]).textContent=on?"connected":"not connected";$(ids[0]).className=on?"ok":"mut";
    $(ids[1]).textContent=(on?"Reconnect ":"Connect ")+k[0].toUpperCase()+k.slice(1);
    $(ids[2]).hidden=!on;authBox($(ids[3]),s.auth[k]);
  }
  const run=s.sync.running;
  $("sync").disabled=run||!(s.connected.trakt&&s.connected.simkl);
  $("sync").textContent=run?"Working...":($("dry").checked?"Preview sync":"Sync now");
  $("reset").disabled=run;
  const m=s.summary,r=m.last_result;
  $("summary").textContent=m.last_sync?`Last sync ${m.last_sync}: ${r?r.added_movies:0} movies, ${r?r.added_episodes:0} episodes added. ${m.synced_count} plays tracked.`:"Never synced yet.";
  const lg=$("log"),stick=lg.scrollTop+lg.clientHeight>=lg.scrollHeight-20;
  if(s.sync.log.length){lg.textContent=s.sync.log.join("\n");if(stick)lg.scrollTop=lg.scrollHeight;}
}
async function tick(){try{render(await api("/api/status"));}catch(e){}}
$("save").onclick=async()=>{
  await api("/api/config",{trakt_client_id:$("tid").value,trakt_client_secret:$("tsec").value,simkl_client_id:$("sid").value});
  $("tsec").value="";$("savemsg").textContent="Saved.";setTimeout(()=>$("savemsg").textContent="",2500);tick();
};
for(const k of ["trakt","simkl"]){
  $(k[0]+"con").onclick=async()=>{const r=await api("/api/auth/"+k,{});if(!r.ok)alert(r.error);tick();};
  $(k[0]+"dis").onclick=async()=>{if(confirm("Disconnect "+k+"?")){await api("/api/disconnect/"+k,{});tick();}};
}
$("dry").onchange=()=>last&&render(last);
$("sync").onclick=async()=>{
  const dry=$("dry").checked;
  if(!dry&&!confirm("Send your Trakt history to Simkl now?"))return;
  await api("/api/sync",{dry_run:dry});tick();
};
$("reset").onclick=async()=>{if(confirm("Forget which plays were already synced?")){await api("/api/reset",{});tick();}};
tick();setInterval(tick,1000);
</script></body></html>
"""


# --------------------------------------------------------------------------
def main(argv: list[str]) -> int:
    refresh_summary()
    if argv[:1] == ["sync"]:
        try:
            run_sync("--dry-run" in argv, lambda m: print(f"{time.strftime('%H:%M:%S')}  {m}", flush=True))
            return 0
        except SyncError as e:
            print(f"ERROR: {e}", file=sys.stderr)
            return 1
    try:
        server = http.server.ThreadingHTTPServer(("127.0.0.1", PORT), Handler)
    except OSError as e:
        print(f"Could not open port {PORT}: {e}. Set SYNC_PORT to another number.", file=sys.stderr)
        return 1
    url = f"http://127.0.0.1:{PORT}/"
    print(f"Trakt to Simkl sync is running at {url}  (Ctrl+C to quit)")
    if "--no-browser" not in argv:
        threading.Timer(0.6, lambda: webbrowser.open(url)).start()
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        print("\nBye.")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
