#!/usr/bin/env python3
"""Emulator smoke test for Musa AI (CI job: emulator-smoke-test).

Runs against a booted emulator with adb on PATH. Steps:
  1. Install the debug APK (fails loudly on INSTALL_FAILED_*).
  2. Launch the app, confirm the model screen appears.
  3. Tap the Download button for the default model (Qwen3 0.6B) and
     poll until the model file is >=95% present in the app's private
     files/models/ (via run-as; the APK is debuggable).
  4. Return to the chat UI, send one test message, wait for an
     on-device reply, and confirm no FATAL crash in logcat.
  5. Save screenshots + logcat under --out-dir for the artifacts step.

Exit 0 = pass, 1 = fail (with a clear reason printed).
Usage: python3 emulator-smoke-test.py [apk-path] [--out-dir DIR]
"""
import argparse
import os
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

PKG = "com.musa.ai"
MODEL_FILE = "qwen3_0.6b_nothink_q4_block32_ekv1280.litertlm"
MODEL_MIN_BYTES = 326_000_000  # ~95% of the catalog size (328 MiB)
DOWNLOAD_TIMEOUT_S = 600
GENERATION_TIMEOUT_S = 150


def run(cmd, timeout=120, check=False):
    r = subprocess.run(cmd, capture_output=True, text=True, timeout=timeout)
    if check and r.returncode != 0:
        raise RuntimeError(f"command failed ({r.returncode}): {' '.join(cmd)}\n{r.stdout}\n{r.stderr}")
    return r


def adb(*args, timeout=120, check=False):
    return run(["adb"] + list(args), timeout=timeout, check=check)


def log(msg):
    print(f"[smoke] {msg}", flush=True)


def fail(msg):
    print(f"[smoke] FAIL: {msg}", flush=True)
    sys.exit(1)


def screencap(out_dir, name):
    path = os.path.join(out_dir, name)
    with open(path, "wb") as f:
        subprocess.run(["adb", "exec-out", "screencap", "-p"], stdout=f, timeout=60)
    log(f"screenshot saved: {name}")


def dump_ui():
    adb("shell", "uiautomator", "dump", "/sdcard/window_dump.xml", timeout=60)
    adb("pull", "/sdcard/window_dump.xml", "/tmp/window_dump.xml", timeout=60)
    return ET.parse("/tmp/window_dump.xml").getroot()


def find_node(root, *needles):
    """First node whose text or content-desc contains any needle."""
    for node in root.iter("node"):
        hay = (node.get("text") or "") + "\n" + (node.get("content-desc") or "")
        if any(n in hay for n in needles):
            return node
    return None


def node_center(node):
    b = node.get("bounds")  # "[x1,y1][x2,y2]"
    (x1, y1), (x2, y2) = [tuple(map(int, p.strip("[]").split(","))) for p in b.replace("][", "];[").split(";")]
    return ((x1 + x2) // 2, (y1 + y2) // 2)


def tap_node(node):
    x, y = node_center(node)
    adb("shell", "input", "tap", str(x), str(y), timeout=30)
    log(f"tapped node at {(x, y)}")


def find_download_button(root):
    """The Download button of the DEFAULT model (Qwen3 0.6B) only.

    The screen lists several models, each with its own 'تحميل' button
    (1.7B, Gemma). Picking the first 'تحميل' in the dump could tap the
    wrong model — and Gemma must never be downloaded. So: take the
    Qwen3 0.6B label's position and choose the clickable 'تحميل'
    button nearest below it.
    """
    label = find_node(root, "Qwen3 0.6B")
    if label is None:
        return None
    _, ly = node_center(label)
    best = None
    best_dy = None
    for node in root.iter("node"):
        hay = (node.get("text") or "") + "\n" + (node.get("content-desc") or "")
        if "تحميل" not in hay:
            continue
        if node.get("clickable") != "true":
            continue
        _, by = node_center(node)
        dy = by - ly
        if dy < 0:
            continue
        if best_dy is None or dy < best_dy:
            best, best_dy = node, dy
    return best


def model_file_size():
    r = adb("shell", "run-as", PKG, "ls", "-l", f"files/models/{MODEL_FILE}", timeout=30)
    if r.returncode != 0:
        return 0
    parts = r.stdout.split()
    try:
        return int(parts[4])
    except (IndexError, ValueError):
        return 0


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("apk", nargs="?", default="app-debug.apk")
    ap.add_argument("--out-dir", default="smoke-out")
    args = ap.parse_args()
    os.makedirs(args.out_dir, exist_ok=True)

    log("waiting for emulator boot...")
    adb("wait-for-device", timeout=300)
    for _ in range(30):
        if adb("shell", "getprop", "sys.boot_completed", timeout=30).stdout.strip() == "1":
            break
        time.sleep(10)
    else:
        fail("emulator never finished booting")

    log(f"installing {args.apk}...")
    installed = False
    last = ""
    for attempt in range(1, 4):
        r = adb("install", "-r", "-g", args.apk, timeout=300)
        last = f"{r.stdout.strip()} {r.stderr.strip()}"
        if "Success" in r.stdout:
            installed = True
            break
        log(f"install attempt {attempt} failed: {last}")
        adb("wait-for-device", timeout=120)
        time.sleep(10)
    if not installed:
        log("falling back to push + pm install")
        adb("push", args.apk, "/data/local/tmp/musa.apk", timeout=300)
        r = adb("shell", "pm", "install", "-r", "-g", "/data/local/tmp/musa.apk", timeout=300)
        last = f"{r.stdout.strip()} {r.stderr.strip()}"
        installed = "Success" in r.stdout
    if not installed:
        fail(f"adb install failed after retries: {last}")
    log("install OK")

    adb("shell", "monkey", "-p", PKG, "-c", "android.intent.category.LAUNCHER", "1", timeout=60)
    time.sleep(8)
    screencap(args.out_dir, "01-launched.png")

    root = dump_ui()
    if find_node(root, "Qwen3", "تحميل", "النموذج") is None:
        fail("model screen did not appear after launch (no Qwen3/download text in UI dump)")
    log("model screen visible")

    dl = find_download_button(root)
    if dl is None:
        fail("Download button for the default model (Qwen3 0.6B) not found on the model screen")
    tap_node(dl)
    log("download started, polling for the model file...")
    deadline = time.time() + DOWNLOAD_TIMEOUT_S
    size = 0
    while time.time() < deadline:
        size = model_file_size()
        log(f"model file: {size / 1024 / 1024:.1f} MB")
        if size >= MODEL_MIN_BYTES:
            break
        time.sleep(15)
    if size < MODEL_MIN_BYTES:
        fail(f"model download did not complete in {DOWNLOAD_TIMEOUT_S}s (got {size} bytes, need >= {MODEL_MIN_BYTES})")
    log("model download complete")
    screencap(args.out_dir, "02-model-downloaded.png")

    # Back to the chat UI: dismiss the picker sheet, then look for the
    # message textbox. The sheet may already be gone; try Back once.
    adb("shell", "input", "keyevent", "4", timeout=30)
    time.sleep(3)
    root = dump_ui()
    box = find_node(root, "اكتب رسالتك")
    if box is None:
        adb("shell", "input", "keyevent", "4", timeout=30)
        time.sleep(3)
        root = dump_ui()
        box = find_node(root, "اكتب رسالتك")
    if box is None:
        fail("chat UI did not appear (no message textbox in UI dump)")
    log("chat UI visible")

    tap_node(box)
    time.sleep(2)
    adb("shell", "input", "text", "مرحبا", timeout=30)
    root = dump_ui()
    send = find_node(root, "إرسال")
    if send is None:
        fail("Send button ('إرسال') not found after typing")
    tap_node(send)
    log("test message sent, waiting for an on-device reply...")
    deadline = time.time() + GENERATION_TIMEOUT_S
    replied = False
    while time.time() < deadline:
        root = dump_ui()
        # A reply shows as a cell/text that is neither the greeting nor
        # the input; the generation footer carries "على الجهاز".
        if find_node(root, "على الجهاز") is not None:
            replied = True
            break
        time.sleep(10)
    screencap(args.out_dir, "03-chat-reply.png")
    if not replied:
        fail(f"no on-device reply within {GENERATION_TIMEOUT_S}s")
    log("on-device reply received")

    r = adb("logcat", "-d", timeout=60)
    with open(os.path.join(args.out_dir, "logcat.txt"), "w") as f:
        f.write(r.stdout)
    if "FATAL EXCEPTION" in r.stdout or "AndroidRuntime" in r.stdout and "FATAL" in r.stdout:
        fail("FATAL crash found in logcat (see logcat.txt artifact)")
    log("no FATAL crash in logcat")
    print("[smoke] PASS", flush=True)
    return 0


if __name__ == "__main__":
    sys.exit(main())
