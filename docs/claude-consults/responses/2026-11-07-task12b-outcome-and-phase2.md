# Claude consult #5 response — Phase 2 architecture (fresh session, 2026-11-07)

Verdict: **go with (a) — JSON policy file on device**, with two changes.

## 1. Replace the whole policy, don't merge it
"Load/merge" will cause problems later. Make the policy a single document that is only ever replaced whole:

```
PolicyEnvelope {
  schemaVersion: Int        // format of the file
  policyVersion: Long       // goes up by one each time the hub issues a policy
  issuedAt: Instant
  policy: Policy
  signature: reserved for 3.2
}
```

`PolicyRepository.apply(envelope)`: check schema, reject any policyVersion that isn't higher than the current one, write the file atomically with `AtomicFile` (temp file + rename), then publish the new policy. Enforcement code (VPN UID-drop, limit checker, app watcher) watches a `StateFlow<Policy>` and NEVER reads the file itself. When the 3.2 hub sync arrives, it just calls `apply()`. Nothing else changes.

## 2. Only the hub writes the policy file; device state lives elsewhere
| What | Where |
|---|---|
| Parent-authored policy | policy.json (hub or debug import) |
| Daily usage counters, last reset date | Room or prefs, kept apart from the policy |
| Temporary grants from approved requests (2.4) | Separate store, each with an expiry |
| Events | Room outbox (2.5) |

Affects 2.3: do NOT have the app watcher write "new app = Blocked" into the policy. Put `unknownAppDefault: BLOCKED` in the policy; any package the policy doesn't list falls back to that default. The watcher only sends the app_installed event; the parent's decision comes back as a new policy version.

## Other things to get right now
- **Location:** `noBackupFilesDir` — internal storage the child can't reach without root; keeps an old policy out of Auto Backup restores.
- **Load failure:** fall back to last-good file, then to a BUNDLED default. The default must never be "allow all" — restrictive baseline (unknownAppDefault: BLOCKED, internet for system apps only). No YouTube test block in it.
- **enforcementPaused ≠ "Pause Internet".** Pause Internet = parent-issued policy state. enforcementPaused = developer kill switch; if it ships in a release build it's a child-usable bypass. Put it behind `BuildConfig.DEBUG` before 1.4.
- **Debug import path:** debug-only broadcast receiver:
  `adb shell am broadcast -a <pkg>.DEBUG_APPLY_POLICY --es path /sdcard/Download/p.json`
  Receiver reads the file and calls apply() — test limits/schedules/Pause Internet without rebuilding.
- **Clock tampering:** child can change the device clock; schedules depend on it. In 2.2 listen for `ACTION_TIME_CHANGED` / `TIMEZONE_CHANGED` and send a clock_changed event to the outbox.
- **Parsing:** kotlinx.serialization with `ignoreUnknownKeys = true` so a newer hub can add fields without breaking older agents.

## Suggested order
1. **2.1b**: PolicyEnvelope + PolicyRepository (atomic write, version check, fallback chain, StateFlow) + debug import.
2. **2.2**: state resolution (policy + temporary grants + unknownAppDefault), daily limits with UsageStatsManager counters in their own store, schedules, Pause Internet.
3. **2.3**: app watcher — only sends events.
4. **2.5 outbox BEFORE 2.4** — the child UI's request button needs somewhere durable to save the request.
