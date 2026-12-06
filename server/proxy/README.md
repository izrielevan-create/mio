# server/proxy

A small, dependency-free Node (20+) proxy that sits between the app and xAI. The app never holds a provider key; this server does.

- Test locally (no key, no network, no spend): `node --test test.mjs`
- Run: export `XAI_API_KEY` in the environment (from your own secret store), then `DAILY_USD_CAP=5 PORT=8787 node server.mjs` (add `TRUST_PROXY_HOPS=1` behind a load balancer)
- Prompts: `prompts/prompts.example.json` is a neutral example. Point `PROMPTS_FILE=/path/to/your.json` at your own character text.
- Moderation: `moderation.mjs` is a placeholder seam. Plug in your own classifier before real users touch it.

Spec: `PROXY-SPEC.md`. Crisis protocol: `SAFETY-PROTOCOL.md`.
