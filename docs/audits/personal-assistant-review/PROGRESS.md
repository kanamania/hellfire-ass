# Audit progress

## Active implementation — 2026-12-07

The owner authorized autonomous implementation of HF-080–HF-095 and multiple
agents where useful. Builds and compiling test/typecheck commands are deferred
until implementation of the tasks is complete; static checks and non-compiling
tests may run during development. Physical device validation stays last.

Work is isolated under `.worktrees/assistant-improvements` with independent
retrieval/evidence, local-voice and durable-command branches. Capture-time
clarification is in progress, with schema 24 integrating its durable questions,
command execution metadata and rebuildable passage embeddings. No new software
or device PASS is claimed before final verification.

Audit target: `main @ 85f5ae5` (2026-11-26). Brief: v2 audit prompt, with ten corrections
agreed in the 2026-11-26 session. The owner then asked for autonomous continuation
and for found gaps to be implemented.

## Covered

| Phase | State | Where |
|---|---|---|
| Host checks (Android, relay, worker, web API, dependency audits) | Done | `01-executive-summary.md` § Checks |
| A1: 22 known findings plus new defects | Done | `02-verified-defects.md` |
| A2: earlier recommendations | Done | `09-previous-recommendations.md` |
| B1–B6: core loop | Done | `03-feature-gap-matrix.md` (matrix and detailed findings) |
| B7: everyday scenarios | Done | `06-everyday-scenarios.md` |
| C1–C2: action engine, AI orchestration | Done | `03-feature-gap-matrix.md`, `04-architecture-review.md` |
| C3–C5: performance, reliability, security | Done | `05-performance-reliability-security.md` |
| D: multi-device | Done | `04-architecture-review.md` |
| E: secondary domains | Done | `10-not-now-and-play-appendix.md` |
| Backlog and roadmap | Done | `07-roadmap-and-backlog.md` |
| Evaluation plan | Done | `08-evaluation-plan.md` |

## Implementation

The backlog's implementation status is tracked in the **Status** column of
`07-roadmap-and-backlog.md`. Each implemented item is merged to `main` through its
own worktree branch with tests.

## Implemented so far (updated 2026-11-28)

**Done:** HF-001–HF-014, HF-020–HF-025, HF-030, HF-031, HF-032, HF-033, HF-034, HF-041, HF-043, HF-044, HF-045, HF-050, HF-051, HF-052, HF-061, HF-062, HF-063, HF-064, HF-065, HF-073, HF-074, HF-075, HF-076, HF-077.

**Partly done:** HF-071 (process death during recording still open).

**Rejected:** HF-042.

Each item's status and commit are in `07-roadmap-and-backlog.md`.

**Checks (2026-11-28):** Android unit tests 621, 0 failures, 5 skips; lint 0 errors. Web API 33/33. Relay 41. WhatsApp worker 6/6. Telegram worker 3/3.

**Owner decisions (approved 2026-11-27, all implemented): HF-004b cents, HF-011b notification Done/Snooze,
HF-040 opt-in auto-post, HF-046 LUKU tokens, HF-060 Telegram, HF-066 Microsoft 365, HF-073 hosted CI (pushed,
emulator job fixed). Live Telegram/Microsoft sign-in and device behaviour remain NOT TESTED.

**Resume:** the autonomous cron job was deleted on 2026-11-27 at the owner's request. New items start only when asked.

## Next starting point

Take the first item in `07-roadmap-and-backlog.md` whose status is `OPEN`, in
P0 → P1 order. Skip items marked `OWNER DECISION`.

## Review fixes run (started 2026-12-08)

A seven-reviewer review of `main @ ec220f7` (2026-12-08) found the items below. The owner asked for all of
them to be fixed autonomously. Each group is one worktree branch, merged `--no-ff` to `main`.
Constraints for this run: no new dependencies unless listed below. The stack merged on 2026-12-08 (schema 24); only
FX8 (schema 25) and then FX7 (schema 26, if it needs a table) may change the schema, one after the other.

Status values: OPEN, IN PROGRESS, DONE (commit), SKIPPED (reason), OWNER (needs the owner).

| Group | Branch | Items | Status |
|---|---|---|---|
| S server | `fix/relay-hardening` | S1 worker-only env file; S2 one token/key per relay; S3 spool loss counter and consistent retention; S4 blocking work off the event loop; S5 non-ASCII auth header gives 401 not 500; S6 repeated-401 logging; S7 quarantine pruning and missing-file handling; S9 UMask, worker MemoryMax/TasksMax, restart backoff, Telegram unit text; S10 skip `status@broadcast`; P3 stale Compose comment and `.dockerignore` | DONE (merge, relay 45 / WhatsApp 7 / Telegram 3 tests pass). S6 token rotation and S8: OWNER/SKIPPED. Units are not installed on this host; the owner migration (worker and per-relay env files, re-pair) is in README |
| W web | `fix/web-hardening` | W1 proxy forwards client IP; W3 web commands expire; W5 `ProtectHome=tmpfs`; W6 nginx `server_tokens off`, login `limit_req`, default server (repo copy; installing it is an owner step because of HSTS); W7 login backoff, failure log, minimum password length; W8 hide `x-powered-by`/rate-limit headers, login page wording, news image referrer; W9 proxy Origin check, `__Host-` cookie; W10 test database name guard | DONE (merge 12465f9; units installed and restarted 2026-12-08; login backoff is per visitor; nginx install is an owner step) |
| C capture | `fix/capture-robustness` | C1 one bad relay event no longer blocks the batch; C2 one bad email or account no longer blocks mail; C3 notification queue drops counted; C4 OTP redaction for spaced and 9+ digit codes and raw relay JSON; C5 MessagingStyle history not duplicated, conversation title captured; C6 record delete also clears derived text; C7 Drive pruning keeps archives with blocked originals; C8 backup settings allowlist; C9 migration tests with rows; W4 web commands applied one by one; P3 deep links not BROWSABLE, SIM fingerprint not restored, Microsoft token save race | DONE (merged; unit tests 636/0/5, lint clean). Notifications still queue in memory only (a process kill can lose them); bare unkeyed 9+ digit numbers deliberately not redacted |
| F finance | `fix/finance-parsing` | F1 dedupe does not merge two genuine payments; F2 reference keyword not captured as the reference; F3 refunds reusing the original reference; F4 remembered choice keyed by payee; F5 foreign currency amount vs TZS balance; F6 direction words (has paid you, withdrawal, deposit, Dr/Cr, umewekewa, umetumiwa, umetolewa); F7 fee consistency Brief vs Reports; F8 calendar-month comparison; F9 recategorize reversed entries; F10 `amount_minor` contract and evidence check; F11 auto-post description; F12 late salary in cash flow; F13 `guessMoney` cents and direction; F14 "Tsh.", "TZS 5 000", TID/Txn ID/Receipt No, "Salio"; W2 undo for dismissed candidates | DONE (merged; 630/0/5 on its branch, lint clean; pre-kind dedupe keys still honoured). F7 fees-in-spending: OWNER. Not handled: "transferred", "payment of … successful", "TZS 5.000,00", "1.5M"; per-account/negative balances need schema |
| A assistant | `fix/assistant-parsing` | A1 "jioni" with hours 1–5; A2 locked-device check; A3 `setAlarmClock` without exact-alarm permission; A4 `owner_command` excluded from processing; A5 "yes, but …" corrections; A6 "Leo" as a name; A7 security words rejected before confirmation; A8 confirmed command not cancelled half-way; A9 "in 3 days", "next week", month names, "next year" | DONE (merged; 731/0/5, lint clean). A4, A5 SKIPPED (already fixed by the stack). Open P3: MicrophoneService early-return startForeground, "balance" routing, AiRouter mutex across cloud calls, "remind today" after 09:00, re-arm when notifications re-enabled |
| M media/UI | `fix/media-ui` | M1 folder import per-file errors and in-progress files; M2 share sanitizer memory; M3 EXIF 5/7; M4 scrub coroutines; M5 player recomposition and auto-scroll; M6 remaining whole-table loads (HF-023); M7 drag-and-drop `content:` only; M8 encrypted thumbnails; M9 lock-screen titles; M10 playlist filter; M11 permission result message; M12 Swahili for widgets, services, `MainActivity`, icon descriptions; M13 player/drawer accessibility | DONE (merged; 729/0/5 on its branch, lint clean). Not done: mini-player slider seeks per drag tick, repeat/shuffle state, "Original is not available" flash, most remaining Compose Text literals; legacy plaintext thumbnails stay until regenerated |
| FX1 money features | `feat/money-insights` | Fees as their own entries plus a monthly fee report by provider (Ask and Brief); unusual-spend and double-charge flag; salary-day envelope (days to payday, safe daily spend); cheaper-route advice from the owner's observed fees; airtime/bundle and cash-out categories with monthly totals; bill-cycle packs (LUKU, DAWASA, school fees, TRA) with a LUKU run-out estimate; group contributions (VICOBA, kibati, mchango) as a person with a monthly bill. Not in scope: agent float (owner is not an agent) | DONE (merged; 751/0/5 on its branch, lint clean; logic in insights/MoneyInsights.kt). Partial: GePG control numbers parse as references but bill notices do not create bills; groups have no create flow (a person + monthly bill + "I lent" debts, detected by name) |
| FX2 everyday loop | `feat/everyday-loop` | "What did I miss?" catch-up; weekly review with batch reschedule; VIP and focus rules for quiet hours; relationship cadence and birthdays (capped); suggested brief and review times; brain-dump capture into one review sheet; promised-to-me tracker if HF-087 binding exists | DONE (merged; 773/0/5 on its branch, lint clean). Promised-to-me is bound to email threads; for chats any message from that person near the due date counts as delivery |
| FX3 voice and language | `feat/voice-language` | Swahili spoken numbers and times; Swahili TTS availability and per-sentence language; Tanzania holiday layer (Eid/Maulid marked expected); reply drafts in the thread's language and the owner's style (approval kept); hands-free triage that stages drafts (send needs a tap) | DONE (merged e94a2e0 with FX2 conflicts resolved; main 795/0/5, lint clean). Reply drafts default off, email/WhatsApp Business only; holiday table covers 2026–2027 (Islamic dates expected; yearly update needed) |
| FX4 platform | `feat/platform-surfaces` | Ongoing/progress notifications for recording, model download, restore and transcription; launcher shortcuts; Ask accuracy view (counts only); relay `dropped_expired`/`dropped_full` shown on the phone; local-model tool-calling only if the current litertlm supports it | DONE incl. NET-app server-domain setting (merged; main 803/0/5, lint clean). Live Update style SKIPPED: androidx.core 1.15.0 lacks it; restore/analysis use plain ongoing notifications (no FGS from workers) |
| STACK | `feat/assistant-improvements` (contains the five other stack branches) | Owner approved 2026-12-08: after C and F merge, commit its pending doc edits, run full tests and lint, review, merge `--no-ff` before A and M start; then remove its four worktrees and six branches | DONE (merge ca0f89c; 0.12.0 code 12, schema 24; unit 724/0/5, lint 0 errors; tools 17, WhatsApp worker 7; stack worktrees and branches removed) |
| FX5 embedder | `feat/multilingual-embedder` | EmbeddingGemma 300M as a catalog model (pinned hash, downloaded, not committed) for Swahili + English semantic search, with re-index; existing runtime only | DONE (merged; main 811/0/6, lint clean). onnx-community/embeddinggemma-300m-ONNX@5090578d q4 (~202 MB) on the bundled ONNX Runtime, Kotlin SentencePiece tokenizer checked against reference ids, 256-dim truncation; on-device speed/memory/Kiswahili recall NOT TESTED; catalog text English-only like other entries |
| FX6 NPU | `feat/npu-backend` | NPU (QNN/LiteRT) backend option and catalog entry for the OnePlus 16 chip with CPU/GPU fallback, plus the measurement screen/probe; device measurement stays NOT TESTED; no dependency bump without asking | DONE for backend choice/fallback/benchmark (merged; main 819/0/6, lint clean). NPU BLOCKED: litertlm 0.12.0 aar ships no Qualcomm dispatch/QNN libs and no litert-community bundle targets the phone's SoC; real NPU needs those libs (possibly via a litertlm bump, owner decision) and an SoC-compiled bundle |
| FX7 reference finder | `feat/reference-finder` | Owner approved all four label groups: utility meters/accounts/control numbers; NIDA/TIN/passport/licence/plates/NSSF/NHIF; bank and wallet account numbers (card last-4 only); plot/title/policy/student/booking refs. Masked behind app lock, never sent to cloud AI, OTPs/PINs excluded. After STACK (needs schema 25 if a table is required) | DONE (merged; schema 26 reference_item, value encrypted with the device cipher, in the encrypted backup; main 846/0/6, lint clean). Limits: 4–8 digit numbers already redacted at capture are never found; raw event text mirrored/sent by owner opt-in can still contain numbers |
| FX8 savings goals | `feat/savings-goals` | Goals with progress from tagged ledger entries; schema 25; after STACK | DONE (merged; schema 25: savings_goal + goal_entry, ledger untouched; main 827/0/6, lint clean). Phone-only (not mirrored); no unarchive button; a re-posted payment must be re-tagged |
| NET network path | `feat/public-domain` | Owner chose a real domain + public CA: nginx server block for the domain with Let's Encrypt, phone uses the domain URL with normal system trust; no hardcoded domain (owner, 2026-12-08): server configs rendered from one domain parameter, SSH setup script (host + domain args, idempotent, --dry-run); phone follow-up NET-app: one editable server-domain setting that derives web-sync and relay URLs; live step needs the domain and router 80/443 forward from the owner | DONE server side (template `web/nginx/hellfire.public.conf.template`, `tools/server-setup.sh`, tests 3/3). OPEN: NET-app phone "server domain" setting (queued with FX4); live run needs the owner's domain + router 80/443 |
| APPFN App Functions | `chore/app-functions` | Last, on its own branch after everything else: verify the compileSdk/AGP requirement in official docs, bump, add App Functions for core actions (proposals only); revert if the build cannot be made green | DONE (merged; AGP 9.1.1, Gradle 9.3.1, compileSdk 37, KSP 2.3.15, androidx.appfunctions 1.0.0; four functions that only prepare proposals; Android 16 call path NOT TESTED) |
| D docs/hygiene | `docs/refresh` (merged bd81948) + final pass | QR decoding drift; README test counts; `.gitignore` additions; final checks and doc updates | DONE (README, START_HERE, DEVICE_FEASIBILITY checkpoint, DECISIONS, backlog status; version 0.13.0 code 13; final checks below). `.claude`, `.kilo`, `.next` were already ignored (git status clean), so `.gitignore` is unchanged |

Owner follow-ups that this run cannot do: install the updated nginx config after trusting the certificate;
live device, account and relay checks.

**Final checks on `main` (2026-12-08, host only):** Android unit 857 tests, 0 failures, 6 skipped; lint 0 errors;
`assembleDebug` → `HellFire-Ass-0.13.0-code13-debug.apk`; web API 37/37; frontend typecheck OK; relay 45; WhatsApp
worker 7; Telegram worker 3; tools 17 (including `test_server_setup.py` 3). Nothing ran on the phone, with a live
account or on the owner's domain.

**Run finished 2026-12-08.** The resume cron job was deleted. Open items: owner decisions (F7 fees in spending,
S6 token rotation, NPU via a LiteRT-LM bump + QNN licence + SoC bundle), the owner's domain and router forward for
`tools/server-setup.sh`, installing the updated nginx config after trusting the certificate, and every device check
listed in DEVICE_FEASIBILITY.md.

## Follow-up run (started 2026-12-10)

Owner, 2026-12-10: "Proceed with what you recommend; server provisioning must be done on the phone, no PC."
Recommendations adopted: F7 fees count as spending everywhere (Brief and Reports agree, fee breakdown kept);
S6 relay token rotation started from the phone; NPU stays parked until a bundle for the phone's SoC exists.
Same rules as the review fixes run (worktrees, ≤2 concurrent Gradle builds, Co-Authored-By trailer, no new
dependency without the owner's approval). Schema changes: only one group at a time, next number 27.

| Group | Branch | Items | Status |
|---|---|---|---|
| R2 assistant polish | `fix/assistant-polish` | MicrophoneService startForeground on early-return paths; "balance" routing no longer hijacks other questions; AiRouter does not hold its lock across slow cloud calls; "remind me today" after 09:00 asks for a time; alarms re-armed when notifications are re-enabled; untouched reply drafts expire after 3 days (edited ones kept) | DONE (merged; drafts edited in Inbox get a DRAFT_EDITED audit row; drafts from before the first expiry run are never deleted) |
| R3 money polish | `fix/money-polish` | F7 fees as spending everywhere; "transferred", "payment of … successful", "TZS 5.000,00", "1.5M" formats; GePG bill notices propose a bill; create-group flow for VICOBA/kibati/mchango; unarchive savings goals | DONE (merged; main 869/0/6, lint clean; Reports show "Of which fees"; Groups card always shown) |
| R1 UI polish | `fix/ui-polish` | Mini-player seeks on release; repeat/shuffle state shown; "Original is not available" flash; remaining hard-coded Compose `Text` literals to EN+SW resources; model catalog descriptions localized | DONE (merged; ~743 strings and 7 catalog descriptions to EN+SW with a parity test; ~60 status/concatenated strings and the View-based session UI stay English) |
| P phone provisioning | `feat/provision-server` (merged f5e7bc6) + `feat/provision-app` (merged) | Owner answers 2026-12-10: code comes from a GitHub clone (public repo `https://github.com/kanamania/hellfire-ass.git`, URL editable in the app, pinned to the commit the app was built from, falling back to the default branch with a warning if that commit is not pushed); SSH library `com.github.mwiede:jsch` approved (new dependency). Phone generates its own SSH key, first login with the server password (never stored), installs its key; runs the provisioning steps of `tools/server-setup.sh` (packages, clone, venv/npm, env files with secrets generated on the phone, units, nginx from the template with the app's Server domain, Let's Encrypt, health checks) and pairs automatically; S6 token rotation from the phone. Server half DONE: `tools/provision-remote.sh` (steps packages/node/postgres/deps/units/nginx/cert/health, `HF-STEP` lines, `--print-env-keys`, official Node tarball checked against SHASUMS256), `server-setup.sh` now clones over ssh and calls it; tools tests green. Phone half DONE: Settings › Server (jsch 2.28.9, app ECDSA P-256 key since jsch Ed25519 needs JDK 15+ classes, host-key TOFU with SHA-256 pin, passwords in memory only, secrets only via stdin, scrypt website hash computed on the phone, `server/device-public.pem` written, commit pinned via `BuildConfig.GIT_COMMIT` with default-branch fallback, auto-pairing in place, S6 rotation with rollback). Main 893/0/6, lint 0. NOT TESTED on a phone or real server | DONE |
| N NPU (previous flagships) | `feat/npu-previous-flagships` | Owner 2026-12-10: target the NPU with bundles compiled for previous Snapdragon flagships (SM8550/SM8650/SM8750). LiteRT-LM bump and Qualcomm runtime libraries allowed only if their licence permits shipping them in this app; verify whether an older-chip bundle runs on the newer SoC; Auto falls back to GPU/CPU when NPU init fails | PARTIAL: Qualcomm runtime `litert-npu-runtime-qualcomm` 2.3.2 (Apache-2.0) + `qnn-runtime` 2.53.0 (AI Stack License: distribution allowed as part of an app) with HTP v79/v81/v85 libs, native libs extracted; litertlm stays 0.12.0 (0.19+ needs a Kotlin bump); `NpuBundles` picks exact SoC or the newest previous flagship as a compatibility attempt; crash marker turns an interrupted NPU load into a recorded failure so Auto falls back. No catalog entries: the SM8550–SM8850 Gemma3 bundles are gated on HF, so the owner imports one. Compatibility with a newer HTP unproven; NOT MEASURED | DONE |

Final checks (2026-12-10, main after R1 and version 0.14.0 code 14): Android unit 894/0/6, lint 0, `HellFire-Ass-0.14.0-code14-debug.apk`; web API 37/37; frontend typecheck OK; relay 45; WhatsApp 7; Telegram 3; tools 26. Docs updated (README, START_HERE, DEVICE_FEASIBILITY, DECISIONS). Follow-up run complete; resume cron deleted.

Owner follow-up (2026-12-10): licences screen, Ed25519 (approved `bcprov-jdk18on` 1.87 via jsch's BC classes) and NPU trimmed to HTP v81/v85 for the 8 Elite Gen 5/6 — merged `feat/licences-ed25519`; main 901/0/6, lint 0, debug APK built.

SM8845 follow-up (2026-12-11): owner phone is a OnePlus 15R (SM8845, v81). Merged `feat/npu-sm8845` (chip table, qnn-runtime 2.50.0, `tools/compile-npu-model.sh` + `--swap-max`); main 904/0/6, lint 0. Model compile BLOCKED on this PC (needs >5 GB free RAM).
