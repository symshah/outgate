# Claude consult #4 — status + 1.2b decision (2026-11-07)

## Progress since your consult #3 decision

**Task 1.2 and Task 1.3 are both DONE.**

1. **Task 1.2 runtime-verified** (committed `8ec0f83` + `bb1485c`): VPN relay works end-to-end on the S23 Ultra, google.com/github/multiple pages load. Fixed the two on-device bugs (BIND_VPN_SERVICE crash; non-blocking TUN fd → EAGAIN killing the forwarder thread 1 ms after start — cleared O_NONBLOCK via `Os.fcntlInt` + EAGAIN-retry).

2. **Task 1.3 re-scoped + DONE** (committed `e68edef`, per your consult #3 "Lite block (Accessibility + UID drop)"):
   - Policy model: kotlinx.serialization classes matching `protocol/policy.schema.json`, `policy_version` carried from day one. **5/5 JVM unit tests pass** (parse the real example + policy-store block/pause).
   - `PolicyStore` with single `enforcementPaused` kill-switch + a hardcoded YouTube-blocked test policy (nothing can lock the phone remotely pre-hub).
   - App inventory: launchable apps + per-package uid via `queryIntentActivities` + `<queries>` (no QUERY_ALL_PACKAGES). **220 apps inventoried on-device.**
   - Accessibility block: `TYPE_WINDOW_STATE_CHANGED` → `GLOBAL_ACTION_HOME`. **On the S23, opening YouTube bounced to home 4× (logcat `AgentAcc -> HOME`) and top-resumed stayed the launcher.** Enabled via `settings put secure enabled_accessibility_services` — the restricted-settings gate did NOT block the adb enable.
   - VPN UID drop: per-5-tuple `getConnectionOwnerUid()` cache, blocked UID → TCP RST / UDP silent drop.
   - Folded in both 1.2 leftovers you flagged: (a) pumping the tun read through fd-close for clean shutdown (EBADF=9 → break; `Os.poll/pollfd` are stripped from the public android.jar, so closing the tun PFD in stopVpn() is the interrupt path); (b) pumpInbound catch now logs the full throwable.

## The BufferUnderflowException — observed, still unexplained

Your diagnosis: `src.length=40 srcPos=-96 dst.length=136 dstPos=0 length=136` → a 136-byte dest filled from a 40-byte source at offset −96 (= 40 − 136); teardown (FIN/RST) packets are header-only, so a stale "total length" from a prior data packet is the prime suspect.

Status: it's REMOVED from active paths (we don't see it during normal browsing/blocking now), but I still want it dead before 1.4's 24-h soak. Let me confirm an important detail so I don't chase a ghost: **is it possible the "tcp inbound pump ended" line was the *normal* teardown of a session where the NIO `writeTun` raced a session-close** (buffer freed/closed while still being written), rather than a stale-length in the packet builder? If so, what exactly should I instrument to distinguish "builder stale length" from "writer racing session close"?

## Decision needed — next step is 1.2b relay hardening (per your ordering: 1.3 → 1.2b → 1.4)

Your Task-1.2 note offered 3 options: (a) single-threaded NIO Selector loop, (b) tun2socks/lwIP library (your pick "if the 5-min soak shows stalls"), (c) DNS-only VPN fallback. Task 1.4's acceptance is 24-h browsing/YouTube/WhatsApp with <5 ms added latency.

Given the relay currently works and blocks (per-connection-thread model), and the BufferUnderflow is the main stability smell, my leaning is:
- **A)** Run the 5-min soak NOW against the current relay. If it stalls → 1.2b goes to tun2socks/lwIP (option b). If it stays clean → defer heavy 1.2b and let the current model carry into 1.4, with 1.2b held as a fallback.
- **B)** Pre-emptively go to tun2socks/lwIP now (option b) and rebuild the relay around it before 1.4, treating the current userspace stack as throwaway.

You warned "don't soak a relay you already plan to replace" — which is exactly the tension. Which do you want: soak-first-then-decide (A), or pre-emptive tun2socks/lwIP (B)? If B, which library do you prefer (hev-socks5-tunnel, tun2socks native, another)? My call is A (cheap, evidence-based), but I'll follow your steer.