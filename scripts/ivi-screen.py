#!/usr/bin/env python3
"""Local Mac browser preview that bridges the Galaxy remote relay to an IVI screen."""

from __future__ import annotations

import errno
import json
import re
import threading
import time
import webbrowser
from datetime import datetime
from collections import deque
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.error import HTTPError, URLError
from urllib.parse import parse_qs, urlparse
from urllib.request import Request, urlopen
from uuid import uuid4


HOST = "127.0.0.1"
PORT = 8766
PAIRING_ALPHABET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ"
PAIRING_CODE_LENGTH = 12
PAGE = Path(__file__).with_name("ivi-screen.html")
CAMERA_IMAGES = PAGE.parent.parent / "camera" / "images"
LOCK = threading.RLock()
STATE = {
    "base_url": "",
    "token": "",
    "last_phone_id": 0,
    "events": deque(maxlen=200),
    "error": "",
    "connected": False,
    "preview_visible": False,
}


def phone_request(path: str, timeout: float = 4.0) -> dict:
    with LOCK:
        base_url = STATE["base_url"]
        token = STATE["token"]
    if not base_url or not token:
        raise RuntimeError("Enter the phone relay address and pairing token.")
    request = Request(
        base_url + path,
        headers={"X-Lab-Token": token, "Accept": "application/json"},
    )
    with urlopen(request, timeout=timeout) as response:
        return json.loads(response.read().decode("utf-8"))


def poll_phone() -> None:
    while True:
        time.sleep(0.8)
        with LOCK:
            configured = bool(STATE["base_url"] and STATE["token"])
            after_id = STATE["last_phone_id"]
        if not configured:
            continue
        try:
            payload = phone_request(f"/api/events?after_id={after_id}")
            new_events = payload.get("events", [])
            return_to_preview = False
            with LOCK:
                for event in new_events:
                    event_id = int(event.get("id", 0))
                    if event_id <= STATE["last_phone_id"]:
                        continue
                    STATE["last_phone_id"] = event_id
                    kind = str(event.get("kind", "event"))
                    content = str(event.get("content", ""))
                    if kind == "control" and content in {"home", "back", "apps"} and not STATE["preview_visible"]:
                        return_to_preview = True
                    STATE["events"].append({
                        "id": event_id,
                        "kind": kind,
                        "content": content,
                        "file_name": str(event.get("file_name", "")),
                        "created_at": str(event.get("created_at", "")),
                    })
                STATE["connected"] = True
                STATE["error"] = ""
            if return_to_preview:
                webbrowser.open_new_tab(f"http://{HOST}:{PORT}/?resume=1")
        except Exception as error:  # The IVI screen remains open across Wi-Fi drops.
            with LOCK:
                STATE["connected"] = False
                STATE["error"] = str(error)[:240]


class Handler(BaseHTTPRequestHandler):
    server_version = "AAOS-IVI-Preview/0.1"

    def log_message(self, fmt: str, *args: object) -> None:
        # Avoid a noisy line for every browser poll. Never log headers or tokens.
        if args and str(args[0]).startswith("POST /api/connect"):
            super().log_message(fmt, *args)

    def do_GET(self) -> None:
        route = urlparse(self.path)
        if route.path == "/favicon.ico":
            self.send_response(204)
            self.end_headers()
            return
        if route.path == "/":
            try:
                page = PAGE.read_bytes()
            except OSError:
                self.send_error(500, "IVI preview page is missing")
                return
            self.send_response(200)
            self.send_header("Content-Type", "text/html; charset=utf-8")
            self.send_header("Content-Length", str(len(page)))
            self.send_header("Cache-Control", "no-store")
            self.end_headers()
            self.wfile.write(page)
            return
        if route.path == "/api/status":
            with LOCK:
                payload = {
                    "configured": bool(STATE["base_url"] and STATE["token"]),
                    "connected": STATE["connected"],
                    "error": STATE["error"],
                    "last_phone_id": STATE["last_phone_id"],
                }
            self.send_json(200, payload)
            return
        if route.path == "/api/events":
            after_id = parse_qs(route.query).get("after_id", ["0"])[0]
            try:
                cursor = max(0, int(after_id))
            except ValueError:
                self.send_json(400, {"error": "after_id must be a non-negative integer"})
                return
            with LOCK:
                events = [event for event in STATE["events"] if event["id"] > cursor]
            self.send_json(200, {"events": events})
            return
        self.send_error(404)

    def do_POST(self) -> None:
        route = urlparse(self.path).path
        if route == "/api/camera":
            try:
                length = int(self.headers.get("Content-Length", "0"))
                if not 1 <= length <= 12 * 1024 * 1024:
                    raise ValueError("Camera image is empty or larger than 12 MB.")
                if self.headers.get_content_type() != "image/jpeg":
                    raise ValueError("Camera uploads must be JPEG images.")
                image_data = self.rfile.read(length)
                if not image_data.startswith(b"\xff\xd8\xff"):
                    raise ValueError("The uploaded file is not a valid JPEG image.")
                CAMERA_IMAGES.mkdir(parents=True, exist_ok=True)
                filename = f"snapshot_{datetime.now().strftime('%Y%m%d_%H%M%S')}_{uuid4().hex[:8]}.jpg"
                (CAMERA_IMAGES / filename).write_bytes(image_data)
                self.send_json(201, {"saved": True, "file": filename})
            except (ValueError, OSError) as error:
                self.send_json(400, {"error": str(error)[:240]})
            return
        if route == "/api/visibility":
            try:
                length = int(self.headers.get("Content-Length", "0"))
                if not 1 <= length <= 256:
                    raise ValueError("invalid request size")
                payload = json.loads(self.rfile.read(length).decode("utf-8"))
                with LOCK:
                    STATE["preview_visible"] = bool(payload.get("visible", False))
                self.send_json(200, {"ok": True})
            except (ValueError, json.JSONDecodeError) as error:
                self.send_json(400, {"error": str(error)})
            return
        if route != "/api/connect":
            self.send_error(404)
            return
        try:
            length = int(self.headers.get("Content-Length", "0"))
            if not 1 <= length <= 4096:
                raise ValueError("invalid request size")
            payload = json.loads(self.rfile.read(length).decode("utf-8"))
            base_url = str(payload.get("base_url", "")).strip().rstrip("/")
            token = normalize_pairing_code(str(payload.get("token", "")).strip())
            parsed = urlparse(base_url)
            if parsed.scheme != "http" or not parsed.hostname or parsed.port != 8765:
                raise ValueError("Enter the phone address, for example http://192.168.1.20:8765")
            if not token or len(token) > 256:
                raise ValueError("Enter the pairing token shown on the phone")
            # Validate the token and relay before accepting the connection.
            request = Request(base_url + "/api/events?after_id=0", headers={"X-Lab-Token": token})
            with urlopen(request, timeout=5.0) as response:
                initial = json.loads(response.read().decode("utf-8"))
            latest_id = max((int(item.get("id", 0)) for item in initial.get("events", [])), default=0)
            with LOCK:
                STATE.update({
                    "base_url": base_url,
                    "token": token,
                    "last_phone_id": latest_id,
                    "events": deque(maxlen=200),
                    "error": "",
                    "connected": True,
                })
            self.send_json(200, {"connected": True})
        except (ValueError, json.JSONDecodeError, URLError, TimeoutError, RuntimeError) as error:
            self.send_json(400, {"error": connection_error_message(error)})
        except Exception as error:
            self.send_json(400, {"error": str(error)[:240]})

    def send_json(self, status: int, payload: dict) -> None:
        body = json.dumps(payload, separators=(",", ":")).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(body)


def normalize_pairing_code(value: str) -> str:
    compact = re.sub(r"[\s-]", "", value).upper()
    if len(compact) == PAIRING_CODE_LENGTH and all(char in PAIRING_ALPHABET for char in compact):
        return compact
    # Preserve legacy URL-safe tokens from older installed app builds.
    return value


def connection_error_message(error: Exception) -> str:
    if isinstance(error, HTTPError) and error.code == 401:
        return "The phone rejected this pairing code. Restart the phone relay, copy its current pairing info, and paste it again."
    reason = error.reason if isinstance(error, URLError) else error
    if isinstance(reason, (ConnectionRefusedError, OSError)) and getattr(reason, "errno", None) == errno.ECONNREFUSED:
        return "Connection refused. On the phone, tap Start phone relay and use its exact http://IP:8765 address. Keep both devices on the same Wi-Fi."
    if isinstance(reason, OSError) and getattr(reason, "errno", None) in {errno.EHOSTUNREACH, errno.ENETUNREACH}:
        return "The phone address is unreachable from this Mac. Reconnect both devices to the same private Wi-Fi, restart the phone relay, and paste its newly copied address and code. Check that the Wi-Fi allows devices to reach each other."
    if isinstance(error, TimeoutError) or isinstance(reason, TimeoutError):
        return "Connection timed out. Check that both devices are on the same Wi-Fi and that the phone relay is still running."
    return str(error)[:240]


if __name__ == "__main__":
    threading.Thread(target=poll_phone, name="phone-relay-poll", daemon=True).start()
    server = ThreadingHTTPServer((HOST, PORT), Handler)
    print(f"Mac IVI preview: http://{HOST}:{PORT}")
    print("Enter the phone relay address and token in the page. Press Ctrl+C to stop.")
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        print("\nStopping Mac IVI preview.")
    finally:
        server.server_close()
