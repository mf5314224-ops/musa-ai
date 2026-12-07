# Musa AI

On-device AI assistant for Android — a simple chat app that runs a small
open-source LLM directly on the phone (Google LiteRT-LM runtime), with an
optional Gemini cloud fallback for harder questions.

- **Default model:** Qwen3-0.6B (INT4, ~328 MB, Apache-2.0, no license gate)
- **Balanced:** Qwen3-1.7B (INT4, ~932 MB, thinking-capable)
- **Strongest:** Gemma 4 E2B (2.58 GB, gated — needs a free Hugging Face token)
- Models are downloaded at runtime into the app's private storage, never bundled.
- Agent tools: calculator, percentage, current time (LiteRT-LM function calling).
- Arabic RTL chat UI with streaming replies and per-reply timing.

## Build

GitHub Actions builds the debug APK on every push to `main`
(`.github/workflows/android.yml`) and attaches it to a release.
Requires JDK 17, Android SDK 34, Gradle 8.2.
