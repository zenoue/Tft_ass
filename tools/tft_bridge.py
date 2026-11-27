#!/usr/bin/env python3
"""Claude Code <-> TFT assistant app: read the TFT board recognised on the phone.

The phone runs a small on-device model that classifies each of the 28 board hexes and 9 bench slots.
Transport and "locked link" are the same as Claude-Code-Bridge-ADB: a 127.0.0.1 server in the app,
a localhost.run tunnel, the tunnel URL published (HMAC-signed) under a secret ntfy.sh topic, and every
request HMAC-SHA256 signed with a password that never crosses the network.

Environment (from "Sao chép cho Claude Code" in the app):
  TFT_BRIDGE_ID        fixed address (tft-xxxx), the ntfy.sh topic carrying the current tunnel URL
  TFT_BRIDGE_PASSWORD  shared password; only used to sign requests
  TFT_BRIDGE_URL       optional: current tunnel URL, used if the lookup fails
  TFT_BRIDGE_TIMEOUT   seconds per request (default 60)

Usage:
  tft_bridge.py ping                      # app alive? capture on? model + calibration?
  tft_bridge.py state                     # last recognised board (JSON)
  tft_bridge.py scan                      # capture now and recognise (JSON)
  tft_bridge.py watch [SECONDS]           # print the board each time it changes (default every 5 s)
  tft_bridge.py screenshot FILE.jpg [EDGE]   # current screen, longest edge EDGE px (default 960)
  tft_bridge.py crops DIR [board|bench]   # save slot crops DIR/<timestamp>_<slot>.jpg for labelling
  tft_bridge.py layout                    # current calibration (normalised coordinates)
  tft_bridge.py calibrate FILE.json       # set calibration: {"rows":[[[x,y],[x,y]] x4], "bench":[[x,y],[x,y]]}
  tft_bridge.py install-model MODEL_URL MODEL_SHA256 LABELS_URL LABELS_SHA256 [VERSION]
  tft_bridge.py auto-scan on|off
  tft_bridge.py log                       # the bridge log shown in the app
  tft_bridge.py url                       # current tunnel URL

Board JSON: board[] items {slot, row 1..4 (1 = nearest the opponent), col 1..7 (1 = left), unit,
stars?, conf}; bench[] items {slot, col 1..9, unit, stars?, conf}. Empty slots are omitted; low
confidence slots have unit "unknown" plus "guess".
Python 3 standard library only.
"""
import base64
import gzip
import hashlib
import hmac
import http.client
import json
import os
import secrets
import sys
import time
import urllib.error
import urllib.request

BRIDGE_ID = os.environ.get("TFT_BRIDGE_ID", "").strip()
PASSWORD = os.environ.get("TFT_BRIDGE_PASSWORD", "")
DIRECT_URL = os.environ.get("TFT_BRIDGE_URL", "").strip().rstrip("/")
RENDEZVOUS = os.environ.get("TFT_BRIDGE_RENDEZVOUS", "https://ntfy.sh").rstrip("/")
TIMEOUT = float(os.environ.get("TFT_BRIDGE_TIMEOUT", "60"))
UA = "tft-bridge/1.0"
CACHE_DIR = os.path.join(os.environ.get("XDG_CACHE_HOME") or os.path.expanduser("~/.cache"), "tft-bridge")

APP_ERRORS = {-2: "wrong password", -5: "clock skew > 5 min", -6: "duplicate request",
              -7: "no screen capture (turn the overlay on in the app)",
              -8: "not ready (no model installed, not calibrated, or no scan yet)", -9: "bad request"}


class BridgeError(Exception):
    pass


class Unreachable(BridgeError):
    """The tunnel URL did not answer; the request did not reach the app."""


def die(m, code=1):
    print(f"Error: {m}", file=sys.stderr)
    sys.exit(code)


# ───────── fixed address -> current tunnel URL ─────────

def _sign_pointer(ts, url):
    return hmac.new(PASSWORD.encode(), f"ptr\n{ts}\n{url}".encode(), hashlib.sha256).hexdigest()


def _cache_file():
    return os.path.join(CACHE_DIR, f"{BRIDGE_ID}.url")


def _cached_url():
    try:
        with open(_cache_file()) as f:
            return f.read().strip() or None
    except OSError:
        return None


def _store_url(url):
    try:
        os.makedirs(CACHE_DIR, exist_ok=True)
        with open(_cache_file(), "w") as f:
            f.write(url)
    except OSError:
        pass


def lookup():
    """Newest correctly signed tunnel URL published under BRIDGE_ID, or None."""
    req = urllib.request.Request(f"{RENDEZVOUS}/{BRIDGE_ID}/json?poll=1&since=all", headers={"User-Agent": UA})
    with urllib.request.urlopen(req, timeout=20) as resp:
        text = resp.read().decode(errors="replace")
    best_ts, best = -1, None
    for line in text.splitlines():
        try:
            ev = json.loads(line)
            if ev.get("event") != "message":
                continue
            rec = json.loads(ev.get("message", ""))
            url, ts, sig = rec["url"], int(rec["ts"]), rec["sig"]
        except (ValueError, KeyError, TypeError):
            continue
        if hmac.compare_digest(_sign_pointer(ts, url), str(sig)) and ts > best_ts:
            best_ts, best = ts, url.rstrip("/")
    return best


def candidates():
    """Tunnel URLs to try, in order; the lookup only happens when the earlier ones fail."""
    seen = []

    def emit(url):
        if url and url not in seen:
            seen.append(url)
            return True
        return False

    if BRIDGE_ID:
        cached = _cached_url()
        if emit(cached):
            yield cached
        try:
            found = lookup()
        except Exception as e:  # rendezvous unreachable: fall through to BRIDGE_URL
            found = None
            print(f"(fixed address lookup failed: {e})", file=sys.stderr)
        if emit(found):
            yield found
    if emit(DIRECT_URL):
        yield DIRECT_URL


# ───────── protocol ─────────

def _signed(typ, cmd, timeout):
    seq = int(time.time() * 1000)
    nonce = secrets.token_hex(12)
    msg = f"{seq}\n{seq}\n{typ}\n{nonce}\n{cmd}".encode()
    sig = hmac.new(PASSWORD.encode(), msg, hashlib.sha256).hexdigest()
    # the app stops the command before the HTTP request times out
    return {"seq": seq, "ts": seq, "type": typ, "cmd": cmd, "nonce": nonce, "sig": sig,
            "timeout": int(max(1, timeout - 5) * 1000)}


def _post(base, data, timeout):
    """POST one signed request. Raises Unreachable when it certainly did not reach the app."""
    req = urllib.request.Request(f"{base}/cmd", data=data, method="POST",
                                 headers={"Content-Type": "application/json", "User-Agent": UA,
                                          "Accept-Encoding": "gzip"})
    try:
        with urllib.request.urlopen(req, timeout=timeout + 10) as resp:
            d = json.loads(_body(resp).decode())
        if not isinstance(d, dict) or "exit" not in d:
            raise ValueError("not a bridge reply")
        return d
    except urllib.error.HTTPError as e:
        txt = _body(e).decode(errors="replace")
        try:
            d = json.loads(txt)
        except ValueError:
            d = None
        if isinstance(d, dict) and "exit" in d:
            return d  # the app answered (bad signature, replay, ...)
        # anything else comes from the tunnel provider: no such tunnel / app offline
        raise Unreachable(f"HTTP {e.code} from {base}: {txt[:120].strip()}")
    except http.client.IncompleteRead as e:
        # the command ran; only the reply was cut by the tunnel -> do not resend
        raise BridgeError(f"reply cut off by the tunnel after {len(e.partial)} bytes; "
                          "use less output (e.g. | head, | tail, > file) and retry")
    except ValueError as e:
        # some other server answers on this (stale) URL
        raise Unreachable(f"{base}: {e}")
    except (urllib.error.URLError, OSError) as e:
        if isinstance(e, TimeoutError) or isinstance(getattr(e, "reason", None), TimeoutError):
            # do not fail over: the command may still be running on the phone
            raise BridgeError(f"no response from {base} within {int(timeout + 10)}s")
        raise Unreachable(f"{base}: {e}")


def _body(resp):
    raw = resp.read()
    if resp.headers.get("Content-Encoding", "").lower() == "gzip":
        raw = gzip.decompress(raw)
    return raw


def call(typ, cmd="", timeout=None):
    """Send a command; returns (exit, output, next). Raises BridgeError."""
    timeout = timeout or TIMEOUT
    # One signed body for all attempts: if an attempt did reach the app, the app rejects the
    # repeated nonce instead of running the command twice.
    data = json.dumps(_signed(typ, cmd, timeout)).encode()
    errors = []
    for base in candidates():
        try:
            d = _post(base, data, timeout)
        except Unreachable as e:
            errors.append(str(e))
            continue
        if BRIDGE_ID:
            _store_url(base)
        return d.get("exit"), d.get("output", ""), d.get("next")
    if errors:
        raise BridgeError("; ".join(errors[-2:]) + " - no reachable tunnel; is the bridge on in the TFT app?")
    if BRIDGE_ID:
        raise BridgeError(f"no tunnel address published under {BRIDGE_ID} yet (the app has not posted to "
                          f"{RENDEZVOUS}); check 'Cầu nối Claude Code' in the app settings, or set TFT_BRIDGE_URL")
    raise BridgeError("set TFT_BRIDGE_ID and TFT_BRIDGE_PASSWORD (from \"Sao chép cho Claude Code\" in the app)")


def send(typ, cmd="", timeout=None):
    """Run one request; exits with a message on transport errors or app-side errors."""
    try:
        code, out, _ = call(typ, cmd, timeout)
    except BridgeError as e:
        die(str(e))
    if code != 0:
        note = APP_ERRORS.get(code, "error")
        die(f"[exit {code}: {note}] {out}")
    return out


def send_json(typ, cmd="", timeout=None):
    return json.loads(send(typ, cmd, timeout))


def board_text(s):
    def item(o):
        stars = f" {o['stars']}*" if "stars" in o else ""
        guess = f" (guess {o['guess']})" if "guess" in o else ""
        return f"{o['slot']}:{o['unit']}{stars}{guess}"
    board = sorted(s.get("board", []), key=lambda o: (o["row"], o["col"]))
    bench = sorted(s.get("bench", []), key=lambda o: o["col"])
    return (f"board: {', '.join(map(item, board)) or 'empty'}\n"
            f"bench: {', '.join(map(item, bench)) or 'empty'}")


def cmd_ping(_):
    print(json.dumps(send_json("ping", timeout=20), indent=2, ensure_ascii=False))


def cmd_state(_):
    print(json.dumps(send_json("state", timeout=20), indent=2, ensure_ascii=False))


def cmd_scan(_):
    print(json.dumps(send_json("scan"), indent=2, ensure_ascii=False))


def cmd_watch(args):
    every = float(args[0]) if args else 5.0
    last = None
    try:
        while True:
            try:
                code, out, _ = call("state", "", 20)
            except BridgeError as e:
                print(f"(unreachable: {e})", file=sys.stderr)
                time.sleep(every)
                continue
            if code == 0:
                s = json.loads(out)
                key = json.dumps([s.get("board"), s.get("bench")], sort_keys=True)
                if key != last:
                    last = key
                    print(time.strftime("%H:%M:%S"), board_text(s).replace("\n", " | "), flush=True)
            time.sleep(every)
    except KeyboardInterrupt:
        pass


def cmd_screenshot(args):
    if not args:
        die("usage: screenshot FILE.jpg [EDGE]")
    d = send_json("screenshot", args[1] if len(args) > 1 else "")
    with open(args[0], "wb") as f:
        f.write(base64.b64decode(d["jpeg"]))
    print(f"{args[0]} (screen {d['w']}x{d['h']})")


def cmd_crops(args):
    if not args:
        die("usage: crops DIR [board|bench]")
    d = send_json("crops", args[1] if len(args) > 1 else "", timeout=max(TIMEOUT, 120))
    os.makedirs(args[0], exist_ok=True)
    for c in d["crops"]:
        path = os.path.join(args[0], f"{d['ts']}_{c['slot']}.jpg")
        with open(path, "wb") as f:
            f.write(base64.b64decode(c["jpeg"]))
    print(f"{len(d['crops'])} crops -> {args[0]}")


def cmd_layout(_):
    print(json.dumps(send_json("layout", timeout=20), indent=2))


def cmd_calibrate(args):
    if not args:
        die("usage: calibrate FILE.json")
    with open(args[0]) as f:
        layout = json.load(f)
    print(send("calibrate", json.dumps(layout), timeout=20))


def cmd_install_model(args):
    if len(args) < 4:
        die("usage: install-model MODEL_URL MODEL_SHA256 LABELS_URL LABELS_SHA256 [VERSION]")
    o = {"model_url": args[0], "model_sha256": args[1], "labels_url": args[2], "labels_sha256": args[3],
         "version": args[4] if len(args) > 4 else time.strftime("%Y%m%d-%H%M")}
    print(send("install_model", json.dumps(o), timeout=max(TIMEOUT, 180)))


def cmd_auto_scan(args):
    print(send("auto_scan", args[0] if args else "on", timeout=20))


def cmd_log(_):
    print(send("log", timeout=20))


def cmd_url(_):
    for base in candidates():
        print(base)
        return
    die(f"no tunnel URL known (nothing published under {BRIDGE_ID or '-'} yet)")


COMMANDS = {"ping": cmd_ping, "state": cmd_state, "scan": cmd_scan, "watch": cmd_watch,
            "screenshot": cmd_screenshot, "crops": cmd_crops, "layout": cmd_layout,
            "calibrate": cmd_calibrate, "install-model": cmd_install_model, "auto-scan": cmd_auto_scan,
            "log": cmd_log, "url": cmd_url}


def main():
    if len(sys.argv) < 2 or sys.argv[1] in ("-h", "--help", "help"):
        print(__doc__)
        return
    fn = COMMANDS.get(sys.argv[1])
    if not fn:
        die(f"unknown command {sys.argv[1]!r}; see --help")
    if not PASSWORD and sys.argv[1] != "url":
        die("TFT_BRIDGE_PASSWORD is not set")
    fn(sys.argv[2:])


if __name__ == "__main__":
    main()
