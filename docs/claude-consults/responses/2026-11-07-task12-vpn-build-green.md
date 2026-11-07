You said:
# OutGate Family — Status update + decision request (Task 1.2)

## Project recap
Local-first parental control on the existing OutGate Windows codebase (G:\OutboundWin, .NET 8, branch `family`):
- Android child agent app (package `com.outgate.family.agent`, minSdk 29, compile 36) enforces controls on the phone via a VpnService.
- Windows laptop = source of truth + dashboard + Telegram bot for the parent.
- No cloud. Parent gets alerts/controls via Telegram/email only.
Plan: Phases 0–6, 22 tasks, one task per session, each task has a runnable check. Progress log: docs/progress.md.

## Where we are
Phase 0 (baseline, toolchain, protocol schemas, OutGate map) and Task 1.1 (agent scaffold) are DONE. Baseline: 129/129 dotnet tests pass. Scaffold builds: app-debug.apk 25.6MB.

**Task 1.2 = the Android VpnService core, now code-complete and compiling:**
- `AgentVpnService.kt` (93 lines): VpnService; Builder adds 10.8.0.1/32 + default route 0.0.0.0/0 + MTU 1280 + `addDnsServer("127.0.0.1")` so ALL DNS is forced into the app; establishtunnel fd handed to the forwarder; protect() on the service.
- `PacketForwarder.kt` (453 lines): userspace IPv4 relay reading packets off the tun fd:
  - UDP :53 → proxied to a real resolver (1.1.1.1), responses written back to the tun (proves "DNS hits the app")
  - UDP :443 and :853 → blackholed (kills QUIC + DoT so they can't bypass DNS control)
  - other UDP → relayed via DatagramSocket sessions
  - TCP → relayed via real Sockets, with the 3-way handshake faked toward the tun so the phone's stack completes it
  - per-session threads, session map keyed by 5-tuple, idle timeout, VpnService.protect() on every relay socket (via instance method — API 36 made it non-static)
- Manifest: VPN_SERVICE permission + VpnService declaration. UI: VPN start/stop toggle.

Build: `gradlew.bat assembleDebug` → **BUILD SUCCESSFUL, app-debug.apk 25.7MB** (JDK 17 at G:\tools\jdk17, SDK from user's Android Studio, API 36).

Compile journey worth noting: the scaffold initially used `import android.vpn.VpnService` (wrong package — real one is `android.net.VpnService`), `Builder.addDns` (real: `addDnsServer`), static `VpnService.protect()` (instance method in API 36), `FileDescriptor.write` (doesn't exist — now a FileOutputStream channel), and a `stop()` name clashing with Thread.stop (renamed `shutdown`). All fixed; build green.

## The open decision (what I need from you)
The task's runnable check is: with VPN active, Chrome loads pages; DNS hits the app (logcat); restricted DNS/QUIC/DoT traffic is blocked; normal traffic relays. That check needs a device. The user's spare test phone is NOT connected yet (adb devices is empty). Options:

1. **User connects the test phone (USB debugging) → I install the APK, start the VPN, and verify all four check items via logcat + browser navigation.** Most faithful check.
2. **Spin up an AVD emulator on this Windows box** (x86_64, API 36). No physical phone needed, but emulator images are a multi-GB download and VPN-on-emulator can be flaky.
3. **Commit the compiling PoC now and defer the runtime check**, moving to the next task (1.3, app blocklist enforcement on top of the VPN).

My lean: **option 1** if the phone is at hand (it's the real target, and the check is the whole point of the task); otherwise **option 3** (emulator is the last resort — slow, and I'd rather not burn an hour on image downloads for a check that's better done on the actual device).

Secondary design question, if you have an opinion: is a **userspace per-connection Thread relay** (current PoC — simple, auditable, ~one thread per connection) an acceptable architecture for Task 1.2, with a note that production-grade throughput (kernel eBPF or a single epoll-style selector) is a later optimization? For a parental-control agent on a single phone, is the PoC's overhead acceptable, or should I redesign the loop before going further?


--- Claude responded (transcript tail) ---
he VPN).

My lean: **option 1** if the phone is at hand (it's the real target, and the check is the whole point of the task); otherwise **option 3** (emulator is the last resort — slow, and I'd rather not burn an hour on image downloads for a check that's better done on the actual device).

Secondary design question, if you have an opinion: is a **userspace per-connection Thread relay** (current PoC — simple, auditable, ~one thread per connection) an acceptable architecture for Task 1.2, with a note that production-grade throughput (kernel eBPF or a single epoll-style selector) is a later optimization? For a parental-control agent on a single phone, is the PoC's overhead acceptable, or should I redesign the loop before going further?

Message collapsed
Show more
just now



Claude responded: Pick option 1, but don't mark Task 1.2 DONE without the device check.
Weighing a rewrite of the hand-rolled TCP relay

Weighing a rewrite of the hand-rolled TCP relay

Pick option 1, but don’t mark Task 1.2 DONE without the device check. If the phone isn’t connected this session, commit as “1.2 code-complete, runtime check pending.” Then start only the parts of 1.3 that don’t depend on the relay working: the package inventory, the policy model, and Accessibility foreground detection. Everything else in 1.3 sits on top of the relay, so an unverified relay is the wrong foundation. I agree the emulator isn’t worth the download.

Fix three bugs before the device test. Otherwise the test fails or passes for the wrong reasons.

Fix before testing

1. addDnsServer("127.0.0.1") will break DNS. Loopback traffic never enters the tun, so DNS queries go to the phone’s own 127.0.0.1, where nothing listens, and fail. Use a virtual IP inside the tunnel and intercept that:


kotlin
.addAddress("10.8.0.1", 32)
.addDnsServer("10.8.0.2")   // not assigned to anything; routed into the tun by 0.0.0.0/0

Keep intercepting all UDP :53 regardless of destination, which also catches apps with hardcoded 8.8.8.8.

2. DoT runs on TCP 853, not UDP. Blackholing UDP 853 only stops DNS-over-QUIC; Android Private DNS (DoT) goes straight past it. Send RST on TCP 853 as well. Also note that DoH runs over ordinary TCP 443, so no port rule can block it. Chrome’s secure-DNS auto mode won’t upgrade a non-provider resolver like 10.8.0.2, but a user-set DoH provider will bypass you. That gets handled later with an IP/SNI blocklist of known DoH endpoints, so log it as a known gap in progress.md.

3. IPv6 bypasses the VPN entirely. You only route IPv4, and Etisalat home routers hand out IPv6. Any IPv6 connection skips the tunnel and all your blocking. Capture IPv6 and drop it, so apps fall back to IPv4:


kotlin
.addAddress("fd00:8::1", 128)
.addRoute("::", 0)
// forwarder: any packet with version nibble 6 -> drop
On-device checklist (once adb devices shows the phone)

gradlew.bat assembleDebug
adb install -r app\build\outputs\apk\debug\app-debug.apk
adb logcat -c && adb logcat -s AgentVpn PacketForwarder
Start the VPN and open Chrome. Pages load, and logcat shows DNS queries with their owning app.
QUIC drop counters increase, and YouTube still plays because it falls back to TCP.
Set Settings → Private DNS → hostname dns.google. The TCP 853 RST shows in logs, and browsing still works or degrades visibly; it does not silently bypass.
Run a large download plus a video together for 5 minutes. No stalls, and the thread count stays sane (adb shell ps -T -p <pid> | find /c /v "").

Check 4 matters most for the next question.

Thread-per-connection relay

Fine for 1.2, not fine to build further phases on.

The real risk is correctness, not throughput. A hand-rolled TCP relay needs correct seq/ack, window, retransmit, out-of-order, FIN/RST and MSS handling. Most first-cut relays work for page loads and then stall on large transfers or long-lived connections, which is exactly what a parental agent running 24/7 will hit.
Thread cost is real on a phone. A busy phone keeps 100–300 open connections, so that many threads means memory pressure and battery drain. It also means many threads writing to one tun fd, so those writes must be serialized through a single writer or queue.
eBPF is not an option. Unrooted apps can’t load eBPF programs, so take it off the plan.

Add a dedicated task, “1.2b relay hardening,” before Phase 2, choosing one of:

(a) Single-thread NIO Selector loop with one tun reader and one tun writer queue. All Kotlin, auditable, and still your own TCP logic.
(b) Embed a proven lwIP-based tun2socks library and keep only the policy layer in Kotlin. This brings a correct TCP stack for free, at the cost of native code in the build. It’s my pick if the step 4 soak test shows stalls.

Also worth knowing:

(c) DNS-only VPN. Route only 10.8.0.2/32 into the tunnel, so you relay nothing except DNS. Per-app blocking then becomes NXDOMAIN for the blocked app’s UID (via getConnectionOwnerUid) plus the Accessibility bounce. Many DNS-filter apps work this way. It loses QUIC and DoT blocking and the hard per-UID packet drop.

Keep (c) as the fallback architecture if the relay proves unreliable on the real phone.






just now

Reply








Claude is AI and can make mistakes.
Opus 5.5
 High
Manual
Claude finished the response
Used in this session
Memory: Read · Parental Control App, Outbound

Memory
Read · Parental Control App, Outbound
Buttons that scroll the chat to where Claude used each one — press Tab until focus enters the card, Escape to return.