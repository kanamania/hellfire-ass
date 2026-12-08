# 07 — Roadmap and backlog

One deduplicated backlog, ordered by priority and then by dependency. Defect IDs (A1.n,
N-n, D-nn) refer to `02-verified-defects.md`. `A/` = `android/app/src/main/java/com/hellfire/ass/`.

**Status values:** `IMPLEMENTED` (code integrated, final verification pending), `OPEN`, `DONE (<commit>)`, `OWNER DECISION` (changes a locked requirement
or adds a provider/dependency; not started without the owner), `DEVICE` (needs the phone).

**Priorities:**
- **P0:** wrong results, data exposure or a stuck pipeline in daily use.
- **P1:** foundations that the everyday improvements depend on, or high daily value.
- **P2:** valuable but less frequent.
- **P3:** optional.

**Ordering rules:**
1. Parser and routing fixes come first, because every later assistant feature sits on them.
2. Indexes come before new queries.
3. Search identity (HF-031) comes before conditional reminders and cross-source answers.
4. Commands with idempotency keys (HF-014) come before any model fallback (HF-050).

## Owner additions — 2026-12-07

The owner requested adding the current assistant review recommendations to the
implementation backlog, together with **prompts soon after an SMS, message or
email is captured when categorization or clarification is still needed**. The aim
is to resolve decisions while their context is fresh and reduce evening closing
work. This update records planned work; none of HF-080–HF-095 is implemented by
this documentation change.

**Implementation update — 2026-12-07:** software changes for all sixteen items are
integrated on the implementation branch. Final builds and tests are now running
after implementation, as the owner requested. Model/owner-corpus accuracy and
physical-device outcomes remain separate acceptance evidence.

HF-080 is the highest product priority for the next release, alongside the trust
fixes HF-081–HF-084. Then implement shared conversation context and better
retrieval (HF-085–HF-087), followed by planning and supervised workflows. Expand
the existing evaluation harness throughout, rather than waiting until the end.
Keep the existing HF-071 recovery and HF-072 UI/profile work; their remaining
requirements below extend those items rather than duplicate them. Physical device
verification stays last, and live-account tests remain separately authorized.

## Mapping to the existing plan in `docs/DEVICE_FEASIBILITY.md`

| Existing item | Decision |
|---|---|
| 2026-11-25 Priority 1: Calendar | Done before this audit |
| 2026-11-25 Priority 2: OxygenOS background survival | **Keep.** Software part is HF-011 (`setAlarmClock`, actionable alarms) and HF-024 (health signals). Device part stays HF-070 (`DEVICE`) |
| 2026-11-25 Priority 3: location-aware reminders | **Keep, reorder after HF-032.** Location prompts must go through the interruption coordinator. HF-064 |
| 2026-11-25 Priority 4: Telegram | **Keep as HF-060, `OWNER DECISION`.** The cheapest path (TDLib capture worker on the relay) adds a dependency and API credentials |
| 2026-11-18 phase 1: native backup round trip | Keep, P2 (HF-071, emulator) |
| 2026-11-18 phase 2: process death during recording | Keep, P2 (HF-071) |
| 2026-11-18 phase 3: video blur, tracking, voice pitch | **Retire to "not now"** (see 10). Rarely used; large |
| 2026-11-18 phase 4: bilingual datasets and replays | **Promote to P1 as HF-034** |
| 2026-11-18 phase 5: UI coverage and baseline profiles | Keep, P2 (HF-072) |
| 2026-11-18 phase 6: hosted CI | Keep, P2 (HF-073); needs the repository host arranged |

## Backlog

| ID | Pri | Title | Defects | Cx | Status |
|---|---|---|---|---|---|
| HF-001 | P0 | Time understanding: am/pm, relative, time-only, day parts, weekday rollover, Swahili period, title stripping | A1.1, A1.2, N5, N6, N7, D-06, D-07 | M | DONE (9e641ed) |
| HF-002 | P0 | Commitment detection without noun false positives | N10 | S | DONE (9e641ed) |
| HF-003 | P0 | Ask routing: news, finance, tasks, follow-ups, word boundaries, generic verbs | A1.3, A1.7, N8, N9, D-01–D-05 | M | DONE (4a43580); per-surface context not split (expiry only) |
| HF-004 | P0 | Finance direction, fee words, school fees, withdrawals, airtime, reversed income | A1.4, A1.5, N2–N4 | M | DONE (294f81d) |
| HF-004b | P2 | Amounts with cents round half-up (owner approved 2026-11-27) | N1 | S | DONE (44a846e) |
| HF-005 | P0 | Providers: AzamPesa, Selcom, DTB (added 2026-11-27), whole-word aliases | A1.6 | S | DONE (294f81d) |
| HF-006 | P0 | Sender-ID priority for provider detection | A1.6 | M | DONE (294f81d): sender decides first. Open: flag a personal number that claims to be a provider; exact sender IDs unverified on the phone |
| HF-007 | P0 | Relay: quarantine unreadable WhatsApp spool files | D-23 | S | DONE (cef9843) |
| HF-008 | P0 | Deleting a recording purges its transcript events, search rows and vectors | D-19 | S | DONE (8a62ea8); task evidence text the owner accepted is kept |
| HF-009 | P0 | TheftGuard: owner-gated Device Owner relinquish | D-24 | S | DONE (073e419); device NOT TESTED |
| HF-010 | P0 | Reminder channels: pre-alerts and review off the alarm channel; one sound for many overdue tasks | A1.10, A1.13 | S | DONE (6e07f8c) |
| HF-011 | P1 | Open the exact task, `setAlarmClock` for commitments | A1.12 | S | DONE (6e07f8c) |
| HF-011b | P1 | Done/Snooze buttons on reminder notifications (owner approved 2026-11-27) | A1.11 | S | DONE (d759228); device NOT TESTED |
| HF-012 | P1 | Configurable evening review time; quiet hours for non-alarm notices | — | S | DONE (6e07f8c): quiet hours cover task heads-ups; news has its own; brief is at an owner-chosen morning hour |
| HF-013 | P1 | Voice session: listen on open, speak a short answer without source IDs | A1.8, D-08, D-09 | M | DONE (46da41e); device NOT TESTED. Replies are still English-only (D-09 partly: English voice fallback) |
| HF-014 | P1 | Owner commands: idempotent execution, re-validation, template snapshot | D-11, D-12, D-13, D-14 | S | DONE (e26816c); per-process guard, not persisted |
| HF-020 | P1 | Indexes for hot queries (schema v22) | D-25 | S | DONE (c659cd6); host plans only, device timing NOT RUN |
| HF-021 | P1 | Coalesce ongoing and progress notification re-posts | D-28 | S | DONE (3acab6e): every notification is still captured (first post, at most one update per 10 min, removal); volume on the phone NOT MEASURED |
| HF-022 | P1 | Separate mail authentication failures from network failures | D-29 | S | DONE (88be2d4) |
| HF-023 | P1 | Bounded queries for widgets, Inbox, Money, Ask categories; remembered Flows | A1.19, A1.21, D-26, D-27 | M | DONE (c659cd6, 06aa58b): widgets, brief, spend totals, review candidates and storage sizes use bounded SQL; 16 composition-time Flows are remembered. Report pages that are opened rarely still load full tables. Inbox, Media, Everyday and Budgets paged in ab8d45e (host-tested; large-library behaviour NOT TESTED) |
| HF-024 | P1 | Record release-build failures; alerts for brief failure and cloud key failure | D-30, D-10 | S | DONE (88be2d4: brief, search index, recording recovery, restore follow-ups, mail accounts recorded in Needs attention; D-10 fixed with HF-010); cloud-key alert in c708423 |
| HF-025 | P1 | Ask search uses the full-text index, not the decrypt scan | A1.20 | S | DONE (c659cd6) |
| HF-030 | P1 | Ledger: corrected re-post after reversal | D-17 | M | DONE (0ca9f5d) |
| HF-031 | P1 | Person- and month-aware search | D-22 | M | DONE (d940e37) without a new table: names expand to saved handles in the existing FTS index; months filter by date. Open: citation check for model answers (moved to HF-051) |
| HF-032 | P1 | Interruption coordinator: quiet hours, dedup, budget, "not useful" | — | M | DONE (fac2a9c, 7124cc0, 200102d): shared quiet hours and daily caps for capture-problem alerts, task heads-ups and news follow-ups; a "Not useful" button halves that kind's cap for 30 days. Per-notice log dropped: per-kind counters in preferences were enough |
| HF-033 | P1 | Conditional reminders ("remind me Friday if Juma hasn't paid") | — | M | DONE (c554a4a): schema 23 adds `assistant_task.condition` |
| HF-034 | P1 | Scenario replay evaluation harness | — | M | DONE (d639f8f, 09ac3f7): `AssistantEvalTest` (bilingual time, finance, routing sets) and `TimelineReplayTest` (21-day synthetic timeline through the real pipeline with interruption and re-delivery; report in `build/reports/assistant-replay.json`). Retrieval and proactive-precision metrics remain evaluation-plan targets |
| HF-040 | P2 | Opt-in auto-post for trusted provider payments (owner approved 2026-11-27) | A1.15 | M | DONE (44a846e): off by default, Money › Accounts |
| HF-041 | P2 | Budget warnings and 30-day cash-flow in the brief | — | M | DONE (2c117e7, 9914212): budgets over or ahead of the month; 30-day cash-flow counts income seen monthly (e.g. salary) before warning about bills |
| HF-042 | P2 | Waiting-on includes notification-only chats | — | S | REJECTED: notifications never show the owner's own replies, so every such chat would look unanswered forever. Needs the WhatsApp relay (which sees outgoing messages) or Telegram capture |
| HF-043 | P2 | Reply through a live notification's reply action | A1.16 | M | DONE (8f9e8f8): in-memory while the notification shows; confirmation plus audit; delivery is up to the other app; device NOT TESTED |
| HF-044 | P2 | Missed-call follow-up from dialer notifications | A1.17 | S | DONE (368fd52): from the dialer notification, no call-log permission; OEM dialer formats NOT TESTED |
| HF-045 | P2 | Quick Settings tile and text-selection action | — | S | DONE (5136024); device NOT TESTED |
| HF-046 | P2 | LUKU tokens kept in captured text (owner approved 2026-11-27) | D-20 | S | DONE (44a846e) |
| HF-050 | P2 | Local-model fallback that emits existing `OwnerCommand` text | A1.9 | M | DONE (e72b40f): reminders, notes and cash only; output re-parsed by the rules and confirmed; on-device model quality NOT MEASURED |
| HF-051 | P2 | Router: real on-device provider, `InputKind`, citation check | D-15, D-16 | M | DONE (0c14409, f53a773): citation check; "On this phone" runs the installed model for every task. `InputKind` needed no callers: only owner text and public news text reach the router, while captured messages go to the on-device model directly |
| HF-052 | P2 | Interactive inference priority for background `generate` | A1.22 | S | DONE (0967063): background summaries run DEFERRED and wait behind the owner; a generation already running still finishes (the runtime has no abort); timing NOT MEASURED |
| HF-060 | P2 | Telegram capture (owner approved 2026-11-27) | — | L | DONE (672bc39): TDLib worker (tdl 8.1.0, prebuilt-tdlib 0.1008069.0), second relay instance, phone channel TELEGRAM; capture-only. Live pairing NOT TESTED |
| HF-061 | P2 | Web approvals through a phone-applied command channel | — | L | DONE (e5542f1): task Done/Snooze and "Not a payment" from the web, applied and audited by the phone, results shown on the web. Posting money and sends stay phone-only by design |
| HF-062 | P2 | Refuse a second phone resetting the web dataset | — | S | DONE (de8c58c) |
| HF-063 | P2 | Per-record deletion and retention for events and news | — | M | DONE (b0cc35a): daily prune of unlinked notification-removal records older than 30 days and unsaved news older than 180 days; "Delete this record" on the Source page (cleared, not removed, when something was made from it) |
| HF-064 | P2 | Location-aware reminders (owner Priority 3) | — | L | DONE (e2159c6): geofence per reminder around a saved place (150 m), re-registered on restore; rings once on arrival; device NOT TESTED |
| HF-065 | P2 | Assist context (screen text) behind an owner toggle | A1.18 | M | DONE (eef6725): off by default (Settings › This device); visible text only, passwords skipped; saved only on an explicit tap through the share intake; device NOT TESTED |
| HF-066 | P2 | Microsoft 365 mail via OAuth2 (XOAUTH2), owner approved 2026-11-27 | — | M | DONE (f0decce): device-code sign-in, owner's Azure client ID, no new library. Live Microsoft sign-in NOT TESTED |
| HF-070 | P1 | OxygenOS background survival verification | — | — | DEVICE |
| HF-071 | P2 | Emulator backup round trip and process death during recording | — | M | PARTLY DONE: `NativeBackupRoundTripTest` runs a full backup and restore through the app's SQLCipher database, Keystore vault and staging database on the API 35 fixture emulator (PASS). Open: forced process death during recording needs a test hook (the recording service is not exported and instrumentation dies with the app process) or the phone; host tests cover truncated-recording recovery |
| HF-072 | P2 | UI coverage and baseline profiles | — | M | OPEN; partly done: accessibility roles/semantics and Swahili for widgets, services and lock screen in ab8d45e. Baseline profiles and large-text/TalkBack checks remain |
| HF-073 | P2 | Hosted CI run | — | S | DONE: owner approved 2026-11-27; `.github/workflows/checks.yml` runs on every push (emulator job fixed in 5e1b912) |
| HF-074 | P3 | Adult classifier session reuse | D-31 | S | DONE (3d36074); no device timing |
| HF-075 | P3 | Relay TLS proxy config, web CSP/HSTS, async scrypt, systemd hardening | — | M | DONE (b8b7936, 1ee0d20): relay TLS blocks shipped commented out (8080/8081 are taken by other services on this PC); hardened web units installed and running; the HSTS nginx file is not yet installed here; relay and worker units verified with `systemd-analyze verify` only |
| HF-076 | P2 | Two notifications for one payment with no reference create two review items | D-18 | S | DONE: `crossSourceMatch` compares channels (source kind or app package) and follows a copy already marked duplicate back to its original; two equal payments from one app or as two SMS still both stay in review (`ReviewFixesTest`) |
| HF-077 | P3 | Media semantic search stops silently after 1,500 embeddings | D-21 | S | DONE: the cap stays; Search now tells the owner when the meaning scan stopped with segments unread (no host test: needs a configured embedding model) |

### Assistant improvement backlog — added 2026-12-07

These items extend the completed foundation above; earlier DONE statuses remain
historical implementation checkpoints, not proof that the new acceptance criteria
are met. Detail and acceptance criteria follow under each new ID.

| ID | Pri | Title | Depends on / extends | Cx | Status |
|---|---|---|---|---|---|
| HF-080 | P1 | Prompt soon after capture for missing categorization or clarification | HF-032, existing capture/review pipeline | M | DONE (ca0f89c, host tests; device NOT TESTED) |
| HF-081 | P1 | Apply person/date/thread/source filters to every retrieval path | HF-031 | M | DONE (ca0f89c, host tests; device NOT TESTED) |
| HF-082 | P1 | Claim-linked evidence and truthful citation states | HF-051 | M | DONE (ca0f89c, host tests; device NOT TESTED) |
| HF-083 | P1 | Explicitly local speech recognition across entry points | HF-013 | M | DONE (ca0f89c, host tests; device NOT TESTED) |
| HF-084 | P1 | Durable proposal identity and recoverable command execution | HF-014 | M | DONE (ca0f89c, host tests; device NOT TESTED) |
| HF-085 | P1 | Shared contextual conversation for Ask and voice | HF-003, HF-081–HF-084 | M | DONE (ca0f89c, host tests; device NOT TESTED) |
| HF-086 | P1 | Passage retrieval, bilingual embeddings and combined ranking | HF-081, HF-082 | M | DONE (ca0f89c; multilingual embedder f79996e: EmbeddingGemma 300M, 256 dims; Swahili recall and device speed NOT TESTED) |
| HF-087 | P2 | Temporal memory and commitment-specific resolution | HF-085, HF-086, HF-033 | M | DONE (ca0f89c, host tests; device NOT TESTED) |
| HF-088 | P2 | Practical daily planning and suggestion-level feedback | HF-032, HF-085, existing calendar/brief | M | DONE (ca0f89c, host tests; device NOT TESTED) |
| HF-089 | P2 | Bounded, supervised multi-step capabilities | HF-084–HF-087 | M | DONE (ca0f89c, host tests; device NOT TESTED) |
| HF-090 | P1 | Bilingual voice quality and responsive speech interaction | HF-083, HF-085 | M | DONE (ca0f89c; Swahili numbers/clock, TTS check and hands-free triage e94a2e0; device NOT TESTED) |
| HF-091 | P2 | Dated cash-flow projection with explicit coverage and assumptions | HF-041 | M | DONE (ca0f89c, host tests; device NOT TESTED) |
| HF-092 | P2 | Focused Home/Ask flows, localized copy and precise outcome states | HF-072, HF-085 | M | DONE (ca0f89c; Swahili widgets/services/lock screen ab8d45e; device NOT TESTED) |
| HF-093 | P1 | Held-out assistant-quality evaluations and release gates | HF-034; throughout implementation | M | DONE (ca0f89c, host tests; device NOT TESTED) |
| HF-094 | P2 | Review private web projections and personal-evidence cloud consent | HF-063, existing encrypted library | M | DONE (ca0f89c, host tests; device NOT TESTED) |
| HF-095 | P2 | Targeted WhatsApp dependency remediation and regression audit | Existing worker/relay checks | S | DONE (ca0f89c, host tests; device NOT TESTED) |

### HF-080 Capture-time categorization and clarification (P1, M)

- **Trigger:** after a newly captured SMS, message or email has been persisted and
  processed locally, prompt when its category/type is unresolved or a relevant
  candidate needs information such as account, merchant, purpose, responsible
  person, amount meaning or due time. Confidently handled items need no question.
- **Timing:** use a short configurable delay, targeting a prompt within a few
  minutes after local processing when Android permits. Show it immediately in the
  app when appropriate. Report delayed delivery honestly; do not promise exact
  background timing or wait for the evening review by default.
- **Interaction:** show the source, proposed interpretation and only the missing
  details; offer category/account choices or a short text/voice answer, plus
  Later, Edit and Not relevant. For example: “TZS 15,000 to this merchant — Food
  or Business?” or “Is this your promise or Asha's, and when is it due?”
- **Reuse:** extend the existing source-linked review queue, finance candidates,
  merchant mappings and task proposals. Save confirmed mappings with the correct
  provider/account/person scope so repeated items need fewer questions. Ask before
  overwriting a conflicting saved mapping. A category answer alone must not imply
  approval to post money, schedule an ambiguous task or send a message.
- **Attention/privacy:** use the interruption coordinator, quiet hours, grouping
  and caps; group bursts into one review notification. Keep source content private
  on the lock screen. Re-delivery or an SMS/notification/relay copy must not create
  another question for the same decision. Do not ask about obvious noise or
  authentication content; capture policy remains unchanged.
- **Lifecycle:** persist unresolved questions and Later choices across restart;
  cancel stale prompts when another entry point resolves the item. Evening closing
  contains only remaining questions and unlogged-cash checks, not decisions already
  answered during the day. Capture/processing failures go to source health rather
  than being mislabeled as an uncategorized message.
- **Acceptance/tests:** synthetic SMS, linked-message and email fixtures each
  produce one actionable question when needed and none when already resolved;
  cover duplicates, bursts, quiet hours, denied notification access, process death,
  snooze, stale actions, learned mappings and approval boundaries. Measure prompt
  latency, questions resolved during the day and unresolved items at evening close.

### HF-081 Consistent retrieval scope (P1, M)

- Resolve person, date, thread and source filters once and apply them to keyword,
  semantic and saved-memory retrieval before ranking or generating an answer.
- Reuse `AssistantEngine`, `SearchScope` and the existing indexes. Acceptance:
  person/month questions exclude out-of-scope semantic hits and memories, including
  same-name people and mixed English/Kiswahili queries; test each retrieval path.

### HF-082 Evidence and citation integrity (P1, M)

- Separate consulted records from claim-supporting citations. An answer with no
  valid citation must not list every supplied source as if the model cited it.
  Build the allowed citation set from the exact passages actually sent, including
  after truncation; preserve evidence spans and audio timestamp links.
- Reuse `Citations` and `AssistantEngine.grounded`. Test uncited claims, invented
  IDs, correct IDs supporting the wrong claim, missing evidence and truncated
  context. Mark unsupported interpretation or abstain; evaluate claim support with
  human-reviewed examples rather than treating identifier validation as proof.

### HF-083 Explicitly local recognition (P1, M)

- Reuse the explicit on-device recognition path across Ask, system assistant and
  voice shortcuts. `EXTRA_PREFER_OFFLINE` on an external recognition activity is
  not a local-only guarantee. When local recognition/language support is missing,
  explain the limitation and retain typed input without silently using a network
  recognizer. Test availability, denial and interruption; verify on the phone last.

### HF-084 Durable owner commands (P1, M)

- Replace the process-local object-identity guard with persisted proposal IDs,
  approval/execution states and recorded outcomes. Transactionally apply database
  mutations; recover scheduling separately and revalidate stale proposals.
- Test double confirmation, process death between mutation and scheduling,
  partial failures, cancellation and recovery without duplicate tasks or money
  candidates. Preserve the stronger existing outbound-send approval state machine
  and its UNKNOWN outcome when delivery cannot be established.

### HF-085 One contextual assistant (P1, M)

- Share a bounded session context between Ask and voice: person/topic, selected
  evidence, unresolved clarification and pending proposal. Keep sessions isolated
  and expire sensitive/stale context. Retain deterministic money/date/execution
  logic and use the installed local model for interpretation/explanation when
  available; keep the model-free fallback. Move routine model routing out of the
  conversation's decision path while retaining visible cloud choice/consent.
- Acceptance: “What did Asha promise about the invoice?” → “Was that before our
  meeting?” → “Draft a follow-up referring to it” resolves the same evidence and
  person, asks when ambiguous, and sends nothing without approval. Test topic
  changes, session isolation and model absence as well as successful follow-ups.

### HF-086 Passage and bilingual retrieval (P1, M)

- Index bounded passages with source offsets, thread context and audio timestamps;
  retrieve relevant passages and neighbours rather than document prefixes. Combine
  lexical and semantic candidates through one ranking step using HF-081 filters.
- Benchmark compatible multilingual embedding candidates on English↔Kiswahili
  questions, informal language, long emails and transcripts with late evidence.
  Select/pin a runtime/model only from measured quality, memory and latency; do not
  assume the current English-focused embedder establishes Kiswahili retrieval.
  Keep Room and existing adapters; add no external vector service by default.

### HF-087 Temporal memory and specific commitments (P2, M)

- Extend existing memory with validity, supersession, confirmation and typed links
  only where a concrete query needs them. Preserve original evidence while letting
  an owner correction determine the current fact. Test changed preferences,
  rescheduled meetings, contradictions and questions about past versus current facts.
- Resolve conditional reminders against the particular thread/commitment/debt:
  an unrelated reply or payment by the same person must not close it. Uncertainty
  remains visible. Reuse Room rather than introducing a graph database.

### HF-088 Planning and useful proactivity (P2, M)

- Extend briefs with a few explained, actionable suggestions using deadlines,
  owner priorities, task duration and calendar free time. Calendar writes remain
  proposals. Record acceptance, dismissal, completion and Not useful per suggestion
  so repeated irrelevant suggestions can improve without muting owner alarms.
- Test free-slot/conflict handling, quiet hours, attention caps, stale suggestions
  and feedback; measure usefulness and completion, not notification count alone.

### HF-089 Supervised multi-step capabilities (P2, M)

- Extend typed commands/proposals for a few concrete sequences: find an agreement
  → prepare a follow-up → propose a reminder; match receipt → payment → propose a
  correction; assemble meeting context from messages/documents/commitments.
- Bound steps and persist progress, cancellation and outcomes through HF-084.
  External effects need explicit approval; WhatsApp Web remains capture-only.
  Test interruption, replay, stale evidence, partial completion and unauthorized
  action attempts. Do not introduce a general autonomous workflow framework.

### HF-090 Bilingual voice quality (P1, M)

- Evaluate English/Kiswahili code switching, Tanzanian names, Swahili clock times
  and spoken money amounts; measure command success and critical-field accuracy,
  alongside transcription error. Compare existing speech/language candidates before
  choosing larger models. Add partial transcription and interruptible spoken
  answers where supported, with honest fallback and cancellation behaviour.
- Keep actual recognition, TTS availability and sustained phone latency separate
  from host/parser scores. Never treat a wrong amount/person/time as harmless
  transcription noise; clarify uncertain critical fields before applying a proposal.

### HF-091 Dated financial projection (P2, M)

- Extend deterministic cash flow with a dated running balance and earliest
  shortfall, so a bill due before salary is not hidden by a positive end balance.
  Show assumptions, unknown bill amounts, account coverage and unlogged-cash gaps.
- Test ordering, same-day events, reversals, uncertain income and integer exactness.
  Keep trusted-payment auto-post off until actual provider senders/templates are
  verified; synthetic fixtures do not establish live-provider authenticity.

### HF-092 Focused UI and truthful outcomes (P2, M)

- Prioritize Ask, needs-attention and recent outcomes on Home; move specialist
  shortcuts to their relevant areas. Integrate HF-080 questions without creating
  another competing inbox. Distinguish draft prepared, send accepted, delivery
  unknown and reminder scheduled in every entry point.
- Extend HF-072 with Kiswahili copy, large text, TalkBack and interrupted-flow
  verification. Keep baseline/profile work under HF-072; avoid unrelated cleanup.

### HF-093 Assistant-quality release gates (P1, M)

- Extend HF-034 and `08-evaluation-plan.md` with held-out cross-source, multi-turn,
  bilingual, temporal, contradictory, missing-evidence and interrupted-action
  scenarios. Add HF-080 daytime clarification/evening carry-over scenarios.
- Proposed initial targets: ≥90% supported end-to-end scenario completion, ≥90%
  retrieval recall@10 and ≥95% human-reviewed claim support; zero unauthorized
  external actions and duplicate completed actions/ledger postings in replay.
  These are new targets, not achieved results or a claim of absolute safety.
- Separate deterministic fixture scores, actual model scores, private owner
  calibration, emulator results and phone evidence. Track p50/p95 latency, peak
  memory, cold/warm model behaviour and sustained battery/thermal cost by workload.
- Extend HF-071 with interrupted commands/background jobs, recording process death,
  permission revocation and restore failures on the emulator before final phone
  acceptance. Keep privacy/approval gates intact during fault injection.

### HF-094 Personal-evidence privacy boundaries (P2, M)

- Evaluate selective encrypted web projections using the existing encrypted library
  design; document the tradeoff before changing the intentionally plaintext mirror.
  Keep record deletion and derived/search copies consistent with HF-063.
- Before adding cloud reasoning over personal evidence, require explicit
  source/category consent and an understandable preview of what leaves the phone.
  Cloud stays optional/off by default; no new provider or routine media upload is
  implied. Test excluded data, revocation and deletion propagation.

### HF-095 WhatsApp dependency remediation (P2, S)

- Review the 2026-12-07 lockfile audit: six moderate findings and the critical-rated
  Windows-specific `cross-spawn` advisory. Assess platform/reachability rather than
  declaring the Linux relay exploitable. Apply targeted compatible fixes and rerun
  worker/relay capture and spool tests; do not blindly accept npm's suggested
  `whatsapp-web.js` version change. Major/provider changes still follow the existing
  owner-decision rules. Add a repeatable dependency audit to existing CI checks.

## Item details

Each item lists:
- problem → solution;
- code to reuse;
- files;
- acceptance criteria;
- tests;
- risks;
- migration.

### HF-001 Time understanding (P0, M)
- **Problem:** "5:30pm", "in 20 minutes", "baada ya saa moja", "at 17:00", "tonight", "leo usiku", "next friday" and "the 1st" are misread or rejected. Swahili period words lose to a digital time.
- **Solution:** extend `TaskExtractor`:
  - am/pm before the 24 h pattern;
  - a period word (asubuhi/jioni/usiku) shifts a 1–12 digital hour;
  - relative offsets (`in N minutes/hours`, `baada ya dakika/saa N`, Swahili number words);
  - time-only means today, or tomorrow if passed;
  - day-part defaults (tonight/usiku 20:00, jioni 18:00, asubuhi 08:00);
  - "next <weekday>" and a passed same-day weekday roll a week;
  - ordinal "1st/tarehe N" means the next such day of the month.
  
  `stripWhen` removes every matched time phrase.
- **Reuse:** `TaskExtractor`, `SwahiliTime`, `AssistantCommands.stripWhen`.
- **Files:** `A/tasks/TaskLogic.kt`, `A/assistant/AssistantCommands.kt`.
- **Acceptance:** every example in A1.1, A1.2, N5–N7, D-06 and D-07 gives the expected time and title.
- **Tests:** `TaskLogicTest` (am/pm, day parts, Swahili period), `AssistantCommandsTest` (relative, time-only, rollover, titles).
- **Risk:** captured messages ("nitakutumia kesho") must keep their existing behaviour.
- **Migration:** none.

### HF-002 Commitment false positives (P0, S)
- **Problem:** "umerudi" and "umeongezeka" in news text become tasks.
- **Solution:** require a subject-prefixed future or promise form (`nita-`, `tuta-`, `uta-`, `ata-` + verb), or the English promise words. Drop the loose `-ta-` infix match.
- **Files:** `TaskLogic.kt:58`.
- **Tests:** `TaskLogicTest.nounsWithTaAreNotCommitments`; the existing commitment tests still pass.

### HF-003 Ask routing (P0, M)
- **Solution:**
  - (a) `news.ask` returns null when nothing matches, so routing continues.
  - (b) "taarifa/habari" count as news only without a finance, task or calendar word.
  - (c) brief only on the whole words "brief/muhtasari" with no finance word.
  - (d) task listing includes overdue items and matches "what do I have", "nina nini", "kazi", "majukumu", "reminders" and singular "task".
  - (e) finance follow-up requires a finance word or a short follow-up shape, and never takes task, calendar or news words. Keep the context per surface and expire it after 10 minutes.
  - (f) `QueryDates` uses word boundaries and checks keshokutwa first.
  - (g) remember, received, finish and move commands need their full command shape. "remember when…?" questions and "i received a message" fall through.
- **Files:** `A/assistant/AssistantEngine.kt`, `AssistantCommands.kt`, `A/news/NewsAsk.kt`, `A/news/NewsRepository.kt`.
- **Tests:** a new `AssistantRoutingTest` driving `AssistantEngine.route`-level decisions (no database), plus parser tests.
- **Risk:** news phrasing regressions; existing `NewsRuntimeTest` cases must pass.

### HF-004 Finance parsing (P0, M)
- **Solution:**
  - Owner-side verbs decide direction: "debited/paid/sent/umelipa/umetuma" outrank a later "credited to X". "credited to <name>" counts as outgoing.
  - Fee words: `fees?|charges?|transaction cost|makato|gharama|tozo|levy|ada ya muamala`. Plain "ada" is a fee only with "ya muamala" or after the main amount.
  - Cents round half-up to whole shillings and are flagged in evidence, never dropped.
  - Withdrawals (umetoa/withdrawn) become EXPENSE with category Cash.
  - Airtime, bundle and LUKU purchases (umenunua/bought) become EXPENSE with a matching category.
  - "you received … reversed" gives an outflow.
- **Files:** `A/finance/Money.kt`.
- **Tests:** a `FinanceTest` case per defect; `golden.json` unchanged.
- **Risk:** the review queue still catches mistakes; nothing auto-posts.

### HF-005 Providers (P0, S)
- **Solution:**
  - Add AZAMPESA and SELCOM.
  - Use whole-word aliases, checking longer aliases first, so "azampesa" no longer matches "mpesa" and "nbcnews" no longer matches "nbc".
- **Files:** `Money.kt`.
- **Tests:** `FinanceTest.azamPesaIsNotMpesa`, `selcomCreatesCandidate`.

### HF-006 Sender-ID priority (P0, M)
- **Solution:**
  - A known sender-ID map (e.g. `M-PESA`, `AirtelMoney`, `MIXX BY YAS`, `HaloPesa`, `AzamPesa`, `SELCOM`, `CRDB BANK`, `NMB`, `NBC`) decides the provider when the SMS address matches.
  - Text aliases are the fallback only for non-SMS sources and unknown senders.
  - SMS from an ordinary phone number that claims a provider gets the evidence note "sender not a known provider ID".
  - The exact sender strings are an **unverified assumption** until checked on the phone, so the map must be owner-editable later and never blocks review.
- **Files:** `Money.kt`, `A/finance/FinanceRepository.kt`.
- **Tests:** `FinanceTest.senderIdWinsOverText`, `personalNumberClaimingMpesaIsFlagged`.

### HF-007 Relay spool quarantine (P0, S)
- **Solution:** in `drain_spool`, move a file that fails to decrypt or parse to `rejected/`, count it in status, and keep draining.
- **Files:** `server/app/whatsapp_web.py`.
- **Tests:** pytest with a corrupt file sorted before a valid one.

### HF-008 Transcript purge on delete (P0, S)
- **Solution:** when deleting a media item, also delete its `media_transcript`, `media_ocr` and `media_labels` source events. That covers their FTS rows, semantic vectors and processing rows, provided no ledger evidence references them; any referenced event is redacted instead of deleted.
- **Files:** `A/media/MediaVault.kt`, `A/data/EventDatabase.kt` DAO.
- **Tests:** a host test showing that searching for the transcript text after deletion returns nothing.

### HF-009 Device Owner relinquish (P0, S)
- **Solution:** a biometric-gated "Remove TheftGuard device control" action. It disarms, restores the saved policies (or the safe defaults if the snapshot is missing), then calls `clearDeviceOwnerApp`. Document it in the README.
- **Files:** `A/guard/GuardRecovery.kt`, `A/guard/GuardPage.kt`.
- **Tests:** a unit test for the restore defaults when the snapshot is missing.
- **Device:** NOT TESTED.

### HF-010 Reminder channels (P0, S)
- **Solution:**
  - Channel `task-heads-up` (DEFAULT importance, normal sound) for the 24 h and 2 h alerts.
  - `commitment-reminders` (alarm) only for the due and overdue alerts.
  - `daily-review` (DEFAULT) for the evening review.
  - Overdue alerts share a group with a summary and `setOnlyAlertOnce` on repeats.
- **Files:** `A/tasks/TaskScheduler.kt`, `A/tasks/TaskLogic.kt`.
- **Tests:** a channel-selection unit test on a pure function.
- **Migration:** new channels, created on first use.

### HF-011 Reminder actions and alarm API (P1, M)
- **Solution:**
  - Done and Snooze actions go to the existing receiver, which calls `TaskScheduler.action`.
  - The content intent opens `hellfire://task/<id>`.
  - Use `setAlarmClock` when exact alarms are allowed.
- **Tests:** a pure-function test of the action intent extras.
- **Device:** heads-up and DND behaviour NOT TESTED.

### HF-012 Review time and quiet hours (P1, S)
- **Solution:**
  - An owner setting for the review hour (default 21).
  - Quiet hours (default 22:00–06:30) defer the brief, review and heads-up notices. Due and overdue owner alarms are never deferred (locked requirement 9).

### HF-013 Voice session (P1, M)
- **Solution:**
  - Start listening when the session is shown (unless locked).
  - Speak the answer automatically, using a short spoken form with no source IDs or footers.
  - Accept a spoken "yes/ndiyo/confirm" or "no/hapana/cancel" for a pending proposal; the tap stays available.

### HF-014 Owner command safety (P1, S)
- **Solution:**
  - The source id is derived from the proposal (`sha256(utterance|proposedAt)`), so a second confirm is a no-op.
  - Re-check that the due time is in the future at execute.
  - `UseTemplate` executes the snapshot that was shown.
  - The snooze text states the actual minutes.

### HF-020 Indexes (P1, S)
- **Solution:** schema v22 migration with only `CREATE INDEX IF NOT EXISTS` on:
  - `source_event(receivedAt, id)`, `source_event(source, occurredAt)`;
  - `event_processing(state)`;
  - `ledger_entry(occurredAt)`;
  - `finance_candidate(state, occurredAt)`;
  - `communication_message(occurredAt)`.
- **Tests:** `DatabaseMigrationTest` to v22, and the exported schema.
- **Risk:** index size; measure on device.

### HF-021 to HF-025
See `05-performance-reliability-security.md` §4 for the evidence and verification steps of each.

### HF-030 Re-post after reversal (P1, M)
- **Solution:**
  - Reversing an entry that came from a candidate returns the candidate to REVIEW.
  - The new post uses a fresh dedupe key that includes the reversal id.
  - The reversal is dated at the original `occurredAt`, so period totals net to zero in the original month.

### HF-031 Person- and month-aware search (P1, L)
- **Solution:**
  - A `source_party(sourceId, handleKey, role)` table, filled at capture and backfilled, plus an index.
  - Search resolves names through `person_contact` and `person_alias` to handle keys.
  - Month names in English and Kiswahili become date filters.
  - Grounded answers show only the sources the model actually cited.
- **Acceptance:** the "Asha / invoice / September" trace in 03 §B6 returns her messages from September.

### HF-032 Interruption coordinator (P1, M)
- **Solution:** one `Interruptions` gate plus a `notice_log` table, as described in 03 §B5.3.
  - News, capture gaps, the brief and future nudges go through it.
  - Owner-activated task alarms bypass the budget.

### HF-033 Conditional reminders (P1, M)
- **Solution:**
  - A nullable `condition` on `assistant_task` (`DEBT_UNPAID:<person>`, `NO_REPLY:<handle>`).
  - It is evaluated at fire time with the existing `Debts` and `Waiting` code; a met condition closes the task with the audit entry `CONDITION_MET`.
  - Voice grammar: "remind me <when> if <person> hasn't paid / replied".

### HF-034 Scenario replay harness (P1, M)
See `08-evaluation-plan.md`.

### P2 and P3
Each P2/P3 item has its problem and solution in the matching section of 03, 04 or 05. Owner-decision items are not started without approval.
