"""Musa AI remote host — NEW minimal-but-real reference implementation.

Gemini Batch 1 (blocks f9/f10): no existing ``server/musa_remote_host``
was found anywhere in the workspace, so this file creates the reference
host from scratch around Gemini's verbatim ``/ui`` dashboard and
``/v2/sessions/{session_id}/status`` endpoint (f10), plus the small
supporting surface those snippets and the f13 tests / f14 CI step
require:

- ``verify_auth`` / ``get_session`` (referenced by f10, defined here)
- ``POST /v2/sessions/{session_id}/control`` (f13 test + f14 CI curl;
  one accepted control message moves ``seq`` 1 -> 2)
- ``GET /v1/health`` (f14 CI curl, Bearer-authenticated)

Scope / honesty: in-memory sessions only, no persistence, no task
execution engine — a local/CI reference host for protocol conformance,
not a production server. Free/local only; deps in requirements.txt
(fastapi, uvicorn; httpx/pytest for tests).

Auth: Bearer token read per-request from the ``MUSA_HOST_TOKEN``
environment variable (never hardcoded). If the variable is unset the
host fails closed with 503. ``/ui`` itself is unauthenticated HTML; the
HMAC key reaches it only via the app's HANDSHAKE_INIT postMessage, as
in Gemini's f10 script.
"""

from __future__ import annotations

import os
import re
import secrets
import time
import threading
from dataclasses import dataclass, field
from typing import Any, Dict, Optional

from fastapi import Depends, FastAPI, Header, HTTPException, Request
from fastapi.responses import HTMLResponse, StreamingResponse  # f9 (StreamingResponse reserved for streaming endpoints)
from pydantic import BaseModel, Field

SCHEMA_V2 = "musa.remote.v2"

# Batch2 (block 65 references it; defined here): reject payloads that look
# like leaked credentials. Pure Base64URL ciphertext cannot contain these
# markers (no "=", ":", or spaces), so no false positives on real payloads.
SECRET_REDACT_RE = re.compile(
    r"(?i)(bearer\s+\S+|api[_-]?key\s*[:=]|password\s*[:=]|secret\s*[:=]|-----BEGIN)"
)

app = FastAPI(title="Musa AI Remote Host (reference)", version="2.0.0")

_SESSION_ID_RE = re.compile(r"^[A-Za-z0-9._-]{1,128}$")


@dataclass
class Session:
    session_id: str
    # seq starts at 1 (session creation / handshake); each newly
    # accepted (non-duplicate) control message increments it, so the
    # first control POST reports seq == 2 (f13 expectation).
    seq: int = 1
    idempotency_cache: Dict[str, Dict[str, Any]] = field(default_factory=dict)
    active_task_key: Optional[str] = None


_SESSIONS: Dict[str, Session] = {}
_SESSIONS_LOCK = threading.Lock()


def get_session(session_id: str) -> Session:
    """Return the session, creating it on first use (f13 posts control
    to a fresh session id without a prior create call)."""
    if not _SESSION_ID_RE.match(session_id or ""):
        raise HTTPException(status_code=400, detail="invalid session_id")
    with _SESSIONS_LOCK:
        session = _SESSIONS.get(session_id)
        if session is None:
            session = Session(session_id=session_id)
            _SESSIONS[session_id] = session
        return session


def verify_auth(authorization: Optional[str] = Header(default=None)) -> str:
    """Bearer-token auth against MUSA_HOST_TOKEN (env only, fail closed)."""
    expected = os.environ.get("MUSA_HOST_TOKEN", "")
    if not expected:
        raise HTTPException(status_code=503, detail="MUSA_HOST_TOKEN not configured")
    scheme, _, token = (authorization or "").partition(" ")
    if scheme.lower() != "bearer" or not token or not secrets.compare_digest(token, expected):
        raise HTTPException(status_code=401, detail="unauthorized")
    return "authenticated"


@app.get("/v1/health")
def v1_health(_: str = Depends(verify_auth)) -> Dict[str, Any]:
    return {"ok": True, "schema": SCHEMA_V2, "service": "musa_remote_host"}


@app.post("/v2/sessions/{session_id}/control")
async def v2_session_control(
    session_id: str,
    request: Request,
    _: str = Depends(verify_auth),
    idempotency_key_header: Optional[str] = Header(default=None, alias="Idempotency-Key"),
) -> Dict[str, Any]:
    """Accept one musa.remote.v2 control message, idempotently.

    A repeated idempotency_key returns the cached response (marked
    ``duplicate``) without advancing ``seq``.
    """
    try:
        body = await request.json()
    except Exception:
        raise HTTPException(status_code=400, detail="invalid JSON body")
    if not isinstance(body, dict):
        raise HTTPException(status_code=400, detail="JSON object body required")
    if body.get("schema") not in (None, SCHEMA_V2):
        raise HTTPException(status_code=400, detail="unsupported schema")
    if body.get("session_id") not in (None, session_id):
        raise HTTPException(status_code=400, detail="session_id mismatch")
    msg_type = body.get("type")
    if not isinstance(msg_type, str) or not msg_type:
        raise HTTPException(status_code=400, detail="type required")

    session = get_session(session_id)
    key = body.get("idempotency_key") or idempotency_key_header
    with _SESSIONS_LOCK:
        if key and key in session.idempotency_cache:
            cached = dict(session.idempotency_cache[key])
            cached["duplicate"] = True
            return cached
        session.seq += 1
        session.active_task_key = key
        response: Dict[str, Any] = {
            "ok": True,
            "schema": SCHEMA_V2,
            "session_id": session.session_id,
            "channel": body.get("channel", "control"),
            "type": msg_type,
            "status": "completed",
            "seq": session.seq,
            "idempotency_key": key,
            "result": {"pong": True} if msg_type == "ping.check" else {},
        }
        if key:
            session.idempotency_cache[key] = dict(response)
        session.active_task_key = None
        return response


# --- Gemini f10 verbatim below: /v2/sessions/{id}/status + /ui ---
@app.get("/v2/sessions/{session_id}/status")
def v2_session_status(session_id: str, _: str = Depends(verify_auth)) -> Dict[str, Any]:
    s = get_session(session_id)
    return {
        "ok": True,
        "schema": SCHEMA_V2,
        "session_id": s.session_id,
        "seq": s.seq,
        "cached_keys": len(s.idempotency_cache),
        "active_task_key": s.active_task_key,
    }


@app.get("/ui", response_class=HTMLResponse)
def web_dashboard_ui() -> HTMLResponse:
    """لوحة ويب عربية RTL آمنة تستقبل HANDSHAKE_INIT وتوقّع رسائلها بـ Web Crypto HMAC-SHA256."""
    html = """<!DOCTYPE html>
<html lang="ar" dir="rtl">
<head>
<meta charset="utf-8" />
<meta name="viewport" content="width=device-width,initial-scale=1" />
<title>لوحة مضيف موسى AI</title>
<style>
  body{margin:0;padding:16px;background:#050A14;color:#F1F5F9;font-family:sans-serif}
  .card{background:#121B2B;border:1px solid rgba(0,232,255,.35);border-radius:16px;padding:16px;margin-bottom:12px}
  h2{margin:0 0 8px;color:#00E8FF;font-size:18px}
  .meta{color:#9BB0C9;font-size:14px;line-height:1.6}
  button{min-height:48px;padding:10px 16px;border-radius:12px;border:0;background:#0284C7;color:#F8FAFC;font-size:14px;font-weight:600;margin-inline-end:8px;cursor:pointer}
  button.sec{background:#0D9488}
</style>
</head>
<body>
  <div class="card">
    <h2>مضيف موسى AI الحي (musa.remote.v2)</h2>
    <div id="status" class="meta">بانتظار مصافحة HMAC-SHA256 من تطبيق موسى AI...</div>
  </div>
  <div class="card">
    <button id="btnPing" type="button">إرسال نبض موقّع (PING)</button>
    <button id="btnNative" class="sec" type="button">العودة للمحادثة الأصلية</button>
    <div id="log" class="meta" style="margin-top:10px"></div>
  </div>
<script>
(() => {
  let port = null;
  let hmacKey = null;
  const statusEl = document.getElementById("status");
  const logEl = document.getElementById("log");

  function canonicalJson(val) {
    if (val === null || val === undefined) return "null";
    if (Array.isArray(val)) return "[" + val.map(canonicalJson).join(",") + "]";
    if (typeof val === "object") {
      const keys = Object.keys(val).sort();
      return "{" + keys.map(k => JSON.stringify(k) + ":" + canonicalJson(val[k])).join(",") + "}";
    }
    return JSON.stringify(val);
  }

  function b64ToBytes(b64) {
    const bin = atob(b64);
    const out = new Uint8Array(bin.length);
    for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
    return out;
  }

  function bytesToB64(buf) {
    const bytes = new Uint8Array(buf);
    let bin = "";
    for (let i = 0; i < bytes.length; i++) bin += String.fromCharCode(bytes[i]);
    return btoa(bin);
  }

  async function sendSigned(type, payload) {
    if (!port || !hmacKey) {
      logEl.textContent = "المصافحة لم تكتمل بعد.";
      return;
    }
    const nonce = (crypto.randomUUID ? crypto.randomUUID() : ("n_" + Date.now() + "_" + Math.random().toString(16).slice(2)));
    const ts = Date.now();
    const canonical = canonicalJson(payload || {});
    const data = new TextEncoder().encode(`${type}|${nonce}|${ts}|${canonical}`);
    const sigBuf = await crypto.subtle.sign("HMAC", hmacKey, data);
    port.postMessage(JSON.stringify({ type, nonce, ts, payload: payload || {}, sig: bytesToB64(sigBuf) }));
  }

  function renderState(s) {
    if (!s) return;
    statusEl.textContent = `المضيف: ${s.host || "-"} | الحالة: ${s.stateAr || s.state || "-"} | seq=${s.seq ?? 0} | الطابور=${s.pendingOutbox ?? 0}`;
  }

  window.addEventListener("message", async (ev) => {
    if (!ev.ports || !ev.ports[0]) return;
    let msg;
    try { msg = JSON.parse(ev.data); } catch { return; }
    if (msg.type !== "HANDSHAKE_INIT" || !msg.keyB64) return;
    port = ev.ports[0];
    hmacKey = await crypto.subtle.importKey(
      "raw",
      b64ToBytes(msg.keyB64),
      { name: "HMAC", hash: "SHA-256" },
      false,
      ["sign", "verify"]
    );
    renderState(msg.state);
    logEl.textContent = "تم تفعيل قناة HMAC-SHA256 الموقّعة بنجاح.";
    port.onmessage = (pe) => {
      try {
        const incoming = JSON.parse(pe.data);
        if (incoming.type === "STATE_SYNC") renderState(incoming.payload);
        if (incoming.type === "PONG") logEl.textContent = "تم استلام PONG موقّع من التطبيق.";
      } catch {}
    };
  });

  document.getElementById("btnPing").addEventListener("click", () => sendSigned("PING", { from: "musa-ui" }));
  document.getElementById("btnNative").addEventListener("click", () => sendSigned("SWITCH_TO_NATIVE_CHAT", {}));
})();
</script>
</body>
</html>"""
    return HTMLResponse(content=html)


# ==================== E2E Encrypted Replay Hosting (Batch 2) ====================
# يخزّن الحمولة المشفّرة المعتمة فقط؛ المفتاح يبقى حصريًا في #key= لدى المتصفح ولا يصل للخادم أبدًا.

MAX_REPLAY_B64_BYTES = 256 * 1024
REPLAY_STORE: Dict[str, Dict[str, Any]] = {}


class ReplayPublishIn(BaseModel):
    schema_version: str = Field(alias="schema")
    payload_b64: str
    ttl_seconds: int = 3600


def _prune_expired_replays(now_ms: int) -> None:
    expired = [k for k, v in REPLAY_STORE.items() if v["expires_at_ms"] <= now_ms]
    for k in expired:
        REPLAY_STORE.pop(k, None)


@app.post("/v2/replay")
def v2_publish_replay(body: ReplayPublishIn, _: str = Depends(verify_auth)) -> Dict[str, Any]:
    if body.schema_version != "musa.replay.v1":
        raise HTTPException(status_code=400, detail="مخطط إعادة العرض غير مدعوم.")
    payload = body.payload_b64.strip()
    if not payload or len(payload) > MAX_REPLAY_B64_BYTES:
        raise HTTPException(status_code=413, detail="حجم الحمولة المشفّرة غير صالح أو يتجاوز 256KB.")
    if not re.fullmatch(r"[A-Za-z0-9_\-]+", payload):
        raise HTTPException(status_code=400, detail="الحمولة يجب أن تكون Base64URL مشفّرة فقط.")
    if "#key=" in payload or SECRET_REDACT_RE.search(payload):
        raise HTTPException(status_code=400, detail="مرفوض: لا يُسمح بإرسال مفاتيح أو أسرار للخادم.")

    now_ms = int(time.time() * 1000)
    _prune_expired_replays(now_ms)
    if len(REPLAY_STORE) >= 200:
        oldest_key = min(REPLAY_STORE.keys(), key=lambda k: REPLAY_STORE[k]["expires_at_ms"])
        REPLAY_STORE.pop(oldest_key, None)

    ttl = max(60, min(86400, int(body.ttl_seconds)))
    replay_id = secrets.token_urlsafe(12)
    expires_at_ms = now_ms + ttl * 1000
    REPLAY_STORE[replay_id] = {
        "schema": "musa.replay.v1",
        "payload_b64": payload,
        "created_at_ms": now_ms,
        "expires_at_ms": expires_at_ms,
    }
    return {"ok": True, "replay_id": replay_id, "expires_at_ms": expires_at_ms}


@app.get("/v2/replay/{replay_id}")
def v2_get_replay(replay_id: str) -> Dict[str, Any]:
    now_ms = int(time.time() * 1000)
    _prune_expired_replays(now_ms)
    item = REPLAY_STORE.get(replay_id)
    if not item:
        raise HTTPException(status_code=404, detail="جلسة إعادة العرض غير موجودة أو منتهية الصلاحية.")
    return {"ok": True, **item}


@app.get("/replay/{replay_id}", response_class=HTMLResponse)
def replay_e2e_viewer(replay_id: str) -> HTMLResponse:
    safe_id = re.sub(r"[^A-Za-z0-9_\-]", "", replay_id)
    html = f"""<!DOCTYPE html>
<html lang="ar" dir="rtl">
<head>
<meta charset="utf-8" />
<meta name="viewport" content="width=device-width,initial-scale=1" />
<title>إعادة عرض مشفّرة — موسى AI</title>
<style>
  body{{margin:0;padding:16px;background:#050A14;color:#F1F5F9;font-family:sans-serif}}
  .box{{background:#121B2B;border:1px solid rgba(0,232,255,.35);border-radius:16px;padding:14px;margin-bottom:10px}}
  .role{{color:#00E8FF;font-size:13px;font-weight:700;margin-bottom:4px}}
  .msg{{white-space:pre-wrap;line-height:1.65;font-size:15px}}
  .err{{color:#FB7185}}
</style>
</head>
<body>
  <div class="box"><strong id="title">إعادة عرض مشفّرة طرف-لطرف (موسى AI)</strong><div id="status" style="color:#9BB0C9;margin-top:6px">جارٍ فك التشفير محليًا داخل المتصفح...</div></div>
  <div id="feed"></div>
<script>
(async () => {{
  const statusEl = document.getElementById("status");
  const titleEl = document.getElementById("title");
  const feedEl = document.getElementById("feed");

  function b64UrlToBytes(str) {{
    const pad = "=".repeat((4 - (str.length % 4)) % 4);
    const b64 = (str + pad).replace(/-/g, "+").replace(/_/g, "/");
    const bin = atob(b64);
    const out = new Uint8Array(bin.length);
    for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
    return out;
  }}

  try {{
    const m = (window.location.hash || "").match(/key=([A-Za-z0-9_\\-]+)/);
    if (!m) throw new Error("المفتاح المحلي (#key=) غير موجود في الرابط.");
    const keyBytes = b64UrlToBytes(m[1]);
    const resp = await fetch("/v2/replay/{safe_id}");
    if (!resp.ok) throw new Error("الجلسة غير موجودة أو انتهت صلاحيتها.");
    const data = await resp.json();
    const combined = b64UrlToBytes(data.payload_b64);
    const iv = combined.slice(0, 12);
    const ct = combined.slice(12);
    const cryptoKey = await crypto.subtle.importKey("raw", keyBytes, {{ name: "AES-GCM" }}, false, ["decrypt"]);
    const plainBuf = await crypto.subtle.decrypt({{ name: "AES-GCM", iv }}, cryptoKey, ct);
    const session = JSON.parse(new TextDecoder().decode(plainBuf));
    titleEl.textContent = session.title || "محادثة موسى AI";
    statusEl.textContent = "تم فك التشفير محليًا بنجاح (AES-256-GCM) — لم يُرسل المفتاح للخادم.";
    (session.messages || []).forEach(item => {{
      const box = document.createElement("div");
      box.className = "box";
      const r = document.createElement("div");
      r.className = "role";
      r.textContent = item.role === "user" ? "المستخدم" : "موسى AI";
      const c = document.createElement("div");
      c.className = "msg";
      c.textContent = item.content || "";
      box.appendChild(r);
      box.appendChild(c);
      feedEl.appendChild(box);
    }});
  }} catch (e) {{
    statusEl.className = "err";
    statusEl.textContent = "تعذّر فك التشفير: " + (e && e.message ? e.message : "خطأ غير متوقع");
  }}
}})();
</script>
</body>
</html>"""
    return HTMLResponse(content=html)
