# Mio

**Mio is an Android avatar-companion app built with Grok.** It pairs xAI chat, xAI text-to-speech, and Grok Imagine animated video clips so a character can talk back, remember you, and react on screen.

Built by **Izriel Bingaman** ([@izriel100k](https://x.com/izriel100k)). Source-visible, **all rights reserved**: there is no license file, so you may read the code but not copy, redistribute, or reuse it without permission.

> **About this repository.** This is the public engineering layer of Mio: the Grok API clients, the memory engine, the lip-sync timing code, and the proxy server. The character content layer is deliberately **not** published here: persona and system prompts, the relationship/dialogue content, character art, 3D models, animated clips, music, and the app's UI screens. The proxy ships with a neutral example prompt file so you can see how the wiring works.

## What Mio does

- **Grok chat.** Chat Completions against `api.x.ai` (model `grok-4.3`, `reasoning_effort: none` for speed), with per-turn token budgeting and cost accounting that understands cached prompt tokens.
- **Grok voice.** xAI TTS (with `with_timestamps`) for spoken replies. Character-level timings from the TTS response become visemes so a mouth overlay can move in sync with the audio.
- **Grok Imagine clips.** The shipped app plays short animated clips generated with Grok Imagine (idles, talking, reactions), chosen by mood and reply length. The clips and the director that selects them are not in this repo.
- **Bond Journal.** On-device memory: rule-based fact extraction on every message, an LLM session summary off the main thread, ranked retrieval inside a token budget, open "threads" to ask about next time, a session briefing, corruption-safe storage, and a style guard that catches the "everything sounds the same after 50 messages" drift.
- **Safety.** Crisis detection runs on the phone and again on the server before any model call, with a 988 referral. Users can report replies. A moderation seam fails closed.

## Architecture

```
Android app (Kotlin)                      Proxy (Node 20, no deps)                 xAI
 app/src/main/java/com/projectmio/app      server/proxy/server.mjs                  api.x.ai
 ├─ XaiChat.kt       chat request/parse    ├─ builds the system prompt server-side  ├─ /v1/chat/completions
 ├─ CloudVoice.kt    TTS requests          ├─ drops client "system" messages        └─ /v1/tts
 ├─ BondJournal.kt   memory engine         ├─ per-install + per-IP rate limits
 ├─ LipSync.kt       visemes from timings  ├─ daily USD cap, crisis check
 ├─ Reports.kt       reply reports         └─ adds the xAI key (env var only)
 └─ PlayIntegrity.kt device-token seam
```

In proxy mode the app holds **no provider key**: it sends an install id to your proxy, and the proxy adds `Authorization: Bearer $XAI_API_KEY` itself. In direct mode a user can type their own xAI key at runtime. Keys are never compiled into the build.

## How it uses the Grok APIs

| API | Where | Notes |
|---|---|---|
| Chat Completions (`/v1/chat/completions`) | `XaiChat.kt`, `server.mjs` | `grok-4.3`, `reasoning_effort: none`, `max_tokens` clamp, cached-token cost math |
| TTS (`/v1/tts`) | `CloudVoice.kt`, `server.mjs` | voice allowlist, inline speech tags (`[laugh]`, `<whisper>`), `with_timestamps` for lip-sync |
| Grok Imagine | content pipeline (not in this repo) | short clips selected at runtime by mood |

## Build and test

Requirements: JDK 17, Android SDK (API 36), Node 20+ for the proxy.

```bash
# 1. Tell Gradle where your SDK is (this file is gitignored)
echo "sdk.dir=/path/to/android-sdk" > local.properties

# 2. Build and test the app module (no secrets needed)
./gradlew :app:testDebugUnitTest :app:assembleDebug

# 3. Test the proxy (fake upstream on localhost, fake key, no network)
cd server/proxy && node --test test.mjs
```

### Configuration (all placeholders, nothing secret in the repo)

| Setting | Where | Placeholder |
|---|---|---|
| Proxy URL | `config/store.properties` → `proxyUrl` | `https://proxy.example.invalid` (the app treats this as "not configured") |
| xAI API key (proxy) | env var `XAI_API_KEY` on the server | none committed |
| Daily spend cap | env var `DAILY_USD_CAP` | default `5` |
| Prices | env `PRICE_IN_PER_M`, `PRICE_OUT_PER_M`, `PRICE_TTS_PER_M_CHARS` | set from xAI's price page |
| Prompts | env `PROMPTS_FILE` | defaults to `server/proxy/prompts/prompts.example.json` |
| Release signing | not included | create your own keystore; never commit it (`*.jks`, `*.keystore` are gitignored) |

`BuildConfig.XAI_KEY` and `BuildConfig.FAL_KEY` are always empty strings; a unit test asserts it.

## Repository layout

```
app/                 Android module (Kotlin): engine code + JVM unit tests
server/proxy/        Node proxy, its spec, safety protocol, neutral example prompts, mock-upstream tests
config/              build-time config with placeholders only
```

## Status

Version 0.9.10 engine layer. The proxy is not deployed from this repo. See `server/proxy/PROXY-SPEC.md` for the endpoint contract and `server/proxy/SAFETY-PROTOCOL.md` for the crisis protocol.
