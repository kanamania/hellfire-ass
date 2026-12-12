# HellFire Ass redesign: decisions log

Decisions made where `HANDOFF.md` was unclear or a screen was marked *not drawn*. Newest entries are added at the end of each step.

## General

- **Branch.** The brief says the worktree is on `ui-redesign`; the actual worktree branch is `feat/ui-redesign` (created for steps 1–2 earlier). Work stays on that branch; no new branch was created. **Status 2026-11-16:** the branch is merged into `main` (`49f2722`, then `566a291` for the Money entry pickers); the worktree and branch have since been removed.
- **Fonts.** Inter and Space Grotesk are bundled as OFL variable fonts in `res/font` (licences in `assets/licenses`). Google downloadable fonts would add a runtime network call, which §1 forbids. Adds about 1 MB to the APK.
- **Icons.** The design's outline SVG icons are ported to `ImageVector`s (`ui/theme/Icons.kt`) instead of adding an icon library.
- **Dark theme.** Derived from the §3 tokens (not designed). Same roles, dark surfaces `#0E1013` / `#181B20`, lighter accents so text keeps at least 4.5:1.
- **No navigation library.** A saveable route stack (`Route`) plus `BackHandler` covers 5 tabs and the pushed screens. Avoids a new dependency for one use.
- **Glance.** `androidx.glance:glance-appwidget` and `glance-material3` 1.1.1 are the only new dependencies, because §8 names Jetpack Glance and `GlanceTheme` colour providers. Both are the same library family.

## Step 1 · Theme and components

- Extra neutral tokens found in the design files but not in the §3 table were added (`subtle #F7F8FA`, `fill #F1F3F5`, `track #E9ECEF`, `faint #8A929C`, `bodySecondary #3D444D`, `handle #D3D8DE`, `info #1D4ED8/#E8F0FF`, `onSuccessContainer #14532D`).
- Material 3 components used by older screens inherit the tokens through the colour scheme, so un-redesigned fields and buttons already look consistent.
- The table component pins the first column and scrolls the rest horizontally, as in the report mockups.

## Step 2 · Navigation

- **Routes.** Pushed screens are a `Route(screen, arg)` stack saved across process death. Tabs reset the stack. Back pops the stack, then returns to Home.
- **Deep links.** `hellfire://…` URIs (`ask?voice=1`, `money/cash`, `money/review`, `task/<id>`, `draft/<id>`, `note`, `settings/permissions`, `report/money?category=…`) are handled by the activity, which is now `singleTop` with `onNewIntent`. They are only sent as explicit intents (widgets, reminder notifications), so nothing new is exported. The assist gesture maps to `hellfire://ask`.
- **First run.** The app opens on Setup until the owner taps Continue or Skip (`ui/setup_done` preference). Previously it always opened on the Setup tab.
- **Status messages** from permission flows show as a dismissible banner over the current screen instead of a line at the top of every tab.

## Step 3 · Home, Money, Tasks, Inbox, Ask

- **Where the old tab features went.** Nothing was removed. Moved items:
  - Add account → Money › Accounts (tap the balance card).
  - Local-model payment extraction → Settings › On-device models.
  - Reminder access, nightly review switch and overdue interval → Settings › Reminders.
  - Email and WhatsApp account setup and sync → Settings › Email / WhatsApp.
  - Personal memory and typed JSON proposals → Settings › Memory and proposals.
  - System assistant session test → Settings › This device.
  - Ledger reversal → the Transaction page (Money › Recent row).
- **Payments: Confirm opens a review sheet.** The card's Confirm opens a sheet with the source message and editable values; the sheet's "Confirm · post TZS …" button is the explicit approval and replaces the old pop-up dialog. "Not a payment" lives in that sheet (the mockup card has two buttons).
- **Change category on a posted entry.** The design's Transaction page has "Change category". Implemented as `FinanceRepository.recategorize`: changes only the category label of an original payment, never amount, account, fee or balance; audited as `OWNER_LEDGER_RECATEGORIZE`. Fee and correction entries are refused. Amount fixes still need a reversal.
- **Tasks: "Add task" on a proposal card activates it directly.** The card shows the quoted message, title and suggested time, and the tap is the owner's confirmation. Task changes are reversible, unlike sends or ledger posts.
- **Tasks checklist.** Tapping a row's checkbox marks it done immediately with a 6-second Undo (`TaskScheduler.reopen`, audited). The chevron opens the task page (snooze, reschedule, source).
- **Quick add** parses dates with the existing `TaskExtractor`; with no date it suggests the next full hour. It opens the edit sheet and stores nothing until "Add task".
- **Inbox contents.** Email/WhatsApp messages, SMS, notifications the classifier labels `MESSAGE` or `FINANCE_CANDIDATE` (system and promo notifications are left out), and media items. WhatsApp/Gmail notifications go under their channel; call recordings under Calls. Pills: "Payment to confirm", "Task found", "Added to Money", "Summary ready".
- **Approve and send keeps a confirmation dialog** showing channel, recipient and full text, because a send cannot be undone. Sent and failed drafts appear under the list with their delivery state.
- **Ask.** One chat. "On this phone" uses the offline evidence engine (answers, sources and command proposals); choosing an AI task or model uses the existing router, which still enforces cloud consent, redaction, the budget cap and fallbacks. Chat history is kept in memory only. Spend answers gained an optional structured total and per-category breakdown, computed with the same confirmed-only rules as `FinanceRepository.summary`.
- **Voice input** uses Android's speech recogniser intent with `EXTRA_PREFER_OFFLINE`. Whether it stays offline depends on the phone's recogniser; HellFire itself makes no network call.
- **Home "Up next"** shows active tasks due before the end of tomorrow, plus the 21:00 nightly review when it is on. "Needs you" also lists unfinished nightly reviews.

## Step 4 · Setup and Settings

- **Setup rows map to real Android state:**
  - Notifications = notification-listener access.
  - SMS = owner-enabled capture and read permission.
  - Microphone = record permission and notification posting (recording must show its notification).
  - On-time reminders = exact-alarm access and notifications.
  - Phone assistant = HellFire voice service selected.
  - Run in background = battery-optimisation exemption. The ColorOS auto-launch caveat is in that row's detail.
- **Leaving first-run Setup.** Back, Continue and Skip all mark it seen. Everything stays reachable in Settings › Permissions and capture, which reuses the same rows.
- **Permissions and capture** also holds what was the Capture tab: listener and SMS status, processing queue, per-source audits, resume processing, SMS history sync, per-app processing switches, the synthetic test event and "Delete captured events" (still only possible with capture turned off).
- **Settings groups** follow the mockup (Access, AI, Connected accounts, Your data), with extra rows for Reminders, Memory and proposals and Recordings, which have no other home. Subtitles are live: setup count, cloud state and provider count, imported models, this month's AI spend, mail and gateway state, memory count, originals count and last backup time.
- **Monthly AI budget** opens the Cloud AI screen in a budget-only mode (cap, month spend, usage) instead of a separate copy of that logic.
- **Restyled "not drawn" screens** keep their fields, wording and behaviour, grouped into cards: Cloud AI, On-device models, Recordings (import and analysis, conversation monitoring, originals, the 60-second microphone test), Encrypted backup and This device.
- **Last backup time** is stored in preferences on successful export so Settings can show it.

## Step 5 · Reports

- **Shared range.** One app-wide date range (Today, last 7 days, this month, Custom via the Material date-range picker), set on the hub or from any report's dark date chip. "Week" means the last 7 days including today.
- **Chart buckets:**
  - 4 × 6 hours for one day.
  - Daily up to 14 days.
  - The mockup's four week-blocks (1–7, 8–14, 15–21, 22–end) for a calendar month.
  - Otherwise 7-day blocks, at most about 12.
- **Money figures.** Built from confirmed ledger entries only; candidates never appear. "Expenses" is expenses net of refunds and **excluding fees**; fees are their own KPI, and Net = income − expenses − fees (the mockup's figures add up this way). Own transfers are left out of income and expenses and shown in the Accounts footer. A reversal counts under the kind of the entry it reverses, as in `FinanceRepository.summary`. "vs previous" compares with the period of equal length just before.
- **Money groups:** category, account, week, day (provider grouping removed by owner request on 2026-11-14). The mockup also mentions merchant; posted entries don't store a merchant, so merchants are in Accounts › "Who you pay most", grouped by description, with "Name it" for unnamed Lipa namba numbers. Category rows drill to the category list → transaction → source; account rows drill to the statement.
- **Accounts.** Opening = sum of entries before the range; in/out exclude fees; closing = opening + in − out − fees (unit-tested). Balance lines use one scale per account, as the mockup says. The statement shows a running balance.
- **Capture "needs attention".** Failed and pending processing, plus **"not understood"**: a message the classifier marked as financial that produced no payment candidate and no ledger entry. That is the case the Fix-SMS mockup describes. Rows group by app or SMS sender (the sender is decrypted on the phone for the report only) and drill to the sender's events, then to Fix (for failed or unread) or the source record.
- **Fix a captured message.** Shows a clearly labelled guess (direction words plus the first TSh amount). "Add as income/expense" creates a normal payment candidate in Money › To confirm, never a ledger entry. "Try again" re-queues processing for that one event.
- **Tasks report.** Outcomes: on time, done late, done with time unknown, still overdue, not due yet, waiting for review. Until step 6 adds completion times, done tasks show "done, time unknown". Snooze counts come from the action audit.
- **Messages report.** Received = incoming email and WhatsApp messages. "Sent by you" = drafts the channel accepted (submitted, confirmed, delivered or read), all owner-approved. The funnel is drafted → approved → sent → confirmed.
- **Media length.** Taken from the saved length (step 6), else the last transcript timestamp, else "unknown".
- **AI usage** reads the router's metadata audit until step 6 adds a longer per-request log.
- **Export.** PDF via Android `PdfDocument` (title, scope, KPIs, a bar chart of the table's main figure, table and totals), CSV of the table, or CSV of every record, with an optional source-ID column. Saved only through the Android file picker; nothing is uploaded. CSV cells starting with `= + - @` (and not numbers) are prefixed with `'` so spreadsheets don't run them as formulas.
- **Sheets scroll.** Bottom sheets now scroll; long sheets such as payment confirmation were cut off on a phone-sized screen.

## Step 6 · Schema additions (Room v9 → v10)

- **`assistant_task.completedAt`** (nullable). Set when the owner marks a task done; cleared by Undo / "Not done yet"; not set for rejected tasks. The migration **backfills it from the existing `OWNER_TASK_DONE` action audit** (latest record per task). That is real recorded evidence, so those tasks get a true on-time/late result. Done tasks with no audit stay "done, time unknown", as §6 asks.
- **`media_item.durationMs`** (nullable). Saved at import from Android's `MediaMetadataRetriever` for audio/video picked through the file picker, and computed from the captured PCM length for in-app recordings. Folder imports and older items have none; reports fall back to the last transcript timestamp, then "unknown". No backfill.
- **`ai_usage` table.** One row per finished request attempt: request ID, time, task, provider, model, result, input/output tokens, estimated micro-USD. Written through a new `onRecord` hook on `AiRouter`; prompts and answers are never passed to it. On first start after upgrade, the router's existing encrypted audit (the last 100 attempts) is copied once so earlier usage appears in reports.
- **Migration** is additive only (two `ADD COLUMN`s, one `CREATE TABLE` and index), with no destructive fallback. Tested from a real v9 database built from the exported schema, and run on the emulator against the existing encrypted v9 data.
- **Backups.** New archives are written as schema 10 and include `ai_usage`. **Schema 8 archives still restore**: their tables lack only the columns added after schema 8 (which restore as NULL), and `ai_usage` is simply absent. Archives with unknown columns, or missing any other column, are still refused. Before this change, adding columns would have made every existing backup unrestorable.

## Step 7 · Home screen widgets (Room v10 → v11)

- **New data (v11 migration, tested):**
  - **Tasks** gain `direction` (I_OWE / OWED_TO_ME / NONE), an optional display-only `amount`, `kind` (TASK / BILL) and `repeatMonthly`. Existing commitments extracted from messages get a direction from who the extractor said does it (owner → I owe, other → owed to me); owner-typed tasks stay NONE. Owners set direction, amount, bill and monthly repeat in the task edit sheet. A done repeating bill schedules next month's bill from the same evidence (audited `OWNER_BILL_REPEAT`).
  - **`category_budget`** (category, month, amount), edited in Money › Accounts › Monthly budgets.
  - **`provider_balance`**: the newest balance stated in a provider SMS ("Salio jipya ni…", "New balance…"). An older or replayed SMS never overwrites a newer one. Display only; never in ledger totals.
- **Backups** move to schema 11 and still restore schema 8 and 10 archives (new columns take their defaults).
- **Widget data:**
  - "Bills coming up" are active BILL tasks due within 14 days.
  - "Replies waiting" are email/WhatsApp threads whose latest message is incoming (last 7 days), plus SMS senders whose latest message is incoming. A tap opens the waiting draft's approval if one exists, else the message.
  - Nightly review counts payments waiting for review, broken down as unknown merchants (Lipa namba without a saved name), entries with no reference, and unfinished nightly-review days ("cash gaps").
  - Capture health counts the sources the owner turned on (notifications always, then SMS, email and WhatsApp if set up): all working = green, some = amber, none = red.
  - Budget pace compares the share of the limit used with the share of the month gone: more than 5 points ahead = "Ahead of pace".
  - Wallets show the SMS balance per provider account; cash accounts show their ledger balance.
- **Privacy:**
  - Every amount and preview starts hidden. Settings › Home screen widgets has a per-widget "show" switch (per widget type, not per placed instance) and a global "Hide all amounts" that wins.
  - Wallet balances additionally need a tap and hide again after a minute (a one-shot WorkManager job, not a timer).
  - The Ask widget's last question and answer are stored in the encrypted secret store.
- **Nothing sends from a widget.** The only in-widget actions are the promise checkbox (marks done; audited, same path as the app) and Wallets reveal/hide. Name, Reply, Review and "+ Cash" open the app on the approval screen.
- **Recording from the widget** always opens a small activity. It stops a running recording, or starts one through the same consent and exclusion check as Recordings (MicrophoneService re-checks saved exclusions). Consent is asked the first time in a session (60 minutes in this process; never stored). It runs as the existing visible foreground service with its notification, never auto-restarts, and queues local transcription once saved. Glance can't run a live timer, so the widget shows "Recording since HH:mm" instead of a ticking clock.
- **Freshness:**
  - Widgets update from a Room invalidation observer on ledger, candidates, accounts, tasks, reviews, messages, drafts, media, budgets, balances, merchant names and integration state, debounced to one refresh. That catches every write path, which is the same effect as calling `update` from each repository.
  - The 21:00 nightly alarm triggers a refresh so the briefing switches to evening.
  - There is no periodic timer (`updatePeriodMillis = 0`), and each widget shows "as of HH:mm".
- **Look:**
  - §3 tokens through `GlanceTheme` (light and dark), 22 dp corners, system sans as §8 says.
  - The stack bar, sparkline and budget ring are drawn to bitmaps, because Glance can't draw shapes.
  - Category colours follow §8.
- **Previews (owner request).** Every widget has an Android 12+ `previewLayout` that draws its real layout with sample content and masked amounts, themed light/dark, instead of the app icon in the widget picker. Android 10–11 launchers still show the icon.
- **Large sizes (owner request).** Widgets render at their exact placed size and fill it:
  - Lists grow with height.
  - Daily briefing shows both morning and evening sections when tall.
  - Money today adds the category breakdown and today's confirmed payments.
  - Nightly review lists each item.
  - Budget shows every category's progress.
  - Capture health lists each source.
  - Wallets add a total.
- **Add to home screen.** Settings › Home screen widgets can pin any widget through Android's `requestPinAppWidget`; Android asks for confirmation first.
- **Merchant names (owner request).** Naming a merchant is a type-ahead field suggesting merchants already named; picking one also fills its usual category.

## Owner requests after step 7 · Accounts, balances, calendar and charts

- **Adding accounts is now visible.** A "+ Add account" tile sits in the Money balance card. Accounts opens with the add form first when you came to add, or when there are no accounts.
- **Balances.**
  - **How it is stored:** "Current balance (optional)" when adding an account, and "Set balance" on each account, become one confirmed **BALANCE ledger entry for the difference**. Balances stay ledger-derived, so nothing is overwritten.
  - **Confirmation and evidence:** each needs an explicit confirmation dialog. The evidence is your own statement (captured as an owner entry, like a cash note), or the provider SMS when you pick the "Use the balance from SMS" suggestion and keep that figure.
  - **Effect on totals:** BALANCE entries change account balances but **never count as income or spending** (Money totals, reports, Ask answers, calendar, widgets). They can be reversed from the Transaction page like any entry. "Opening balance" vs "Balance correction" is set by whether the account already had entries.
  - **Past dates:** a balance "as of" a past time accounts for entries after that time. Audited as `OWNER_BALANCE_SET`.
- **Calendar.** The Money report has Chart / Calendar / Table.
  - Week: one row per day with a spending bar, spent and received.
  - Month: a 7-column grid shaded by spending, with today outlined.
  - Year: 12 month tiles.
  - Each has ‹ › navigation and period totals. A day or month opens its payments (expenses and income, signed), with a category pie.
  - Filters apply. Fees, own transfers and balance entries are left out of spent/received.
- **Charts.**
  - The Money report adds "Spending over time" (daily line graph), "Expenses by category" (pie, or bars via a switch) and "Spending by account" (pie).
  - Pie slices beyond six go into "Other".
  - Legend rows drill to that category's or account's payments.
  - The Money tab shows a "Where it went" pie for the selected month, with Calendar and Full report shortcuts.

## Money entry follow-up (Room v11 → v12, 2026-11-14)

- **Cash entry pickers.** Date and time (East Africa Time), category and account are chosen when logging cash, stored on the review item (`finance_candidate.accountId`, `category`) and prefilled in the confirmation sheet.
- **Accounts have no provider.** Accounts are created by name and optional balance. Provider labels and the provider report grouping are gone. Receipt provider and reference stay internal for duplicate detection and merchant evidence.
- **Backups** move to schema 12 and still restore schema 8, 10 and 11 archives.

## Review fixes and multiple accounts (Room v12 → v13, 2026-11-16)

- **Accounts are lists.** Email inboxes and WhatsApp gateways are stored as encrypted lists (up to 10 each). An earlier single-account setting becomes the first entry on first read. Each account keeps the id it already had, so messages, drafts and mail cursors stay attached.
- **One relay per WhatsApp account.** A whatsapp-web.js session and a Meta phone number are both one account, so a second WhatsApp account is a second relay URL and token. All relays share the phone's public key. Since 2026-12-08 each relay's unit template reads an optional `server/.env.relay-<channel>` that overrides `DEVICE_TOKEN` and `STORE_KEY_BASE64`, and each worker reads only its own `server/.env.worker-<channel>`. Relay events now include the account in their key, because two linked accounts in one group see the same message ID.
- **Which account sends.** A reply uses the account the message arrived on. New messages and edited drafts choose from accounts that can send on that channel (WhatsApp Web cannot). Assistant commands use the first account and say which. The approval dialog names the account. "Edit" on a draft now updates it instead of saving a second draft.
- **Per-account status.** Integration states are keyed `EMAIL_IMAP:<id>`, `WHATSAPP_GATEWAY:<id>` and `IMAP_IDLE:<id>`; the v13 migration deletes the old single-account rows. Capture health shows one row per account. Live mail opens one IDLE connection per inbox inside the same ten-minute service.
- **Provider identity.** SMS, IMAP and relay events are identified by their provider key (row ID, UID, relay message), not by redacted content, so changing redaction rules cannot re-import history. Rows stored under the old content identity are found and reused. Notifications keep content identity, because an edited notification is new evidence.
- **Cross-source payment duplicates** need a different source type (SMS vs notification), the same provider, kind and amount, within 10 minutes. Two equal SMS payments in a row are genuinely two payments and both stay in review. Stored as `finance_candidate.duplicateOf`.
- **Full-text search** is an FTS4 table inside the SQLCipher database, so indexed text is protected by database encryption but not by the second payload-encryption layer. It holds only non-sensitive, available content, is rebuilt rather than backed up, and is cleared with captured events.
- **Task proposals from messages need commitment wording.** Owner-typed commands and quick add are exempt because the owner is asking for a task.
- **Drive retention** defaults to keeping the newest 7 app-created archives, deleting older ones only after a confirmed upload. "All" restores the earlier keep-everything behaviour.
- **Deep links** are accepted only by the unexported `MainActivity`; the launcher, assist gesture and assistant settings enter through the exported `.Launcher` alias, whose data is ignored.
- **Diagnostics** log only in debuggable builds, and only exception classes and stack frames.
- **Not changed:** no release build type or CI was added; no backfill-on-request for older mail.

## Web access (2026-11-16)

- **Read-only mirror, phone as the only writer.** The owner asked for web access with all processing on the phone. The server only stores, filters, counts and pages what the phone sends; month totals and account balances come from `FinanceRepository` on the phone as a `summary` row. Confirming, sending and editing stay on the phone, so the web needs no conflict handling.
- **Plain copy on the owner's server.** Rows are stored as JSON in Postgres so the site can filter, page and search them. This is a deliberate change from "everything encrypted on the phone": the Settings privacy line says so when web access is on, and the Web access page says what is and is not copied. End-to-end encryption to the browser was not chosen because server-side listing and search would then be impossible.
- **One generic table.** `record(kind, id, at, data jsonb)`, not a copy of the Room schema, so Room migrations do not need server migrations. Filterable fields are an allow-list per kind; values are parameters.
- **Change tracking on the phone, no Room migration.** The phone keeps an encrypted `web-sync-state` (dataset id + id → hash per kind) in the secret store and diffs it against current rows each pass. Hashes cover only the sent columns (plus `payloadHash` for events), so payloads are decrypted only for rows being uploaded. A mismatched dataset id resets the server and sends everything.
- **What is copied.** Only listed columns. Events are SMS plus notifications classified MESSAGE or FINANCE_CANDIDATE (as in the Inbox), with only their text fields. Anything tied to a security-sensitive source is excluded. Budgets are not copied, because pace needs spending computed per category.
- **Browser talks only to Next.js.** Next keeps the session token in an HttpOnly cookie and calls the API server-side. The site forwards only `/api/sync/*` (for the phone) to the API, so the read API is not exposed. Sessions are stateless HMAC tokens (12 h).
- **No ORM, no Nest CLI, no Jest.** `pg` with SQL, `tsc` builds, and Node's test runner against a real Postgres. Nest 12 is ESM-only, which makes Jest awkward. `@nestjs/throttler` is the one extra dependency, for login and sync rate limits.
- **No Docker (owner request).** The server runs on the host: local PostgreSQL 18 through the Unix socket with peer authentication (role `dev`, databases `hellfire` and `hellfire_test`), and two systemd units bound to 127.0.0.1 (website 3910, API 3911; 3000/3001 were already taken). Tests use the local `hellfire_test` database.
- **Password hash uses `:` separators** (`scrypt:salt:key`), so it can sit in an env file without `$` escaping.


## Gemma 4 E2B download and updates (2026-11-16)

- **Downloaded on first launch, not bundled** (owner choice). LiteRT-LM opens models only from a file path, so a model inside the APK would have to be copied out, using about 5.3 GB on the phone and leaving a stale copy in the APK after any update. The APK stays about 149 MB.
- **Source:** Google's `litert-community/gemma-4-E2B-it-litert-lm` repository on Hugging Face (Apache-2.0, not gated, no account). First install uses the release pinned in the app (commit `2d74ac4`, file SHA-256 `181938…`, 2,588,147,712 bytes), not whatever is newest.
- **File variant:** the generic `gemma-4-E2B-it.litertlm`, which runs on CPU and GPU. There is no MediaTek NPU build, and the GPU-only and Tensor/Qualcomm/Intel variants do not fit this phone.
- **Integrity:** the size and SHA-256 must match, and the file must load in the app's runtime (LiteRT-LM 0.12.0) before it replaces anything. For updates, the expected checksum comes from the repository metadata over HTTPS. Redirects are followed by the app itself and must stay on HTTPS.
- **Updates** (owner choice): a daily Wi-Fi check records a newer published file; downloading needs a tap on **Update**. The old model stays in use until the new one is verified, so an update briefly needs room for both.
- **Owner control:** removing the model stops automatic downloads; "Download now" undoes that. An imported model of the owner's own is never replaced by an update; "Switch to Gemma 4 E2B" is explicit.

## Project review implementation — 2026-11-16 (completed)

Owner authorized implementation of the review and asked to continue to completion.
Work stays in existing packages, with no new runtime dependencies. Physical OPPO,
live account and real-corpus checks remain the final stage.

- [x] Correct filtered/contextual Ask, integrate local evidence answers, readable sources.
- [x] Stable person identities, reviewed merge/separation, migration and backup compatibility.
- [x] Accurate action results, web contrast, date/time pickers and source-based memory actions.
- [x] Unified daily review with explicit approvals and remembered review choices.
- [x] Share text/media to HellFire behind app unlock and an explicit save action.
- [x] Threaded Inbox with full saved-history search and follow-up controls.
- [x] Recording workspace with readable queue state and transcript actions.
- [x] Guided balance reconciliation and explicit forecast assumptions.
- [x] Flexible reminders and calendar handoff.
- [x] English/Kiswahili main workflows and speech locale.
- [x] Recovery readiness and backups beyond the previous 7 GiB originals ceiling.
- [x] Regression tests, lint/build, existing feasibility docs, integration and cleanup.

Merged to `main`; the feature worktree and branch were removed. Host checks: 282
Android tests passed, 4 live-AI tests skipped; lint has no errors. Debug and signed
release APKs verify. Primary-checkout frontend typecheck/Turbopack build pass; the
local systemd frontend was restarted and its HTTPS login/CSS checked. Physical
phone, live account/model, real-corpus and hosted CI checks remain NOT TESTED.


## Everyday reliability and AI skills — 2026-11-17 (in progress)

Owner authorized the eight follow-up recommendations, editable learned AI skills
with reasons/evidence/usage history, and trusted selectable local model downloads.
No new runtime dependencies. Existing action approvals and capture-all policy stay.

- [ ] Durable drafts and resumable, duplicate-safe shared imports.
- [ ] Guided setup and a consolidated recovery screen.
- [ ] Explain suggestions; learn owner-reviewed, scoped AI skills from corrections.
- [ ] Add/edit/disable/remove skills, provenance, use counts and navigable use history.
- [ ] Searchable memory with paging and correction history.
- [ ] Deterministic finance comparisons and budget variance.
- [ ] Data-location/storage dashboard and accurate privacy messages.
- [ ] Language/accessibility completion for the affected daily flows.
- [ ] Curated compatible model catalog with trusted provenance and verified downloads.
- [ ] Regression tests, migrations/backup compatibility, lint/APKs, merge and cleanup.

## Media review: library and processing — 2026-11-17

- Analysis uses one `intelligence` job type, including legacy `ANALYZE`/`transcribe`
  rows. Audio/video transcription has one owner (ContentEngine); the legacy media
  worker delegates instead of writing a second transcript stream.
- Discovery selects items without a job rather than repeatedly scanning the newest
  forty. Bounded sequential runs drain the queue. Interrupted steps count toward
  the retry limit; explicit pauses survive checkpoint/release/failure.
- External capture dates come from DATE_TAKEN, with modified/imported date fallback.
  Missing external duplicates retire into live rows; live rows are never deleted
  during reconciliation. USER category assignments/exclusions beat AI links.
- User descriptions have a stable analysis row and survive reanalysis/search rebuild.
  Media-type/date-only searches retrieve candidates directly; refinements intersect
  text and category constraints. Scene sampling modes differ before a scene cut is
  found, carry histogram state across batches, and use deterministic segment IDs.
- Adult classifier output remains uncertain. Neutral/drawing labels are excluded;
  supported adult labels use the canonical private/local-only root. Derived scene
  thumbnails use disposable app-private cache, outside portable backups.

## Media review: playback and sharing — 2026-11-17

- A–B messages run on the player's application looper; a position ticker updates
  controls while playing. Transition persistence saves the outgoing item. Playback
  controllers are restricted to this app and trusted system/media controllers.
- The legacy audio screen uses the same Media3 session. PiP has a video-only layout,
  measured aspect ratio and pause-on-dismiss behavior; actual OEM behavior is untested.
- MP4 metadata is zeroed inside same-sized `free` boxes. Sample offsets and media
  bytes remain unchanged, including fast-start files. Export verification reads
  samples and decodes a video frame before making the copy available.
- Redaction overlays use frame dimensions. OCR suggestions use the EXIF-baked image
  coordinate space. Video uses a static cover; tracking and video blur are not implemented.
- Clip captions exclude whole-file analysis/category/tag claims. Range changes clear
  clip-relative mute ranges and rebuild facts. Timestamp edits are parsed into export
  values. Each export has its own cache directory and expires after 24 hours; JSON
  sidecars use a MIME type that supports mixed content. Originals stay encrypted.

## Media review: drawer and recovery — 2026-11-17

- Drawer answers use bounded saved text/OCR/transcripts and the on-device model.
  They never fall back to cloud chat. Conversations are scoped by inbox ID even
  when a legacy caller supplies a shared session name; model text stays unverified.
- Permanent inbox deletion purges its rows/search entries and keeps shared,
  imported or user-organized originals. Proposed actions update the tapped row;
  completed actions remain in history and leave the suggested-action buttons.
- Portable exports re-read the destination. Drive staging never marks a backup
  complete; only the confirmed upload's size/checksum permits the commit. Partial
  archives keep usable records/originals and list blocked originals separately.
- Full restore retains external references as UNVERIFIED without requiring their
  bytes. The UI accepts a base plus incremental archives in any order. Selective
  restore copies category ancestry, clears unselected optional references and
  rejects a conflicting local original. Search rebuilding is transactional.
- Production staging uses SQLCipher. A factory seam allows synthetic host tests to
  execute the same restore logic with SQLite; it does not verify device SQLCipher.
- Incremental omission uses only the selected base chain. Retention preserves
  required ancestors; user-owned SAF files are not deleted. App-created Drive
  archives are listed across pages before pruning, following Google's
  [files.list pagination contract](https://developers.google.com/workspace/drive/api/reference/rest/v3/files/list).
- Cache cleanup removes orphan thumbnails only. Referenced thumbnails, active
  plaintext copies, share outputs, model caches and downloads are retained.

## 2026-11-17 — Sequential sync/web review

- Protocol 2 keeps AES-GCM/PBKDF2-SHA256 (600,000 iterations) and derives a
  separate HMAC key for opaque record IDs and blob deduplication. Local IDs, tag
  text and original SHA-256 hashes live inside ciphertext. An authenticated
  phone initializes an immutable encrypted key check; the browser must verify it
  before unlocking. Changing a nonempty library's encryption key is blocked;
  correcting a local passphrase is allowed only after server verification.
- Existing protocol-1 records remain readable. The phone upgrades each in place
  using its previous server ID/version and uploads originals with keyed dedupe
  IDs. Legacy browser edits wait for that upgrade. Old unreferenced blobs have a
  24-hour grace; completed legacy blobs are retained until legacy records have
  migrated because their references cannot be inspected by the server.
- Discovery pages all eligible items; pulls drain pages and atomically save
  encrypted parked records before advancing the cursor. Missing parents do not
  block later rows. Invalid ciphertext and oversized records are isolated and
  reported. Epoch changes reset versions and local base documents.
- Three-way merges compare values, preserve unrelated edits and requeue merged
  results. Conflict choices apply the selected conflicting fields to the current
  row, then push. Remote removal hides originals and excludes them from the
  ordinary plaintext mirror. Missing originals can repair an existing row
  without deleting its bookmarks or analysis.
- One persistent `LibrarySync.setPaused/isPaused` switch governs sync. New edits
  remain queued while paused. The dashboard observes status and per-item queue
  changes, with bytes transferred and individual errors.
- Removed the unused library plaintext-search API/toggle and its derived index.
  Library search runs locally after decryption. The separate owner-authorized
  ordinary web mirror retains its own existing search behavior.
- Browser notes, collection names/descriptions, categories and bookmark edits
  are connected. Inbox membership opens originals; bookmarks/transcripts seek
  the media player; summaries are visible. Thumbnails are honestly labeled
  unsynced. Browser originals are limited to 256 MiB to bound memory; the phone
  streams larger originals. Downloads use three concurrent chunk requests and
  verify chunk and whole-file integrity. Authenticated chunk limits are raised
  with bounded 429 retries in both clients.
- No device, model, private-media or live-account result follows from these host
  tests. The installed Next.js build still reports a pre-existing security
  advisory; its suggested patch is separate from this media review.


## 2026-11-17 — OnePlus CPU target and verification policy

- Preserve Claude's targeted whisper.cpp build (`armv8.2-a+dotprod+fp16+i8mm`)
  and cap transcription at six threads. Check dot-product, scalar/vector FP16
  and int8 matrix-multiply features before loading the native library. Every
  reported core must support them; missing/unreadable feature data fails closed.
- The owner-described OnePlus 16 / Snapdragon 8 Elite Extreme Gen 6 / SM8975 is
  not a measured hardware identity. No SVE2 flags or acceleration are assumed.
  CPU/GPU are measured first; CPU remains fallback. NPU follows only after actual
  driver/model/output verification. No physical performance claim is made.
- Keep the existing intelligence job contract (`intelligence`, with legacy
  `ANALYZE` normalization) and the single persistent sync pause API. No second
  worker queue, model manager or pause mechanism was introduced.

## 2026-11-25 — TheftGuard owner authorization and stock-platform limits

- The owner explicitly authorized the guard module (`com.hellfire.ass.guard`) to
  use one biometric arming action as device-level consent for subsequent triggered
  camera/location capture, unattended evidence uploads and owner email alerts,
  sticky service recovery and armed-state boot recovery. Capture may occur without
  another interactive prompt while armed. This authorization is restricted to the
  owner's own device and the guard module. Other microphone/recording paths retain
  their visible, per-session authorization, no automatic reboot recording, and
  normal external-action approval gates. Guard captures no microphone audio.
- The request's four exceptions (covert guard operation, unattended sends, reboot
  re-arming and pre-armed consent) do not grant Android privileges. No root,
  indicator hiding, protected-field access, power-key interception or shutdown
  veto is implemented. The guard notification remains low-importance and visible;
  camera/location platform indicators remain present. Hardware power-off, dead
  battery, force-stop and OEM termination cannot be prevented.
- Android target/compile SDK is already 36. Stock boot recovery can request a
  **location-only** foreground service with background location granted, after
  credential-protected storage becomes available. Camera service recovery needs a
  foreground owner tap/biometric; missing permissions produce a resume notification
  or a blocked status. Neither START_STICKY nor a battery exemption guarantees
  minute delivery. Missing heartbeats are an alarm signal, not proof of theft.
- Device Owner scaffold guards every policy call with `isDeviceOwnerApp`. It
  snapshots and restores this admin's previous uninstall, safe-boot and lock-task
  settings. Removing `LOCK_TASK_FEATURE_GLOBAL_ACTIONS` affects the power menu only
  in lock-task mode; this slice does not enter kiosk mode or block hardware power.
  Tier 3/root is out of scope. Legacy Device Admin alone grants no Tier 2 policies.
- Keep the existing SQLCipher database and PayloadCipher. Room v20 adds config,
  state and an encrypted evidence log, with multi-process invalidation. The guard
  process skips the main application's sync, inference and capture startup. Backups
  re-encrypt guard evidence under the replacement device key, accept earlier
  schemas, continue refusing unknown columns, and restore guard state disarmed.
  SecretStore credentials/consent do not transfer through those tables.
- The relay cannot decrypt Android's Keystore-only local key, and its existing
  `seal()` encrypts to the paired device public key. A separate 32-byte guard
  transport key is therefore configured explicitly in SecretStore and server env.
  Both routes receive PayloadCipher v1 AES-GCM with AAD `hellfire-guard-v1` over
  HTTPS. The relay transiently decrypts/validates and reuses `seal()` for retained
  evidence. A server-store-key-encrypted outbox supplies readable location and JPEG
  recovery emails via implicit TLS SMTP, so the owner does not need the stolen
  phone to open them. The outbox payload is cleared after SMTP accepts. The owner's
  mailbox is an explicitly authorized destination and retains its own readable
  copy. SMTP credentials remain server-only.
- Relay receipt and SMTP delivery are separate: evidence acknowledgment means
  durable acceptance plus queued mail, not inbox delivery. The outbox retries SMTP
  failures; a crash after SMTP accepts but before committing sent status can repeat
  an email. The server persists session/sequence/dead-man state across restarts;
  old or disarmed sessions cannot revive the alarm. Local disarm immediately stops
  capture and queues remote cancellation; offline cancellation can still produce
  a missing-heartbeat alert until acknowledged.
- New dependencies are CameraX camera2/lifecycle 1.5.3, Play services location
  21.4.0 and lifecycle-service at the existing 2.9.4 pin, checked against official
  Android/Google release documentation. No unrelated dependency or global package
  upgrades are included. Physical OnePlus tests and live SMTP remain NOT TESTED.

## 2026-11-26 — Project review follow-up

- Handover builds: Gradle names debug and release APKs
  `HellFire-Ass-<versionName>-code<versionCode>-<variant>.apk` (`-release-unsigned` without
  owner signing). Test-only variants keep default names because `tools/` scripts and CI
  locate them by path. `versionCode` is bumped for every handed-over build; 0.10.0 (code 10)
  is the first, because two different 0.9.0/code 9 APKs had been handed over.
- Interface text: screens call `stringResource(R.string.<name>)` directly; the
  English-text-to-resource lookup (`UiLabels`, `tr()`, `UiLanguage.text()`) is removed, so
  editing English text can no longer silently drop its Kiswahili translation. Resource
  names were derived from the English text. Components do not translate their parameters.
  Values stored in the database (spending categories, skill reasons) keep their stored
  English keys and use explicit label functions in `ui/Language.kt`. Model-layer refusals
  shown to the owner throw `OwnerError(@StringRes)` instead of English messages. Places that
  were English-only before stay English-only; one such string is marked
  `MissingTranslation` rather than given an unreviewed Kiswahili text.
- Inbox event search uses the full-text index (`MATCH`, word prefix) instead of a substring
  scan. A query fragment in the middle of a word no longer matches.
- Web sessions stay stateless, but logout records a `sessions_after` time in `meta`; owner
  tokens issued at or before it are rejected. With one owner, logout signs out every session.
  The API rate-limits by nginx's `X-Real-IP` (forwarded by the website), because every
  caller reaches the loopback-only API from the same address.
- The relay and the WhatsApp Web worker run as systemd units (`server/systemd/`), matching
  the web stack; the Compose/Docker files are removed. Disposable test fixtures in `tools/`
  still use Docker.

## 2026-12-08 — Review fixes and features

- **Per-relay secrets in the unit templates.** Workers read only their own env file (spool key, and for Telegram the API id/hash); relays read `server/.env` and then an optional per-relay file that overrides the token and key. A leaked token or key then opens one relay, not all. Token rotation is not automated and stays an owner decision.
- **Ledger dedupe key includes the kind.** A reversal or refund that reuses the original reference posts separately instead of being swallowed. Entries posted under the old key (account, provider, reference) still absorb a same-kind copy, so no history is re-imported.
- **Auto-post needs a payee.** A payment without a merchant number (Lipa namba) is never auto-posted; P2P and Selcom payments without one go to Review. Auto-post stays off by default and keeps its cap.
- **Embedder: ONNX, 256 dimensions.** EmbeddingGemma is used through the already bundled ONNX Runtime because the TFLite build is gated and not compatible with MediaPipe. Vectors are truncated to 256 dimensions (MTEB 59.68 against 61.15 at 768) to keep the index small. The model is downloaded, pinned by revision and hash, never committed; installing it replaces the other model's vectors and re-indexes while charging.
- **Savings goals data model (schema 25).** `savings_goal` and `goal_entry` only; `ledger_entry` is untouched. A ledger entry counts toward at most one goal; progress is the absolute amount of tagged, unreversed entries. Goals are archived, never deleted, and are not mirrored to the web. A re-posted payment must be tagged again.
- **Reply drafts are off by default.** Owner switch on the Waiting page; email and WhatsApp Business only; generated only while charging from the local model or a template, never the cloud; sending still needs approval.
- **Holiday table is maintained by hand.** `calendar/Holidays.kt` covers 2026–2027. Eid and Maulid are marked expected and the owner confirms or moves them in Settings. The table needs an update each year.
- **Web commands expire after 24 hours** (marked STALE if the phone has not synced), so an old request cannot apply later against changed data.
- **Web login protection.** Backoff is per visitor, not global, so one LAN host cannot lock the owner out; the owner password has a 12-character minimum; the session cookie is `__Host-hf_session`. The web is described as read-mostly, not read-only (D-32): the login page no longer says read-only.
- **Public domain.** One domain parameter renders the nginx site (`tools/server-setup.sh`); the phone derives all service URLs from a single "Server domain" setting and trusts the public certificate through the system store. No domain is hard-coded.
- **Local-model tool calls are proposals.** Tool calls are rewritten into the existing command lines and go through normal confirmation. NPU stays blocked until the owner decides on a LiteRT-LM bump, the QNN licence and a chip-specific bundle.
- **Open owner decision (F7): fees in spending.** The Brief counts fees as spending; Reports show them separately. Neither is changed until the owner picks one.
- **Reference finder storage (schema 26).** `reference_item` keeps only the owner-approved label groups; values are encrypted with the device cipher, the last 4 characters are kept for masking, and Reveal always needs a biometric or device PIN. The table is in the encrypted backup (re-encrypted on restore like event payloads), cascades with its source event, and is excluded from the web mirror and from every cloud AI path. OTPs, PINs and codes are never stored; card numbers keep only the last 4 digits.
- **Toolchain bump for App Functions.** androidx.appfunctions 1.0.0 requires compileSdk 37 and AGP 9.1+, so the build moved to AGP 9.1.1, Gradle 9.3.1, compileSdk 37 and KSP 2.3.15 (targetSdk stays 36, minSdk 29). Two AGP 9 opt-outs keep existing behaviour: `android.newDsl=false` (versioned APK renaming; removed in AGP 10, so the naming needs a new approach then) and `android.onlyEnableUnitTestForTheTestedBuildType=false` (keeps `testDebugUnitTest`). App Functions only prepare proposals the owner confirms in HellFire.
- **Version 0.13.0 (code 13)** for the 2026-12-08 review fixes and features.

## 2026-12-10 — Follow-up run

- **Fees count as spending (F7, owner decision).** The Brief, budgets and Reports all count fees as spending; Reports also show "Of which fees".
- **Server provisioning from the phone.** One server script, `tools/provision-remote.sh`, does the setup steps and prints one `HF-STEP <step> <ok|skip|fail>` line each; the phone (over SSH) and `tools/server-setup.sh` (from a PC) both call it, so there is one implementation. Code comes from a GitHub clone of `https://github.com/kanamania/hellfire-ass.git` (owner choice), checked out at the commit embedded in the app (`BuildConfig.GIT_COMMIT`), falling back to the default branch with a warning. Node comes from the distro if new enough, otherwise from the official nodejs.org tarball checked against `SHASUMS256.txt`; no third-party package repositories. Unit templates stay as they are; the script substitutes the repo path, user and Node path when installing.
- **SSH library: `com.github.mwiede:jsch` 2.28.9 (owner-approved new dependency), Ed25519 through Bouncy Castle.** The owner asked for Ed25519. jsch's built-in Ed25519 needs JDK 15+ classes that Android 10–12 lacks, so the app uses jsch's own `com.jcraft.jsch.bc` classes with `org.bouncycastle:bcprov-jdk18on` 1.87 (lightweight API, no JCA provider registered). New app keys are Ed25519 (OpenSSH v1 format); an ECDSA P-256 key made earlier is kept. Host keys accepted: Ed25519, ECDSA, RSA-SHA2. Host keys are trusted on first use after the owner confirms the SHA-256 fingerprint, then pinned. Server, sudo and website passwords are held in memory only; secrets travel only on stdin, never in a command line or log. The website password hash (scrypt N=32768, r=8, p=1, same format as `npm run hash-password`) is computed on the phone. Only non-secret settings (host, port, user, repository URL and folder, pinned fingerprint) are backed up.
- **Token rotation (S6).** Rotation writes the new token, restarts the one service and probes it before the phone switches; a failed probe restores the old env file. Rotation is per relay and for the web sync token.
- **NPU through previous-flagship bundles.** Owner decision: target the NPU with bundles compiled for earlier Snapdragon flagships. The app ships `com.google.ai.edge.litert:litert-npu-runtime-qualcomm` 2.3.2 (Apache-2.0) and `com.qualcomm.qti:qnn-runtime` 2.53.0. The latter's Qualcomm AI Stack License allows distribution "solely in object code format and as incorporated in Your software application" (not standalone), is revocable, forbids reverse engineering and requires keeping notices. Its licence text (extracted from LICENSE.pdf) and NOTICE.txt are shown in Settings › Open-source licences. The owner's chip will be Snapdragon 8 Elite Gen 5 (SM8850, Hexagon v81) or Gen 6, so only HTP v81/v85 libraries are kept (no Prepare/JIT, DSP, GPU or older HTP); SM8750 and older report "HTP libraries for this chip are not included". Gen 5 uses the SM8850 bundle as an exact match, Gen 6 as a compatibility attempt. Native libraries are extracted on install because the DSP loads the skel files from disk. LiteRT-LM stays 0.12.0: 0.19+ needs Kotlin 2.4 metadata and a newer Qualcomm runtime. No NPU bundle is in the download catalog because the published ones are gated; the owner imports one. On a newer chip the newest earlier bundle is a "compatibility attempt"; an NPU load that fails or is interrupted is recorded and Auto falls back to GPU, then CPU.
- **Version 0.14.0 (code 14)** for the follow-up run. Room and backup schema stay 26.
- **Open-source licences screen (owner request).** A hand-maintained list in the app (no licence plugin), with licence texts as assets; `LicencesTest` fails when a runtime dependency has no entry or a stale version. SQLCipher's Community licence text is verbatim from zetetic.net; it bundles LibTomCrypt (public domain), not OpenSSL. Play services and ML Kit entries link to their terms.
- **NPU target is the OnePlus 15R, SM8845 (owner, 2026-12-11).** SM8845 is Hexagon v81 (LiteRT `supported_soc.csv`, SoC id 97) and has no published bundle; an SM8850 bundle reportedly fails on it (LiteRT issue #7516). The model is compiled on a PC for SM8845 from Google's ungated `gemma-4-E2B-it_NPU_Uncompiled.litertlm` with Google's AOT tooling (`tools/compile-npu-model.sh`: ai-edge-litert 2.3.0, QAIRT 2.50.0.260828, litert-torch 0.10.0's `litert_lm_npu_compiler`). A context binary needs the QNN libraries of the QAIRT it was built with, so `qnn-runtime` moved 2.53.0 → 2.50.0 (v81 libraries only; licence files identical). Dispatch stays 2.3.2: 2.4.x exports only `LiteRtDispatchQueryInterface`, which LiteRT-LM 0.12.0 does not call. The chip table replaces the numeric "newer chip" rule; this supersedes the v81/v85 and "previous flagship" notes above. The compile peaks at about 9.3 GB RAM: it did not fit on the 15 GB dev PC and was done on the owner's second LAN node (Windows PC, WSL2 Ubuntu 24.04, 2026-12-11); the compiler plugin also needs `libatomic.so.1`, now part of the script's host-library check. Whether LiteRT-LM 0.12.0 runs a Gemma 4 NPU file is unproven until the phone runs it.

## 2026-12-12 — Daily loop

- **Version 0.15.1 (code 16).** Schema stays 26. No new dependency. The 24-hour Lipa match requires the same merchant number. A default cash category follows the item words. A posted cash check-in closes that day's review. Mirrored payment evidence has the transaction id removed. A full notification queue waits instead of leaving the spool file until the next process start. Spool files are encrypted. Speech spans show seconds.
- **Cash check-in posts on the confirming tap.** The 21:00 notice opens the cash sheet. Parsed rows are posted through the existing ledger approval, not left for a second review. The sheet shows today's posted expenses and unnamed Lipa numbers.
- **Own-account wording is not spending.** "Transferred from your M-Pesa to your CRDB", "kutoka akaunti yako kwenda akaunti yako", and "own account transfer" are `OWN_TRANSFER`. A named payee stays an expense. This is not a provider template and is not checked against real SMS.
- **Same Lipa namba, other channel, 24 hours.** Amount-only copies stay on the 10-minute window. Same reference was already deduped with no time limit.
- **Agreement answers are passages or an abstention.** Ask does not claim it can answer anything. Only agreements the owner was part of route here ("we"/"I", tu-/ni- verbs, makubaliano yetu/yangu); "what did Kenya and Tanzania agree" stays with News.
- **Web candidate rows do not include the reference column.** Mirrored candidate evidence and mirrored SMS/notification text have transaction ids replaced by `[reference]`; only ids containing a digit are removed, so ordinary words after "Ref"/"Muamala" stay. Amounts and Lipa numbers stay. Selecting recording transcripts still uploads plaintext; the label says so.
- **Notification spool.** One app-private file per accepted notification, deleted after Room capture. Cap 200. Each file is encrypted with the device key (`PayloadCipher`), because it holds the snapshot before OTP redaction. Replay after a kill is safe: capture skips an event id it already stored.
