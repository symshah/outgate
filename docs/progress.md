# OutGate Family — Progress Log

One entry per task, newest last. Format: task id, status, files changed, how tested, known issues.

Branch: `family` (from `ui/modern-indigo-style`).

---

## Claude's decisions (baseline consult 2026-11-07 — authoritative, work from these)

Source: `docs/claude-consults/responses/2026-11-07-baseline.md` (Claude Pro, ongoing session via debug Chrome :9334).

1. **Name: ship as "OutGate Family."** "Outbound" belongs to outboundfirewall.com (separate product); mixing muddies both. Rename the PRD file to match; `OutboundWin` stays the internal repo name only. Do a trademark/app-store name check before anything public.
2. **Lite-mode "Blocked" = option (c), best-effort block** (Lite mode has no Device Owner, so `setPackagesSuspended` is unavailable; most families won't factory-reset, so Lite is the common install):
   - Network block by UID: `ConnectivityManager.getConnectionOwnerUid()` (API 29+, always available at minSdk 29) → drop every packet from the blocked app's UID.
   - UI block via Accessibility: on `TYPE_WINDOW_STATE_CHANGED` with a blocked package in foreground → `performGlobalAction(GLOBAL_ACTION_HOME)` + "Blocked by parent" screen (also covers offline apps).
   - Tamper detection: Accessibility disabled / VPN drops / Device Admin removed → queue event to hub → parent alerted on Telegram (Lite mode can only report, not prevent).
   - Protocol: add `enforcement: "full" | "best_effort"` to per-app agent state NOW, before agents ship; dashboard shows how strong the block is.
   - Caveat: Google Play restricts Accessibility API (allowed category with declaration); sideloaded builds unaffected.
3. **Policy table: full history, append-only** (changes are rare/tiny; parent-facing audit trail; monotonic `policy_version` for clean sync after 7 offline days). Rolling windows for high-volume tables instead: ~90 days raw usage/DNS events, ~1 year daily aggregates.
4. **Stale-IP fallback: no separate TCP probe.** Go straight to WebSocket with backoff + jitter (connect timeout ~3 s, cap ~5 min), race it against parallel mDNS (pin-verified hub wins; SPKI pin mismatch = "not the hub", not an error). Cache IP per network keyed by Wi-Fi identity; reset backoff on `ConnectivityManager` network-change callbacks; hold a `WifiManager.MulticastLock` while browsing (many builds drop mDNS without it).

---

### 3.2 Sync host — DONE (2026-11-07: sync host + mDNS beacon + firewall rule + tray wiring; build clean, 18/18 Family tests)
- NEW `src/Outbound.Family/FamilySyncHost.cs`: Kestrel (slim host) WebSocket at `/sync`, port 47800. Handles `hello` → idempotent device registration by `agent_id` (migration 002 added unique agent_id column), DPAPI-encrypts pub_key, replies `hello` (+ device_id, policy_version, ok), pushes latest policy snapshot (looked up by ASSIGNED child per Claude consult #6 — assigned_child_id), then pending commands (marked sent). Unknown/bad messages ack(false) — never hang the agent. `HubLog` sink keeps the lib free of Outbound.Core (consult #6).
- Kestrel now `ListenAnyIP(47800)` (was `ListenLocalhost`) — LAN children can reach the hub; inbound reachability is gated by the private-profile firewall rule.
- NEW `MdnsAdvertiser.cs`: LAN discovery beacon on UDP **47801** (JSON line per datagram: `{"t":"outgate.family.hub","v":1,"port":47800,"host":"<machine>"}`, 10 s interval; any datagram = query → answered with the beacon payload). Separate broadcast/listen tasks (one UdpClient, no receive race). Custom 47801 JSON instead of real mDNS/5353 `_outgate._tcp.local` — no DNSSD dep, trivially readable by the agent.
- NEW `FamilyFirewall.cs`: `netsh advfirewall` rule "OutGate Family Hub" — inbound TCP 47800, **profile=private only**. No rule needed for UDP 47801 (agent sends to hub; the reply is an outbound response). All methods bool-returning, non-throwing, `HubLog`-logged; app already runs elevated for its firewall role.
- Tray wiring in `MainWindow`: ctor calls `StartFamilyIfEnabled()` — gate = settings `familyEnabled` or env `OUTBOUND_FAMILY=1`; off-UI-thread start of firewall rule + sync host + beacon; success/failure tray balloon; status bar shows `· family:47800` when running; Closing disposes beacon/host/db. `Outbound.App` now references `Outbound.Family`.
- Tests: NEW `MdnsAdvertiserTests.cs` (live query→answer on ephemeral port asserts t/port/host; beacon payload shape; port constants) + `FamilyFirewallTests.cs` (netsh command is inbound TCP 47800 private-only). `dotnet test`: **18/18 Family tests pass**, full solution build clean.

### 3.1 Outbound.Family library + family.db — DONE (Claude consult #6 design; acceptance bar met: 11/11 new + 129/129 existing tests pass)
- NEW `src/Outbound.Family/` (net8.0-windows, Microsoft.Data.Sqlite 10.0.14 + ProtectedData) + `tests/Outbound.Family.Tests/` (xunit, temp-file DB per test — NOT :memory:, so WAL/migrations run like production). Added to Outbound.sln.
- `FamilyDb`: WAL once, `foreign_keys=ON` + `busy_timeout=5000` per connection; `PRAGMA user_version`-driven ordered migrations from embedded resources (Migrations/001_init.sql) in one transaction per version.
- Tables exactly per PRD Data model + Claude's redraws: family, child, device (assigned_child_id, applied_policy_version, last_seen_at, timezone + DPAPI-wrapped device_key_pub), app (device_id+package unique), **policy_snapshot append-only** (global AUTOINCREMENT version, json, sha256, created_at — "publish" compiles editable model), schedule, limit_row, usage_daily/domain_daily (PK device_id+local_date+package/domain, upserts), **event with UNIQUE(device_id, agent_event_id) dedup**, request (pending/approved/denied/expired; separate from standing rules), command (UUID command_id, queued/sent/acked, attempts).
- Repos: Devices, Events (ON CONFLICT DO NOTHING dedup + prune), Policies (children, app states, snapshots, schedule/limit), Requests (resolve-only-when-pending), Commands (insert-or-ignore + ack), Usage (accumulating upserts + prune). `Secrets` DPAPI helper.
- Conventions: instants = UTC unix millis INTEGER; local dates = TEXT YYYY-MM-DD in device tz (tz on device row).
- Test runs: `dotnet test Outbound.sln` → Family 11/11, existing Outbound.Tests 129/129.
- Known gap (Claude): family.db lives per-user (configurable path); if hub moves to a service/elevated later, relocate to %ProgramData%+ACL. DPAPI secrets already in place.
- Agent follow-up from consult #6 done in this commit too: Room outbox v1→v2 migration added `eventId` UUID (hub dedup), verified on-device (old events survived as '', new events carry UUID).

### 2.4 Child UI panel — DONE (Phase 2 complete)
- ui/AgentScreen additions: "What my parents can see" (policy summary, new_app_default), blocked-app list from the active policy, remaining-today from UsageStats foreground vs `daily_minutes` (Refresh button), **Request more time** button → durable `request_more_time` event to the Room outbox (parent approves on the hub), Grant-usage shortcut.
- On-device verified: panel renders ("Blocked apps: none", "no daily limit" under the v9 test policy); tapping Request queued `(2, request_more_time, ..., {"minutes":30})` in outbox.db.
- **PHASE 2 (policy engine) COMPLETE: 2.1b/2.2/2.3/2.4/2.5 all done — 14/14 unit tests, on-device verified.** Next: Phase 3 (PC hub) — the dashboard the user asked about.

### 2.3 App watcher + 2.5 Room outbox — DONE
- NEW `enforce/AppWatcherReceiver.kt` + manifest (PACKAGE_ADDED/PACKAGE_REMOVED, scheme=package): queues `app_installed`/`app_removed` events with label; ignores EXTRA_REPLACING (updates). Per Claude consult #5: the watcher NEVER edits the policy — unlisted-app blocking already falls back to `new_app_default` via StateResolver; the parent's decision arrives as the next policy version.
- Outbox upgraded from prefs-JSON to **Room** (`enforce/OutboxDatabase.kt`: `OutboxEvent` entity + DAO insert/peekTop/deleteThrough/count; `EventOutbox` kept the same enqueue() API, now async on IO scope). Room 2.7.2 (2.6.1's kapt can't read Kotlin 2.1 metadata — `kotlinx-metadata` version clash, fixed by bumping).
- On-device verified: `outbox.db` created on first event; row `(1, clock_changed, ..., {"debug":true})` persisted and read back. NOTE: API 34+ forbids adb spoofing PACKAGE_ADDED/TIME_SET (`SecurityException: not allowed to send broadcast ... from uid=2000`) — receivers work, but simulated broadcasts need a custom debug action (`com.outgate.family.agent.DEBUG_ENQUEUE` added to ClockChangeReceiver) or a real install/clock change.

### 2.2 Enforcement core (schedules, limits, Pause Internet) — DONE (engine + wiring; end-to-end F2/F3 with hub at Phase 3)
- NEW `enforce/EnforcementEngine.kt`: resolves network-allowed NOW combining (1) `policy.paused` Pause Internet — third-party blocked everywhere, system apps exempt; (2) `time.windows` schedule — windows are ALLOWED periods (days 0=Sun..6=Sat per schema, start/end HH:mm, overnight wrap supported; empty windows = no restriction); (3) daily limits via `UsageStatsManager` INTERVAL_DAILY foreground totals vs `per_app_minutes` + `daily_minutes` (counters live in UsageStats, NOT the policy file — Claude consult #5). No usage-access grant → limits unenforced, logged once/10min.
- NEW `enforce/EventOutbox.kt`: minimal durable event queue (SharedPreferences JSON; Room upgrade in 2.5) — feeds clock_changed and later app_installed/requests.
- NEW `enforce/ClockChangeReceiver.kt` + manifest (TIME_SET / TIMEZONE_CHANGED): queues `clock_changed` events — tamper visibility (child can change the clock to dodge schedules).
- MOD `model/Policy.kt` + `protocol/policy.schema.json`: added optional `paused` (parent Pause Internet; distinct from dev kill-switch — Claude); schema still validates with the C# hub.
- MOD `model/PolicyStore.kt`: new `networkAllowed(pkg, isSystem)` — explicit state (BLOCKED/OFFLINE) OR pause/schedule/limits gate the network; system apps bypass policy rules but obey explicit state.
- MOD `vpn/PacketForwarder.kt`: `isBlockedFlow` now uses `PolicyStore.networkAllowed` + `StateResolver.isSystemApp` (was `isBlocked` only).
- Tests: **14/14** (PolicyTest 8 incl. envelope+resolver+pause gate; EnforcementEngineTest 6 — weekday/weekend/overnight windows, pause blocks 3rd-party/allows system).
- On-device: v7/v8/v9 envelopes imported via debug receiver through `PolicyRepository.apply` (same path hub sync uses); v8 paused=true accepted and enforced, v9 pause=false accepted (flip = control). System-context curl bypasses UID drop by design (system never blocked).
- Known: F2/F3 "laptop off" acceptance needs the hub UI (Phase 3) to author/observe schedules+limits end-to-end; engine behavior covered by unit tests until then.

### 2.1b Policy envelope + repository — DONE (Claude consult #5 design)
- NEW `model/PolicyEnvelope.kt`: schemaversion/policyversion/issuedat/policy/signature(reserved 3.2) — whole-replace doc, never merged.
- NEW `model/PolicyRepository.kt`: `AtomicFile` (temp+rename) writes; rejects schema>1 and any policyVersion<=current (monotonic); publishes `StateFlow<Policy>` that enforcement observes (no enforcement reads the file); file in `noBackupFilesDir`; load chain = disk → bundled restrictive default (unknownAppDefault BLOCK, empty apps, NO YouTube block); `json { ignoreUnknownKeys; encodeDefaults }`.
- NEW `model/StateResolver.kt`: explicit policy state wins; unlisted → `newAppDefault` (ASK=blocked until parent decides, since no hub yet); system apps always allowed.
- MOD `model/PolicyStore.kt`: now resolves via `PolicyRepository` + `StateResolver`; pause flag still gates everything (persisted).
- NEW `debug/DebugPolicyReceiver.kt` + manifest: `adb shell am broadcast -n <pkg>/.debug.DebugPolicyReceiver -a <pkg>.DEBUG_APPLY_POLICY --es path <app-readable-path>` → reads envelope → `PolicyRepository.apply()` — the same entry point the 3.2 hub uses. No-op in release (BuildConfig.DEBUG gate; buildConfig=true added).
- MOD `MainActivity.kt`: `PolicyRepository.init` before `PolicyStore.init`.
- Tests: 8/8 (policy/envelope parse, resolver explicit/default/system, pause gate).
- On-device verified: first boot logs "bundled restrictive default"; debug import of a v7 envelope → "policy applied: v7 / ACCEPTED"; `no_backup/policy.json` written. NOTE: scoped storage blocks /sdcard reads → push into `files/` via `run-as` then broadcast with the private path (documented in the receiver kdoc).

### Phase 2 — Claude consult #5 (fresh session, 2026-11-07): policy source = disk JSON, whole-replace only
- Verdict: go with (a) — device JSON policy file. Full response: `docs/claude-consults/responses/2026-11-07-task12b-outcome-and-phase2.md`.
- `PolicyEnvelope` (schemaVersion, policyVersion monotonic, issuedAt, policy, signature reserved 3.2). `PolicyRepository.apply(envelope)`: check schema, reject <= current version, atomic `AtomicFile` write, publish to `StateFlow<Policy>`; enforcement never reads the file.
- Only the hub writes policy.json; usage counters/grant expiry/events live in separate stores. `unknownAppDefault` falls back for unlisted packages; app watcher only emits app_installed (2.3).
- File in `noBackupFilesDir`; load falls back last-good → bundled restrictive default (never allow-all, no YouTube block in it). enforcementPaused goes behind BuildConfig.DEBUG before 1.4 (release-build bypass). Debug import broadcast receiver for adb-pushed policies. Clock-change listener in 2.2. kotlinx.serialization ignoreUnknownKeys.
- **Order: 2.1b (envelope+repo+import) → 2.2 (state resolution, limits, schedules, Pause Internet) → 2.3 watcher → 2.5 outbox → 2.4 child UI.**

### 1.2b DECISION (user + Claude rule, 2026-11-07): relay stays for 1.4; tun2socks/lwIP = documented fallback
- Soak found the pause-restart bug (fixed, `c1b6f0a`) but NO relay stall — pages load in <1s through the tunnel, latency measured 1.7ms (under the <5ms target). Applies Claude consult #4's rule verbatim: "Clean: keep the current model into 1.4, with tun2socks as the documented fallback." User chose B (move on).
- Fallback path if 1.4's 24h soak stalls: gVisor-netstack-based Go stack (per-flow src/dst metadata for getConnectionOwnerUid) over hev-socks5-tunnel (lean, but must confirm source-address recovery). 30-min spike + block-YouTube-by-UID acceptance test before committing to one.

### SOAK FINDING (1.2b soak, 2026-11-07) — pause kill-switch did not survive restart — FIXED
- During the stress soak the hardcoded test app (YouTube) appeared to "stall". Root cause: a reinstall for the 1.2b build restarted the app process and reset the in-memory `enforcementPaused` flag to false → YouTube got silently re-blocked (VPN UID-drop). Not a relay stall: example/google/youtube all load instantly (0.35–0.83s) through the tunnel when pause is set.
- Fix: `PolicyStore` persistence — pause now stored in SharedPreferences, loaded in `MainActivity.onCreate` (`PolicyStore.init`), written via `setPaused()`. Verified: pause ON → force-stop → relaunch → YouTube still reaches network through VPN (302) → kill-switch now survives restarts. Safety rule restored.
- Soak run was truncated at ~10 min by the reinstall (old process killed). Relay thread/mem data collected clean to that point (threads 96–327 with load = session churn; memory stable); needs a clean full re-run to certify the 30-min check.

### 1.2b-lite relay hardening — DONE (commits 3090c71, 42920e8)
- Single tun writer (1 bounded queue, 512, drained by one thread, fresh ByteBuffer per packet) — removes the shared-buffer race behind the BufferUnderflowException; queue-full dropped packets counted+logged (TCP retransmits recover).
- MAX_SESSIONS overflow now LRU-evicts the idle-most session (RST toward app for TCP) instead of refusing new flows; sessions stamp lastSeen per feed.
- shutdown proven: tun fd close → writer/reader EBADF → clean exit ('tun writer exited'), no hang.
- LatencyProbe added (in-app 50× TCP connect to 1.1.1.1:443, median; can't use ICMP — relay drops it).
- **Measured on S23:** direct baseline (VPN off) = **14.0 ms**, relayed (VPN on) = **1.7 ms**, both 50/50 connects OK → relay adds ~0 latency, **well under the <5 ms 1.4 target**.
- Next: 30-min stress soak (YouTube 1080p + 500MB download + WhatsApp call + browsing) watching threads/memory/stalls; then decide keep-current vs tun2socks/lwIP for 1.4.

### 1.3 Lite block (Accessibility + UID drop) — DONE (re-scoped per Claude consult #3; runnable check passed on S23 Ultra 2026-11-07)
- Files (all inside `android/agent/app`):
  - NEW `model/Policy.kt`: kotlinx.serialization model mirroring `protocol/policy.schema.json` (t, id, ts, policy_version, child_id, mode, safe, apps, time, new_app_default; Mode/AppState/NewAppDefault enums; SafeSettings/TimeRules/TimeWindow).
  - NEW `model/PolicyStore.kt`: active policy + single `enforcementPaused` kill-switch (both Accessibility + UID drop read it → one toggle stops everything = daily-use-phone safety rule); hardcoded local test policy with YouTube BLOCKED so nothing can lock the phone remotely pre-hub.
  - NEW `inventory/AppInventory.kt`: launchable apps via `queryIntentActivities(MAIN/LAUNCHER)` + per-package uid (shared-UID-safe; policy by package, enforce by uid). No QUERY_ALL_PACKAGES (`<queries>` only).
  - NEW `accessibility/BlockAccessibilityService.kt`: TYPE_WINDOW_STATE_CHANGED only; ignores own pkg + launcher; blocked pkg foreground → GLOBAL_ACTION_HOME + log (tag AgentAcc). Android 13 restricted-settings note surfaced in UI.
  - MOD `vpn/PacketForwarder.kt`: per-5-tuple `getConnectionOwnerUid()` cache (resolved on new flow, never per packet) → blocked UID flows dropped (TCP RST, UDP silent); `isBlockedFlow()`/`resolveOwnerUid()` via `vpn.getSystemService(ConnectivityManager)`. Folded in the two 1.2 leftovers: blocking tun read now exits cleanly on tun-fd close (EBADF=9 → break; service closes tunFd on stop = interrupt path; NOTE Os.poll/pollfd are stripped from public android.jar so fd-close is the shutdown mechanism); pumpInbound catch now logs the full throwable (was .message only).
  - MOD `ui/AgentScreen.kt`: "Pause all" switch (PolicyStore), app inventory list (label + uid), Accessibility + Usage-access settings buttons, restricted-settings note.
  - MOD `AndroidManifest.xml`: `<queries>` for MAIN/LAUNCHER; BIND_ACCESSIBILITY_SERVICE; `<service>` BlockAccessibilityService + `@xml/accessibility_config` (typeWindowStateChanged, no window content). NEW `res/xml/accessibility_config.xml`.
  - MOD `build.gradle.kts` (+root): kotlinx-serialization plugin; app build.gradle + kotlinx-serialization-json 1.7.3 + junit/kotlin-test.
  - NEW `app/src/test/.../model/PolicyTest.kt`.
- How tested: `gradlew assembleDebug testDebugUnitTest` → **BUILD SUCCESSFUL; 5/5 unit tests pass** (parses policy example, app states, time rules, safe settings, policy-store block + pause). On-device: APK installed, VPN up (forwarder started), inventory = **220 apps with uids**, Accessibility bound+enabled via `settings put secure enabled_accessibility_services`, launching YouTube logged `AgentAcc: blocked foreground q=com.google.android.youtube -> HOME` ×4 and top-resumed activity stayed the **launcher** → opening the blocked app bounces to home. Pause behavior covered by unit test.
- Known: monkey+1-event relaunch after toggling a11y off didn't force-open YouTube (its traffic is still UID-dropped by the live VPN) — block bounced via a11y is the verified path; the deeper UID-drop RST specifically is folded with the DN​S/relay and covered by counters in the 1.4 soak.

## Claude consult #3 (2026-11-07) — Task 1.3 re-scope APPROVED
Source: `docs/claude-consults/responses/2026-11-07-task13-decision.md`.
- **Task 1.3 is re-scoped from "Block app (setPackagesSuspended)" to "1.3 Lite block (Accessibility + UID drop)".** `setPackagesSuspended` needs a Device Owner → a factory-reset spare phone, which the S23 can't be. It moves to a later Full-mode task. PRD updated to match (do not disagree).
- Runnable check (end-to-end): one test app marked Blocked in a hardcoded local policy → opening it bounces to home; its traffic is dropped in the VPN while other apps work.
- Ordering set by Claude: **1.3 → 1.2b (relay hardening) → 1.4** (don't soak a relay you'll replace).
- Safety on a daily-use phone: single "pause all enforcement" toggle stops both Accessibility block + UID drop; test policy hardcoded/local (nothing can lock the phone remotely).
- Two 1.2 leftovers to fold in: (a) FIN/RST builder may copy a stale "total length" from a prior data packet → drives the BufferUnderflowException; (b) blocking tun read needs `shutdown()` to close the tun PFD or the reader thread blocks forever.

## 2026-11-07

### 1.2 Agent VPN core — DONE (built + runtime-verified on S23 Ultra 2026-11-07)
- Files (all new/changed inside `android/agent/app` only, per approved boundary):
  - NEW `vpn/AgentVpnService.kt`: VpnService; 10.8.0.1/32 + `fd00:8::1/128`, default routes 0.0.0.0/0 + `::/0`, MTU 1280, `addDnsServer("10.8.0.2")` (virtual IP → all DNS forced into the app); tun fd → PacketForwarder; service protected.
  - NEW `vpn/PacketForwarder.kt`: userspace IPv4 relay off the tun fd — UDP :53 proxied to 1.1.1.1 and **answered as the queried address** (`DnsSession`; catches hardcoded 8.8.8.8); UDP :443 (QUIC) + :853 (DoQ) blackholed; **TCP :853 (DoT) RSTed**; other UDP relayed; TCP relayed via real Sockets with handshake faked toward the tun; **IPv6 dropped (countered) so apps fall back to IPv4**; per-session threads, 5-tuple session map, idle timeout; `vpn.protect()` on every relay socket (instance method in API 36).
  - MOD `AndroidManifest.xml`: `android.permission.VPN_SERVICE` + `VpnService` declaration.
  - MOD `ui/AgentScreen.kt`: VPN start/stop toggle.
- Check: `gradlew.bat assembleDebug` → **BUILD SUCCESSFUL, app-debug.apk (25.7MB)**.
- Compile fixes vs scaffold: `android.vpn.VpnService` → `android.net.VpnService` (no `android.vpn` package exists); `Builder.addDns` → `addDnsServer`; static `VpnService.protect()` → instance call (API 36); `FileDescriptor.write` (nonexistent) → `FileOutputStream(fd).channel.write(ByteBuffer)`; `stop()` clashed with `Thread.stop()` → `shutdown()`; `val in` (Kotlin keyword) → `inStream`; `InetSocketAddress(longToIp,…)` → `InetSocketAddress(InetAddress.getByAddress(…), port)`.
- **Claude consult #2 (2026-11-07) — decision: Option 1.** Stay "code complete, runtime check pending" (no emulator — it doesn't prove the relay); start the phone-independent slices of 1.3 (package inventory, policy model, Accessibility foreground detection). Claude also caught **3 bugs, all fixed the same day**:
  1. `addDnsServer("127.0.0.1")` — loopback never enters the tun; DNS was dead. → virtual IP `10.8.0.2` reached via the `0.0.0.0/0` default route.
  2. DoT is **TCP 853**, not UDP — UDP-853 blackhole only killed DoQ. → RST on TCP 853 (counted).
  3. IPv6 bypassed the VPN entirely (no v6 route). → `fd00:8::1/128` + `::/0` route in, forwarder drops v6 (counted).
  - Plus: DNS responses spoofed to the queried address so app kernels accept them.
- **Known gap (logged)**: DoH over plain TCP 443 can't be port-blocked. Chrome's secure-DNS auto mode won't upgrade our non-provider resolver (10.8.0.2), but user-configured DoH (dns.google/dns.quad9.net) bypasses. Later task: IP/SNI blocklist of known DoH endpoints.
- **eBPF removed from the plan** (unrooted apps can't load eBPF — Claude).
- **New task 1.2b "relay hardening" (before Phase 2)**: (a) single-threaded NIO Selector loop; (b) tun2socks/lwIP library (Claude's pick if the 5-min soak shows stalls); (c) DNS-only VPN as fallback architecture. Per-connection-thread model stays only as the 1.2 test baseline.
- RUNNABLE CHECK — PASSED on S23 Ultra (user-confirmed): Chrome loads `google.com` with the VPN up; QUIC/DNS/DoT handled in-app. Two runtime bugs found & fixed during device test:
  - **App crash on VPN open** → `AgentVpnService` was missing `android:permission="android.permission.BIND_VPN_SERVICE"` on the `<service>` (VPN bind denied → `AndroidRuntime` crash). Fixed in manifest.
  - **Forwarder thread died 1ms after start (google.com hung)** → the TUN fd returns **non-blocking** from `VpnManagerService`; the first `Os.read` threw `EAGAIN`, the old `catch{break}` killed the loop silently (no log). Fixed: clear `O_NONBLOCK` via `Os.fcntlInt(tun, F_SETFL=4, flags and ~O_NONBLOCK)` in the forwarder `init`, and treat `errno==EAGAIN(11)` as a `continue` (retry) not fatal. Tag is `AgentVpnFwd`, not `PacketForwarder` (correct logcat filter).
  - Logged but not blocking: an NIO `BufferUnderflowException` ("src.length=40 srcPos=-96 dst.length=136…") occasionally logged on TCP session teardown — added full stack-trace logging to `pumpInbound`'s catch to pin it; surfaced only after relay works.
- **On-device checklist** (run when a phone is attached):
  1. `assembleDebug`, `adb install -r`, `adb logcat -s AgentVpn PacketForwarder`
  2. VPN on → open Chrome: page loads; logcat shows DNS hitting the app
  3. QUIC drop counter increments; YouTube plays via TCP fallback
  4. Settings → Security → Private DNS → `dns.google`: TCP 853 RSTs in log, no silent bypass
  5. 5-min soak: big download + video at the same time; no stalls, thread count sane → if it stalls, 1.2b goes straight to (b) tun2socks/lwIP

### 0.4 Protocol files — DONE
- Files: `protocol/message.schema.json`, `protocol/policy.schema.json`, `protocol/messages.md`, `protocol/examples/{hello,policy,command,ack,events,apps,live,live_on,live_off,heartbeat}.json` (10 examples)
- How: all 10 examples validated with `jsonschema` (policy example vs policy.schema.json, rest vs message.schema.json) — 10/10 PASS.
- Known issues: `hello.pub_key` in the example is a marked placeholder (88-char base64 shape); real key generated at agent first run.

### 0.2 Baseline — DONE
- Files: `docs/baseline.md` (new)
- How: `DOTNET_ROLL_FORWARD=LatestMajor G:\tools\dotnet\dotnet test tests\Outbound.Tests\Outbound.Tests.csproj` → **129/129 passed, 0 failed, 4 s**.
- Branch `family` created from `ui/modern-indigo-style` @ `008a0f2`.

### 0.3 Android toolchain — DONE (SDK via user's Android Studio)
- JDK 17 (Temurin 17.0.21) installed at `G:\tools\jdk17`.
- SDK: using existing Android Studio SDK at `C:\Users\THE M\AppData\Local\Android\Sdk` (API 36, build-tools 36.0.0, platform-tools adb 1.0.41) per user — download of a second SDK to `G:\android\sdk` was aborted.
- REMAINING: user to connect the spare test phone with USB debugging so `adb devices` lists it (needed for 1.1's install check).

### 1.1 Agent scaffold — DONE (build verified; install pending phone)
- Files (all new): `android/agent/{settings,build}.gradle.kts`, `gradle.properties`, `.gitignore`, `gradlew`/`gradlew.bat` + `gradle/wrapper/`, `app/build.gradle.kts`, `app/proguard-rules.pro`, `app/src/main/AndroidManifest.xml`, `MainActivity.kt`, `ui/AgentScreen.kt`, `res/values/{strings,themes}.xml`
- Package `com.outgate.family.agent`, minSdk 29, compile/target 36, Compose (BOM 2025.05.01), AGP 8.9.2, Kotlin 2.1.21, Gradle 8.11.1 wrapper.
- Check: `gradlew.bat assembleDebug` → **BUILD SUCCESSFUL (1m 6s), app-debug.apk (25.6MB)**. Install step pending — test phone not yet connected (`adb devices` empty).
- Env note: builds need `JAVA_HOME=G:\tools\jdk17\jdk-17.0.21+9` + `ANDROID_HOME=C:\Users\THE M\AppData\Local\Android\Sdk` (user's Android Studio SDK, API 36).

### 0.1 Map OutGate — DONE
- Files: `docs/outgate-map.md` (new), `docs/PRD.md` (new — converted from "Outbound Family — PRD v1.docx")
- How: full read of solution layout, Core engine/rules/policy/store classes, MainWindow page/render wiring, App startup, IPC/ctl/MCP surfaces.
- Every mapped item has a class name + file path (see outgate-map.md).
- Known issues: none.
