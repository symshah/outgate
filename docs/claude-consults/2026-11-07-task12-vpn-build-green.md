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
