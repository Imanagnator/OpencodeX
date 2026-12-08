# OpencodeX — Project Memory & Continuity Ledger

- **Owner:** Tamal Mitra (`Imanagnator/OpencodeX`)
- **Latest Production Commit (`main`):** `8945acb`
- **Latest Annotated Release Tag:** `v2.0.0` (`VERSION_CODE=3`)
- **Bundled Engine Version:** Official `anomalyco/opencode` `v2.4.6` (`linux-arm64-musl`)
- **Android Application ID:** `com.aistudio.opencodex.tm84kq` (`namespace = "com.example"`)

## Product Identity (Locked)
- **What OpencodeX IS:** An independent, unofficial **Pure Native Android** app that runs the real **OpenCode AI (`v2.4.6`)** coding agent directly on-device inside a single APK — zero PC, zero Termux, zero PRoot, zero root, zero WebView.
- **OpenCode Login-Free System:** Preserved natively! Free OpenCode models from `GET /api/model` are prioritized and badged "Free — no login needed" at the top of the model selector. Optional user provider API keys are supported via `POST /api/credential`.
- **Workspace:** Strictly inside the app's private workspace (`/files/home/workspace`) with folder creation and switching.

## UI Design Identity (v2.0.0 — Concept-Driven Ship's Logbook)
- **Concept:** A ship's logbook + quiet and archival.
- **Personality:** Archival, Steadfast, Tactile.
- **Layout Archetype:** One continuous scrolling ledger with contextual bottom sheets (NO bottom tab bar, NO stat card grid, NO sidebar+grid).
- **Palette:** Warm Parchment (`#F5F1E6`), Pressed Vellum (`#EDE6D6`), Deep Iron-Gall Ink (`#1C242B`), Brass Sextant Ochre (`#9A6B2F`), Maritime Pine (`#26534C`), Signal Vermilion (`#B43E2F`).
- **Typography:** `Newsreader` (display serif), `Source Sans 3` (body & plain-language controls), `IBM Plex Mono` (code/diff excerpts only — never uppercase monospace tags).
- **Signature Details:** Continuous vertical double-ink margin rule (`drawLogbookMarginRule`) with watch hour column (`56.dp`) + hand-drafted `Canvas` Compass Rose empty state + matching brass-and-ink compass adaptive launcher icon.
- **Custom Tactile Interactions:**
  1. Pull-down masthead drag gesture revealing the Brass Instrument Strip (Build/Plan toggle, model, workspace, Engine Room).
  2. Swipe-right to allow once / swipe-left to decline on inline Permission Slips (`PermissionSlipCard`).
  3. Long-press on any tool maneuver entry to reveal raw JSON parameters and full output inline (`ToolManeuverSlip`).
  4. Content-responsive parchment composer expanding smoothly with line counter.

## Architecture & Module Map
- `com.example.engine.*`:
  - `LocalNetworkProxy`: Loopback `127.0.0.1` HTTP `CONNECT` DNS proxy for musl binaries through Android `netd`.
  - `RuntimeEnvironment`: SELinux W^X-compliant symlinked musl library loader (`<home>/lib -> nativeLibraryDir`), CA certs, git config, `opencode.json`.
  - `OpenCodeEngineManager`: Spawns `libld_musl.so --library-path ... libopencode_bin.so serve --hostname 127.0.0.1 --port 4096`, probes `GET /api/info` (fallback `/global/health`, `/`), streams logs.
  - `OpenCodeForegroundService`: `dataSync` foreground service with WakeLock and Stop notification action.
- `com.example.opencode.*`:
  - `OpenCodeProtocolModels`: Strongly-typed models mirroring `anomalyco/opencode@v2.4.6`.
  - `OpenCodeJsonParser`: Defensive parser for REST payloads and SSE events.
  - `OpenCodeApiClient`: Direct HTTP client for `/api/info`, `/api/session`, `/api/session/:id/{message,prompt,agent,model,interrupt,diff}`, `/api/agent`, `/api/model`, `/api/model/default`, `/api/provider`, `/api/permission/request`, `/api/session/:id/permission/:reqId/reply`, `/api/credential`.
  - `OpenCodeSseClient`: Live Server-Sent Events stream from `/api/event` with backoff reconnect.
- `com.example.ui.*`:
  - `OpencodeXViewModel`, `ui/theme/{Color,Type,Theme}.kt`, `ui/logbook/{LogbookScreen,LogbookEntryCards,PermissionSlipCard,LogbookSheets}.kt`.

## Strict Guardrails
- NEVER touch `signingConfigs` in `app/build.gradle.kts` or `debug.keystore.base64`.
- NEVER generate a random release signing key.
- NEVER commit PATs, keystores, `.env`, `.aistudio/`, or `app/src/main/jniLibs/`.
- ALWAYS wait 20–30 seconds between consecutive `git push` commands.
