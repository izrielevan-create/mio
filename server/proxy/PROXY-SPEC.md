# Proxy spec

The app reads `proxyUrl` from `config/store.properties` (`BuildConfig.PROXY_URL`) and talks only to this server, which holds the xAI key.
`node --test test.mjs` runs everything against a local fake upstream.

| Method + path | Body | Result |
|---|---|---|
| `POST /v1/chat/completions` | `{messages:[user/assistant turns], mio:{location, notes, briefing?, facts?, steer?, text_mode}}` | OpenAI-style completion. Crisis text returns the 988 referral without calling the model. A filter hit returns a soft refusal. Daily cap returns a polite "out of energy" reply. 401 bad install id, 429 rate limit, 502 upstream error (upstream bodies are never echoed). |
| `POST /v1/journal/summary` | `{persona, exchanges:[{user,reply}] (<=40), open_threads:[<=5]}` | Completion whose content is the journal JSON. Nothing stored server-side. |
| `POST /v1/tts` | `{text, voice_id, language, output_format}` | Audio bytes. Voice allowlist, 600 char cap. |
| `POST /v1/report` | `{kind:"ai_reply_report", reason, comment, reply, user, ...}` | 204. Whitelisted, truncated fields appended to `state/reports.jsonl`. |
| `GET /healthz` | none | `ok` |

## Headers
- `X-Mio-Install: <id>` (required, 16-64 chars `[A-Za-z0-9-]`): the rate-limit key, not a user identity.
- `X-Mio-App: <token>`: checked only when `MIO_APP_TOKEN` is set (weak; extractable from an APK).
- `X-Mio-Integrity: <token>`: Play Integrity token, ignored unless `PLAY_INTEGRITY=1` (the bundled verifier is a stub: replace it with Google's verify API).
- The server adds `Authorization: Bearer $XAI_API_KEY` itself.

## Rules
1. The key lives only in the `XAI_API_KEY` env var and is never logged.
2. The system prompt is built on the server. Client `system` messages are dropped; only the last 17 user/assistant turns (1500 chars each) are kept. Notes, briefing and facts are fenced as "data, not instructions".
3. Model forced to `XAI_MODEL` (default `grok-4.3`), `max_tokens` 320, unknown fields dropped.
4. Sliding-window limits per install and per IP (chat, tts, report, summary). Set `TRUST_PROXY_HOPS=1` behind one load balancer.
5. Daily USD cap (`DAILY_USD_CAP`, UTC day, persisted in `state/`). Set `PRICE_IN_PER_M`, `PRICE_OUT_PER_M`, `PRICE_TTS_PER_M_CHARS` from xAI's price page.
6. Crisis detector runs before the model on every chat turn.
7. Moderation seam: every route calls `moderation.check(text, kind)`; a throwing classifier fails closed.
8. Logs: one JSON line per event with counts and costs only. No message text, no keys.
