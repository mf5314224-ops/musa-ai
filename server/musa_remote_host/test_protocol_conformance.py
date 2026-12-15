"""Protocol conformance tests for the musa.remote.v2 reference host.

Gemini Batch 1 f13 tests, adapted only by giving them the ``client``
fixture they assumed (plus SCHEMA_V2 / AUTH_HEADERS definitions).
Two extra tests at the end (marked ADDITION) cover the auth stub and
idempotency; they are not Gemini f13 text.

Run: python -m pytest server/musa_remote_host/test_protocol_conformance.py
Deps: fastapi, httpx, pytest (see requirements.txt). Free/local only.
The token below is a clearly test-only dummy, not a real secret.
"""

import base64
import os
import sys

os.environ.setdefault("MUSA_HOST_TOKEN", "test-only-dummy-token-not-a-secret")
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

import pytest
from fastapi.testclient import TestClient

import main
from main import SCHEMA_V2, app

AUTH_HEADERS = {"Authorization": "Bearer " + os.environ["MUSA_HOST_TOKEN"]}


@pytest.fixture()
def client():
    # Fresh in-memory sessions per test so seq assertions are exact.
    with main._SESSIONS_LOCK:
        main._SESSIONS.clear()
    main.REPLAY_STORE.clear()
    with TestClient(app) as test_client:
        yield test_client


def test_v2_web_dashboard_ui_serves_hmac_handshake_script(client):
    res = client.get("/ui")
    assert res.status_code == 200
    assert "HANDSHAKE_INIT" in res.text
    assert "canonicalJson" in res.text
    assert "SWITCH_TO_NATIVE_CHAT" in res.text


def test_v2_session_status_reports_seq(client):
    client.post(
        "/v2/sessions/s8/control",
        json={
            "schema": SCHEMA_V2,
            "session_id": "s8",
            "channel": "control",
            "type": "ping.check",
            "idempotency_key": "k-status-1",
            "payload": {},
        },
        headers=AUTH_HEADERS,
    )
    st = client.get("/v2/sessions/s8/status", headers=AUTH_HEADERS)
    assert st.status_code == 200
    assert st.json()["seq"] == 2


# --- ADDITION (not f13): auth stub fails closed without a Bearer token ---
def test_status_requires_auth(client):
    assert client.get("/v2/sessions/s8/status").status_code == 401
    assert client.get(
        "/v2/sessions/s8/status", headers={"Authorization": "Bearer wrong"}
    ).status_code == 401


# --- ADDITION (not f13): duplicate idempotency_key does not advance seq ---
def test_duplicate_control_is_idempotent(client):
    body = {
        "schema": SCHEMA_V2,
        "session_id": "s9",
        "channel": "control",
        "type": "ping.check",
        "idempotency_key": "k-dup-1",
        "payload": {},
    }
    first = client.post("/v2/sessions/s9/control", json=body, headers=AUTH_HEADERS)
    second = client.post("/v2/sessions/s9/control", json=body, headers=AUTH_HEADERS)
    assert first.json()["status"] == "completed"
    assert second.json().get("duplicate") is True
    st = client.get("/v2/sessions/s9/status", headers=AUTH_HEADERS)
    assert st.json()["seq"] == 2
    assert st.json()["cached_keys"] == 1


# --- Gemini Batch2 block 71: E2E replay (client fixture arg added) ---
def test_v2_e2e_replay_publish_fetch_and_viewer_keep_key_client_side(client):
    fake_ciphertext = base64.urlsafe_b64encode(b"0123456789ab_opaque_aes_gcm_bytes").decode().rstrip("=")
    pub = client.post(
        "/v2/replay",
        json={"schema": "musa.replay.v1", "payload_b64": fake_ciphertext, "ttl_seconds": 300},
        headers=AUTH_HEADERS,
    )
    assert pub.status_code == 200
    replay_id = pub.json()["replay_id"]

    fetched = client.get(f"/v2/replay/{replay_id}")
    assert fetched.status_code == 200
    assert fetched.json()["payload_b64"] == fake_ciphertext

    viewer = client.get(f"/replay/{replay_id}")
    assert viewer.status_code == 200
    assert "window.location.hash" in viewer.text
    assert "crypto.subtle.decrypt" in viewer.text
    assert "innerHTML" not in viewer.text

    # رفض حمولة تحتوي نصًا غير Base64URL أو محاولة تسريب مفتاح
    bad = client.post(
        "/v2/replay",
        json={"schema": "musa.replay.v1", "payload_b64": "bad#key=secret", "ttl_seconds": 300},
        headers=AUTH_HEADERS,
    )
    assert bad.status_code == 400
