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
