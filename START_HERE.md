# Start HellFire Ass with Codex

Current software baseline: version 0.15.1 (code 16), Room/backup schema 26 (2026-12-12).
Latest node checks: Android unit 926 tests, 0 failures, 6 skipped; lint 0 errors. See the
"2026-12-12 daily loop" checkpoint at the top of
[DEVICE_FEASIBILITY.md](docs/DEVICE_FEASIBILITY.md) for what is verified and what is NOT TESTED.
The server can now be set up from the phone (Settings › Server); see README.
The owner authorized all phases and keeps physical device testing for last.
The owner-selected target is now a OnePlus 15R with SM8845 (Snapdragon 8 Gen 5), since 2026-12-11;
read actual firmware, ABI and CPU/accelerator capabilities from the connected phone.
No physical-device, model-performance or live-account success is claimed.

A media review found functional bugs missed by an earlier integration pass.
The four interrupted fix branches were completed and verified sequentially:
library/intelligence, players/sharing, drawer/backup, then sync/web. Consult the
latest checkpoint in [DEVICE_FEASIBILITY.md](docs/DEVICE_FEASIBILITY.md) for each
branch's actual status. Do not treat an earlier successful APK build as proof that
playback, redaction, restore or sync worked end to end.

The local web copy is installed under systemd at https://hellfire.local. Phone
reachability and certificate trust remain separate device checks. Contacts use
Android's local synced provider; person links are not sent to the web copy.
Backups accept schema 8 and 10–26. QR codes in images are decoded on the device
(bundled ML Kit, indexable text only; links are never opened). A system-wide drawer
overlay is not implemented; the drawer is in-app plus Android Share. The web login page
no longer says the site is read-only, because it can queue a few reversible requests.

Read [README.md](README.md) for setup, [DECISIONS.md](DECISIONS.md) for implementation
contracts, and [REDESIGN_SUMMARY.md](REDESIGN_SUMMARY.md) for manual UI checks.
Do not implement Phase 0 again. The owner authorized the remaining phases and kept
physical device testing for last. The target phone is a OnePlus 15R (SM8845). No
phone is connected for this note, so every device row stays NOT TESTED.
