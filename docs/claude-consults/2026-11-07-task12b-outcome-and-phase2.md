# Claude consult #5 — 1.2b outcome + Phase 2 start (2026-11-07)

## Outcome of the 1.2b soak + decision (your consult #4)

Applied your decision rule. Measured: direct (VPN off) 14.0 ms vs relayed (VPN on) 1.7 ms TCP-connect median (50/50 ok) — well under the <5 ms target. The 30-min soak found ONE issue and it was NOT a relay stall:
- Appeared as "YouTube stuck" — root cause: a reinstall for the 1.2b build restarted the app process, resetting the in-memory enforcementPaused kill-switch to false → YouTube (hardcoded test-block) got silently re-blocked by the VPN UID-drop. Pages all load instantly (<1 s) through the tunnel otherwise.
- Fixed by persisting the pause flag in SharedPreferences so it survives restarts (`c1b6f0a`), verified (pause → force-stop → relaunch → still unlocked).
- No BufferUnderflow seen after the single-writer change; no queue-full, thread count stayed bounded (96–327 under load = session churn), memory flat.

**Decision recorded (user chose B, matching your rule):** keep the current per-connection relay into Task 1.4; tun2socks/lwIP (gVisor-netstack preferred — per-flow src/dst metadata for `getConnectionOwnerUid`) stays the documented fallback if 1.4's 24-h soak stalls.

## Next: Phase 2 — Agent policy engine

Now starting Phase 2. Tasks 2.1 already substantially exists from Task 1.3 (Policy kotlinx.serialization model + PolicyStore with a hardcoded test policy). The Phase-2 work now is 2.2+: apply app states + daily limits via UsageStatsManager, schedules, Pause Internet; 2.3 app watcher (new installs default Blocked + app_installed event); 2.4 child UI (remaining time, rules, "what parents see", request button); 2.5 outbox (Room, events survive reboot).

Question / steer wanted: Task 1.3's `PolicyStore` is hardcoded (safe pre-hub). Phase 2 needs a real local policy source. Should I:
- (a) write the agent's local policy to a JSON file (matching schema) and have PolicyStore load/merge it from disk now, ready for the hub to drop updates at 3.2 — or
- (b) keep PolicyStore in-memory/hardcoded until the Phase-3 sync host lands, and just build 2.2/2.3/2.4 against the in-memory policy?

My lean: (a) — a plain JSON file on the device is one small step from the hub sync target and makes the whole Phase-2/3 seam cleaner. Confirm or push back.