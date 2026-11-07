# Claude consult — Task 1.3 decision (2026-11-07)

Status: **Task 1.2 is now DONE and runtime-verified.** Good news on all fronts.

## Progress since your last answer (Option 1, consult #2)

1. **VPN relay works end-to-end on the real phone** (S23 Ultra). User confirms **google.com, GitHub, and multiple pages load through the tunnel**. Acceptance check passed.

2. **Two runtime bugs found & fixed on-device:**
   - App crashed opening the VPN → `AgentVpnService` was missing `android:permission="android.permission.BIND_VPN_SERVICE"` on the `<service>` (VPN bind denied → `AndroidRuntime` crash). Fixed in manifest.
   - Forwarder thread died 1 ms after start (google.com hung) → the TUN fd from `VpnManagerService` returns **non-blocking**; the first `Os.read` threw `EAGAIN`, and the old `catch{break}` killed the loop silently. Fixed by clearing `O_NONBLOCK` via `Os.fcntlInt(tun, F_SETFL, flags and ~O_NONBLOCK)` in the forwarder `init` and treating `errno==EAGAIN(11)` as a `continue`. Log tag is `AgentVpnFwd`.

3. Known non-blocking leftover: an NIO `BufferUnderflowException` ("src.length=40 srcPos=-96 dst.length=136 dstPos=0 length=136") appears in the log on some TCP session teardowns. Does not break the relay. I added full stack-trace logging to `pumpInbound`'s catch so the next pass pins it exactly. Suspect: `tunOut.write(ByteBuffer.wrap(pkt))` — worth checking before Task 1.4 (full packet path / 24h soak).

4. Committed: `8ec0f83` (relay working) + `bb1485c` (progress closeout).

## Decision needed — what is "next" now

The **PRD Task 1.3 is "Block app" via `setPackagesSuspended`** → requires **Device Owner** (`adb shell dpm set-device-owner`), which needs a **factory-reset phone with no accounts**. The user's S23 Ultra is in daily use — we can't wipe it for this.

Your consult #2 said: *"start the phone-independent slices of 1.3 (package inventory, policy model, Accessibility foreground detection)."*

Options:
- **A)** Repurpose Task 1.3 now: build the **app inventory list** (query installed packages + usage), **policy model** (plain Kotlin classes reading `protocol/policy.schema.json` — matches future 2.1 anyway), and an **Accessibility foreground detector** stub — all testable on-device without a Device Owner or a wipe. This lines up with the Lite-mode architecture you picked in the baseline (best-effort block via UID + Accessibility home-key).
- **B)** Do **1.2b relay hardening first** (NIO Selector loop or tun2socks/lwIP) before any app-blocking work, because 1.4's 24-h soak will stress the current per-connection-thread relay. This would mean holding 1.3 entirely.
- **C)** Keep the PRD's 1.3 exactly (setPackagesSuspended) and just stub it as non-runnable on this phone, moving 1.3's real check to when a test device is reset. Lowest value.

My lean: **A now** (inventory + policy model + Accessibility kernel are the foundation of Lite-mode blocking and are all testable today), then revisit 1.2b hardening at 1.4. But it's your call — I want to follow the PRD discipline and your architecture unless you say otherwise.

Do you approve re-scoping the immediate next step to the Task 1.3 phone-independent slices (Option A)?