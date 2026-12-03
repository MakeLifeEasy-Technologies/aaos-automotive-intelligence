#!/usr/bin/env python3
"""Development-only local relay for the AAOS remote/IVI prototype."""

from __future__ import annotations

import json
import os
import secrets
import sqlite3
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs, urlparse


PORT = int(os.environ.get("AAOS_RELAY_PORT", "8765"))
TOKEN = os.environ.get("AAOS_LAB_TOKEN") or secrets.token_urlsafe(24)
DATA_ROOT = Path(
    os.environ.get("AAOS_DATA_ROOT", Path(__file__).resolve().parents[1] / ".runtime")
).expanduser().resolve()
VOICE_ROOT = DATA_ROOT / "voice"
DB_PATH = DATA_ROOT / "events.sqlite3"
MAX_JSON_BYTES = 16 * 1024
MAX_AUDIO_BYTES = 15 * 1024 * 1024
PAIRING_ALPHABET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ"
PAIRING_CODE_LENGTH = 12

DATA_ROOT.mkdir(parents=True, exist_ok=True)
VOICE_ROOT.mkdir(parents=True, exist_ok=True)


def initialize_database() -> None:
    with sqlite3.connect(DB_PATH) as db:
        db.execute(
            """CREATE TABLE IF NOT EXISTS events (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                created_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP,
                kind TEXT NOT NULL,
                content TEXT NOT NULL DEFAULT '',
                file_name TEXT NOT NULL DEFAULT ''
            )"""
        )


def normalize_pairing_code(value: str) -> str:
    compact = "".join(character for character in value if not character.isspace() and character != "-").upper()
    if len(compact) == PAIRING_CODE_LENGTH and all(character in PAIRING_ALPHABET for character in compact):
        return compact
    return value


class RelayHandler(BaseHTTPRequestHandler):
    server_version = "AAOSLabRelay/0.1"

    def log_message(self, format: str, *args: object) -> None:
        # Do not log request bodies, tokens, or uploaded audio metadata.
        super().log_message(format, *args)

    def _json(self, status: int, payload: dict[str, object]) -> None:
        body = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(body)

    def _authorized(self) -> bool:
        supplied = self.headers.get("X-Lab-Token", "")
        if secrets.compare_digest(normalize_pairing_code(supplied), normalize_pairing_code(TOKEN)):
            return True
        self._json(401, {"error": "pairing token is missing or incorrect"})
        return False

    def do_GET(self) -> None:  # noqa: N802 - BaseHTTPRequestHandler API
        parsed = urlparse(self.path)
        if parsed.path == "/health":
            self._json(200, {"status": "ready", "service": "aaos-lab-relay", "version": "0.1"})
            return

        if parsed.path != "/api/events":
            self._json(404, {"error": "not found"})
            return
        if not self._authorized():
            return

        query = parse_qs(parsed.query)
        try:
            after_id = max(0, int(query.get("after_id", ["0"])[0]))
        except ValueError:
            self._json(400, {"error": "after_id must be an integer"})
            return

        with sqlite3.connect(DB_PATH) as db:
            db.row_factory = sqlite3.Row
            rows = db.execute(
                "SELECT id, created_at, kind, content, file_name "
                "FROM events WHERE id > ? ORDER BY id LIMIT 100",
                (after_id,),
            ).fetchall()

        self._json(200, {"events": [dict(row) for row in rows]})

    def do_POST(self) -> None:  # noqa: N802 - BaseHTTPRequestHandler API
        parsed = urlparse(self.path)
        if parsed.path not in ("/api/commands", "/api/voice"):
            self._json(404, {"error": "not found"})
            return
        if not self._authorized():
            return

        try:
            content_length = int(self.headers.get("Content-Length", "-1"))
        except ValueError:
            self._json(400, {"error": "invalid content length"})
            return

        if parsed.path == "/api/commands":
            self._save_command(content_length)
        else:
            self._save_voice(content_length)

    def _save_command(self, content_length: int) -> None:
        if content_length < 0 or content_length > MAX_JSON_BYTES:
            self._json(413, {"error": "command payload is too large"})
            return
        try:
            payload = json.loads(self.rfile.read(content_length))
        except (json.JSONDecodeError, UnicodeDecodeError):
            self._json(400, {"error": "body must be JSON"})
            return

        text = payload.get("text") if isinstance(payload, dict) else None
        if not isinstance(text, str) or not text.strip() or len(text) > 2000:
            self._json(400, {"error": "text must contain 1 to 2000 characters"})
            return

        event_id = self._insert_event("text", text.strip(), "")
        self._json(201, {"accepted": True, "event_id": event_id})

    def _save_voice(self, content_length: int) -> None:
        media_type = self.headers.get("Content-Type", "").split(";", 1)[0].lower()
        if media_type not in ("audio/mp4", "audio/m4a", "application/octet-stream"):
            self._json(415, {"error": "expected an MP4/M4A audio recording"})
            return
        if content_length <= 0 or content_length > MAX_AUDIO_BYTES:
            self._json(413, {"error": "audio must be between 1 byte and 15 MiB"})
            return

        file_name = f"voice-{time.time_ns()}.m4a"
        destination = VOICE_ROOT / file_name
        remaining = content_length
        try:
            with destination.open("xb") as audio_file:
                while remaining:
                    block = self.rfile.read(min(64 * 1024, remaining))
                    if not block:
                        raise OSError("upload ended before declared content length")
                    audio_file.write(block)
                    remaining -= len(block)
        except OSError:
            destination.unlink(missing_ok=True)
            self._json(400, {"error": "could not save complete audio recording"})
            return

        event_id = self._insert_event("voice", "", file_name)
        self._json(201, {"accepted": True, "event_id": event_id, "file_name": file_name})

    @staticmethod
    def _insert_event(kind: str, content: str, file_name: str) -> int:
        with sqlite3.connect(DB_PATH) as db:
            cursor = db.execute(
                "INSERT INTO events(kind, content, file_name) VALUES (?, ?, ?)",
                (kind, content, file_name),
            )
            return int(cursor.lastrowid)


def main() -> None:
    initialize_database()
    server = ThreadingHTTPServer(("0.0.0.0", PORT), RelayHandler)
    print("AAOS Lab relay (development only)")
    print(f"Data directory: {DATA_ROOT}")
    print(f"Listening on port: {PORT}")
    print(f"Pairing token: {TOKEN}")
    print("Health check: http://127.0.0.1:%d/health" % PORT)
    print("Keep this server on a trusted local network; traffic is not encrypted.")
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        print("\nStopping relay.")
    finally:
        server.server_close()


if __name__ == "__main__":
    main()
