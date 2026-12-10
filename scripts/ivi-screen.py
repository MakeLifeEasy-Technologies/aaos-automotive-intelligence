#!/usr/bin/env python3
"""Local Mac browser preview that bridges the Galaxy remote relay to an IVI screen."""

from __future__ import annotations

import errno
import atexit
import json
import re
import os
import socket
import subprocess
from concurrent.futures import ThreadPoolExecutor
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
    "last_local_id": 0,
    "events": deque(maxlen=200),
    "error": "",
    "connected": False,
    "preview_visible": False,
}
AGENT_LOCK = threading.Lock()
AGENT_PROCESS = None
AGENT_URL = ""
AGENT_EXECUTOR = ThreadPoolExecutor(max_workers=1, thread_name_prefix="local-agent")
LLAMA_SERVER = PAGE.parent.parent / ".runtime" / "llama-b13132" / "llama-server"


def stop_agent() -> None:
    if AGENT_PROCESS and AGENT_PROCESS.poll() is None:
        AGENT_PROCESS.terminate()


atexit.register(stop_agent)


def start_agent() -> str:
    """Start one local llama.cpp server and keep its model loaded between requests."""
    global AGENT_PROCESS, AGENT_URL
    model = Path(os.environ.get("AAOS_LAB_GGUF_PATH", str(Path.home() / "Downloads" / "Llama-3.2-3B-Instruct-BF16.gguf"))).expanduser()
    if not model.is_file():
        raise RuntimeError(f"Local GGUF not found at {model}. Set AAOS_LAB_GGUF_PATH before starting ivi-screen.py.")
    if not LLAMA_SERVER.is_file() or not os.access(LLAMA_SERVER, os.X_OK):
        raise RuntimeError(f"llama.cpp server not found at {LLAMA_SERVER}.")
    with AGENT_LOCK:
        if AGENT_PROCESS and AGENT_PROCESS.poll() is None and AGENT_URL:
            return AGENT_URL
        with socket.socket() as probe:
            probe.bind(("127.0.0.1", 0))
            port = probe.getsockname()[1]
        AGENT_PROCESS = subprocess.Popen(
            [str(LLAMA_SERVER), "-m", str(model), "--host", "127.0.0.1", "--port", str(port), "-c", "2048", "-ngl", os.environ.get("LLAMA_CPP_GPU_LAYERS", "0")],
            stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
        )
        AGENT_URL = f"http://127.0.0.1:{port}"
    deadline = time.monotonic() + 90
    while time.monotonic() < deadline:
        if AGENT_PROCESS.poll() is not None:
            raise RuntimeError("llama.cpp server exited while loading the model. Check the model path and available memory.")
        try:
            with urlopen(AGENT_URL + "/health", timeout=2):
                return AGENT_URL
        except Exception:
            time.sleep(1)
    raise RuntimeError("Timed out while loading the local model.")


def decide_request(text: str) -> dict:
    normalized = re.sub(r"\s+", " ", text).strip().lower()
    if re.fullmatch(r"(?:hi+|hello+|hey+|howdy)(?: there)?[!. ]*", normalized):
        return {"reply": "Hi! I can answer questions, open Maps or Spotify, change route options, or help find a destination.", "action": {"type": "none"}}
    if normalized in {"connected", "phone connected", "we are connected", "are we connected"}:
        return {"reply": "Yes, the phone remote is connected. What would you like me to do?", "action": {"type": "none"}}
    direct_route = re.fullmatch(
        r"\s*(?:(?:can|could|would)\s+you\s+(?:please\s+)?|please\s+)?"
        r"(?:navigate(?:\s+me)?\s+to|directions?\s+(?:to|for)|take\s+me\s+to|"
        r"give\s+me\s+directions?\s+to|show\s+me\s+directions?\s+to|"
        r"go\s+to|drive\s+to|route\s+to|how\s+do\s+i\s+get\s+to|how\s+to\s+reach)\s+"
        r"(.+?)\s*[.!?]*\s*",
        text, re.I,
    )
    if direct_route:
        destination = direct_route.group(1).strip().rstrip(".!?,;:")
        if destination:
            if destination.islower():
                destination = destination.title()
            return {
                "reply": f"I can show the route to {destination} here. Please confirm on the IVI screen.",
                "action": {"type": "navigate", "destination": destination[:200]},
            }
    base = start_agent()
    system = (
        "You are a cautious in-car assistant. Reply naturally and briefly to the driver's request. "
        "A greeting or casual message is not a navigation request. Ask for a place only when the driver clearly asks for directions but omits the place. "
        "This preview can show an in-page map centered on browser location, show a driving route to a named destination after confirmation, display a Spotify embedded player, and set toll/highway/ferry preferences. "
        "It does not provide live traffic, vehicle navigation integration, or vehicle-specific route data. Do not claim a real route is active in the car. "
        "Return only JSON with keys reply and action. action is one of: "
        '{"type":"none"}, {"type":"navigate","destination":"..."}, '
        '{"type":"open_app","app":"maps|spotify"}, '
        '{"type":"route_option","option":"tolls|highways|ferries","avoid":true|false}. '
        "Use navigate only when the user clearly asks for directions to a named place. Do not turn a greeting, generic question, or status message into navigation. Never claim an action was completed. "
        "Do not invent capabilities or provide JSON outside the requested object."
    )
    body = json.dumps({"model": "local", "messages": [{"role": "system", "content": system}, {"role": "user", "content": text[:2000]}], "temperature": 0.1, "max_tokens": 120, "stream": False}).encode()
    request = Request(base + "/v1/chat/completions", data=body, headers={"Content-Type": "application/json"})
    with urlopen(request, timeout=240) as response:
        raw = json.loads(response.read().decode())
    answer = raw["choices"][0]["message"]["content"].strip()
    match = re.search(r"\{.*\}", answer, re.S)
    if not match:
        raise RuntimeError("The local model returned an unreadable action. Please try asking another way.")
    value = json.loads(match.group(0))
    reply = str(value.get("reply", ""))[:400].strip()
    action = value.get("action", {})
    if not isinstance(action, dict):
        action = {"type": "none"}
    kind = action.get("type")
    if kind == "navigate":
        destination = str(action.get("destination", "")).strip()[:200]
        explicit_route = re.search(
            r"\b(?:(?:can|could|would)\s+you\s+)?(?:navigate(?:\s+me)?\s+to|"
            r"directions?\s+(?:to|for)|take\s+me\s+to|give\s+me\s+directions?\s+to|"
            r"show\s+me\s+directions?\s+to|go\s+to|drive\s+to|route\s+to|"
            r"how\s+do\s+i\s+get\s+to|how\s+to\s+reach)\s+", text, re.I)
        place_only = bool(re.fullmatch(r"[A-Z][A-Za-z.'-]*(?:\s+[A-Z][A-Za-z.'-]*){0,4}", text.strip()))
        if destination and (explicit_route or place_only):
            action = {"type": "navigate", "destination": destination}
        else:
            action = {"type": "none"}
            if re.search(r"\b(navigat|direction|transport|route|location|traffic)\b", reply, re.I):
                reply = "I can help with a clear request like ‘directions to Chennai’. I can also open Maps or Spotify, or answer a question."
    elif kind == "open_app" and action.get("app") in {"maps", "spotify"}:
        action = {"type": "open_app", "app": action["app"]}
    elif kind == "route_option" and action.get("option") in {"tolls", "highways", "ferries"} and isinstance(action.get("avoid"), bool):
        action = {"type": "route_option", "option": action["option"], "avoid": action["avoid"]}
    else:
        action = {"type": "none"}
    if action["type"] == "none" and re.search(r"(?:navigat|direction|maps?).{0,40}not available|not available.{0,40}(?:navigat|direction|maps?)|what mode of transport|specify the mode of transport|vehicle navigation", reply, re.I):
        reply = "I can help with a clear request like ‘directions to Chennai’. I can also open Maps or Spotify, change route options, or answer a question."
    if action["type"] == "navigate":
        reply = f"I can show the route to {action['destination']} here. Please confirm on the IVI screen."
    elif action["type"] == "open_app":
        reply = f"I’ll show {'the map' if action['app'] == 'maps' else 'Spotify'} here in the IVI page."
    elif action["type"] == "route_option":
        verb = "avoid" if action["avoid"] else "allow"
        reply = f"Okay, I’ll {verb} {action['option']}."
    return {"reply": reply or "I’m not sure what action you want. Could you rephrase that?", "action": action}


def append_local_event(kind: str, content: str, **extra: object) -> dict:
    with LOCK:
        STATE["last_local_id"] += 1
        event = {"id": STATE["last_local_id"], "kind": kind, "content": content, **extra}
        STATE["events"].append(event)
        return event


def send_agent_reply(request_id: int, reply: str) -> None:
    try:
        body = json.dumps({"request_id": request_id, "reply": reply}).encode()
        with LOCK:
            url, token = STATE["base_url"], STATE["token"]
        request = Request(url + "/api/agent/replies", data=body, headers={"X-Lab-Token": token, "Content-Type": "application/json"})
        with urlopen(request, timeout=5):
            pass
    except Exception:
        pass


def handle_driver_request(event: dict) -> None:
    event_id = int(event.get("id", 0))
    text = str(event.get("content", ""))[:2000]
    append_local_event("driver_request", text, request_id=event_id)
    def work() -> None:
        try:
            result = decide_request(text)
        except Exception as error:
            result = {"reply": f"I can’t reach the local assistant right now: {str(error)[:220]}", "action": {"type": "none"}}
        append_local_event("agent_result", text, request_id=event_id, reply=result["reply"], action=result["action"])
        send_agent_reply(event_id, result["reply"])
    AGENT_EXECUTOR.submit(work)


def phone_request(path: str, timeout: float = 10.0) -> dict:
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
                    if kind == "assistant":
                        continue
                    if kind == "text":
                        handle_driver_request(event)
                        continue
                    STATE["last_local_id"] += 1
                    STATE["events"].append({
                        "id": STATE["last_local_id"],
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
                if isinstance(error, (TimeoutError, socket.timeout)):
                    STATE["error"] = "Phone relay timed out. Keep the phone app open and both devices on the same Wi‑Fi."
                else:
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
                    "last_event_id": STATE["last_local_id"],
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
        if route == "/api/agent/replies":
            try:
                length = int(self.headers.get("Content-Length", "0"))
                if not 1 <= length <= 4096:
                    raise ValueError("invalid reply size")
                payload = json.loads(self.rfile.read(length).decode("utf-8"))
                reply = str(payload.get("reply", "")).strip()
                if not reply or len(reply) > 400:
                    raise ValueError("reply must contain 1 to 400 characters")
                with LOCK:
                    base_url, token = STATE["base_url"], STATE["token"]
                if not base_url or not token or self.headers.get("X-Lab-Token") != token:
                    self.send_json(401, {"error": "pairing token required"})
                    return
                body = json.dumps({"request_id": int(payload.get("request_id", 0)), "reply": reply}).encode()
                request = Request(base_url + "/api/agent/replies", data=body, headers={"X-Lab-Token": token, "Content-Type": "application/json"})
                with urlopen(request, timeout=5) as response:
                    self.send_json(200, json.loads(response.read().decode()))
            except (ValueError, json.JSONDecodeError, URLError, TimeoutError) as error:
                self.send_json(400, {"error": str(error)[:240]})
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
