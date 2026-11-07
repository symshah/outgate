You said:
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

--- Claude responded (transcript tail) ---
ader-only FIN/RST packet is built using the previous data packet’s total length.
A shared mutable buffer across threads. Two session threads use the same ByteBuffer or scratch array, and one changes its position or limit while the other is mid-copy. With one thread per connection, this is a very plausible bug, and it fits “only on some teardowns.”

How to tell them apart:

Read the top frames of the full stack trace you’ve added.
If the throwing frame is in your packet-builder code, it’s (1) or a shared scratch buffer in the builder.
If it’s inside java.nio or libcore write code called from writeTun, it’s the writer path, meaning a shared buffer, because a closed channel throws something else.
Add a guard at the build site. Before every copy, require() the lengths are sane and log them in one line:
thread name and 5-tuple
TCP flags
ipTotalLen, ipHdrLen, tcpHdrLen, payloadLen
source array length
the buffer’s position/limit/capacity
System.identityHashCode(buffer)
Read the guard logs. Bad lengths on a FIN/RST from a single thread point to (1). The same identityHashCode showing up in two threads at about the same time points to (2).
Do the confirming experiment. Route all tun writes through one LinkedBlockingQueue drained by one writer thread, and allocate a fresh array per outgoing packet. If the exception disappears, it was (2).

You want that queue and those fresh arrays anyway, so do them now. That leads straight into the decision.

1.2b: A, with a “1.2b-lite” applied first

My earlier warning was about burning a 24-hour soak on throwaway code. A short stress soak is cheap evidence, so A is right. First apply the low-cost fixes that any architecture needs:

Single tun writer: a queue plus one writer thread, with no shared buffers.
Bounded sessions: a session cap (e.g. 512) with idle-LRU eviction, so a burst can’t create unlimited threads. Send an RST to whatever gets evicted.
The guard and logging above stay in place.

Make the soak 30 minutes and stressful, not 5 minutes of browsing. Run all of these at the same time:

YouTube at 1080p
a large download (500 MB or more)
a WhatsApp video call
normal browsing

Watch:

thread count every minute (ps -T), which should plateau
app memory via dumpsys meminfo com.outgate.family.agent, which should stay flat
stalls and any exceptions in AgentVpnFwd

Measure the <5 ms latency target now; 1.4’s pass/fail depends on it. ICMP ping won’t go through your relay. Add a small in-app probe that makes 50 TCP connects to the hub’s port 47800 on the LAN, run it with the VPN off and then on, and compare the medians.

Decision rule:

Clean: keep the current model into 1.4, with tun2socks as the documented fallback.
Stalls, thread or memory growth, or latency over target: move to option (b).
If you end up on (b): pick by capability, not name

Your blocking depends on per-flow source/destination metadata for the getConnectionOwnerUid() lookup and later per-domain policy. Many tun2socks designs hand each connection to a local SOCKS5 server, which only sees it coming from 127.0.0.1. Then you lose the original 5-tuple, and with it the UID attribution.

Before choosing a library, check that it either:

exposes the original src/dst per flow through a callback or metadata, or
does policy and UID matching itself.

As I understand it, gVisor-netstack-based Go stacks expose per-flow metadata natively, which makes them easier to fit, at the cost of a gomobile/native build. hev-socks5-tunnel is lean, but confirm how you’d recover the source address through its SOCKS path before choosing it. I can’t verify current library features from here, so make that a 30-minute spike with one acceptance test: block YouTube by UID through the library. Pick whichever passes.

Record the guard results and soak numbers in progress.md either way. They are the evidence for the 1.2b decision.


Create a doc





just now
How is Claude doing this session?
Bad
Fine
Good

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