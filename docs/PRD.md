# OutGate Family — PRD v1
Nov 7, 2026 · @syed masood shah

## Overview
OutGate Family is a local-first parental control product built on OutGate, the existing per-app outbound firewall for Windows (G:\OutboundWin). An Android agent on each child's phone enforces rules; OutGate on the parent's laptop gains a Family module and becomes the hub and dashboard; a Telegram bot delivers alerts and reports to the parent's iPhone. No cloud server; family data stays on the laptop.
Pitch: Kids get the apps; you control the internet inside them, and your family's data never leaves home.
Goals for v1
1. A child phone is protected within 2 minutes of pairing, with no configuration (safe defaults).
1. Parent can set any app to Allowed, Offline only, or Blocked, and the change applies on the child phone within 5 seconds on home Wi-Fi.
1. Rules keep working when the laptop is off or the child is on mobile data.
1. In Full mode, the child cannot uninstall, disable or bypass the agent.
1. Parent gets a readable report on the iPhone on request (/report) and a weekly email.
Success metrics (first 3 months, own family + beta testers)
1. Zero successful agent bypasses in Full mode during testing
1. Agent battery use under 5% per day
1. Median rule-apply time under 5 seconds on LAN
1. Setup completed by a non-technical parent in under 15 minutes (Full mode, including phone reset)

## Users and key scenarios
Two users: the parent (non-technical, has a Windows laptop and an iPhone) and the child (Android phone, any age 6–17).

| User | Device | Needs |
| --- | --- | --- |
| Parent | Windows 10/11 laptop (hub), iPhone (Telegram) | Block apps, limit time, see activity, approve requests, get alerts |
| Child | Android 10+ phone (agent) | See own rules and remaining time, request more time |

Scenarios
1. Setup. Parent installs OutGate on the laptop, turns on Family mode, clicks Add child, factory-resets the child phone, taps the welcome screen 6 times and scans the QR code. Agent installs as Device Owner, pairs with the hub, applies safe defaults.
1. Offline-only game. Child wants Roblox. Parent sets it to Offline only: the app opens but has no internet.
1. New app. Child installs Discord. Parent gets a Telegram message with name, category and age rating, and taps Allow / Offline / Block.
1. Bedtime. At 22:00 the phone blocks all apps except Phone, Messages and allowed exceptions, with no laptop involvement.
1. More time. Child taps Request 30 minutes. Parent approves in Telegram; the agent extends the limit.
1. Report. Parent at work sends /report in Telegram and gets today's summary per child.
1. Tamper. Child resets the phone from recovery mode. The phone requires the parent's Google account to set up, and the parent gets a "stopped reporting" alert.

## Scope
v1 covers Android child phones, one Windows hub per family and Telegram/email for the parent's iPhone.
In v1
1. Android child agent (Android 10+), Full mode (Device Owner) and Lite mode
1. Per-app states: Allowed / Offline only / Blocked
1. Safe defaults: category DNS blocklists, SafeSearch, YouTube Restricted Mode, default bedtime
1. Time rules: per-app and whole-phone daily limits, bedtime, school hours, Pause Internet
1. New-app approval
1. Activity: screen time per app, top domains per app, blocked attempts, current app
1. Child view: own rules, remaining time, Request more time
1. OutGate Family module: device switcher, phone states in Rules and Review, phone flows in Activity and Map, local SQLite, LAN sync, QR pairing
1. Telegram bot: alerts, /report, approval buttons, simple commands
1. Weekly email report (SMTP)
1. Tamper protection and tamper alerts
Out of v1 (deliberately)
1. Reading messages, screenshots, keylogging, call/SMS logs
1. Continuous location tracking
1. Hidden or disguised agent
1. iOS child devices
1. Native iPhone/Android parent app
1. Cloud server or accounts
1. Remote access to the hub from outside the home (Telegram covers this)
1. Home-network DNS filtering on the hub
1. WhatsApp integration

## System architecture
Three components, no cloud server: the child phone enforces, the laptop stores and controls, Telegram carries alerts to the parent.
system architecture · 3 components
1. Child agent (Android): enforces every rule on the phone and keeps working offline or on mobile data. Child internet goes straight out after local filtering.
1. OutGate with the Family module (Windows laptop): source of truth for rules, stores all activity, shows each phone in OutGate's existing views (Overview, Activity, Rules, Review, Map) through a device switcher, and runs the Telegram bot and weekly email. PC monitoring keeps working as today.
1. Parent iPhone: Telegram and email only in v1. The full dashboard is on the laptop.
1. Data flow: rules and commands go hub → agent over a LAN WebSocket; events and usage go agent → hub, queued on the phone when the hub is unreachable.

## Functional requirements
Six features make up the product; each has testable acceptance criteria.

### F1 — Safe by default
On first pairing the agent applies a default policy without parent input.
1. Block DNS categories: adult, gambling, malware/phishing, ads and trackers (open-source blocklists bundled, updated by the hub weekly)
1. Force SafeSearch: rewrite google.*, bing.com to their SafeSearch hosts; youtube.com to restrict.youtube.com
1. Block known DoH/DoT providers so apps cannot bypass the agent's DNS
1. Default bedtime 22:00–06:00 (editable)
Done when: a fresh phone, without parent action, cannot open a listed adult domain and YouTube shows Restricted Mode.

### F2 — Per-app states
Every installed app has exactly one state.

| State | Behaviour |
| --- | --- |
| Allowed | App opens, internet allowed (subject to F1 DNS filtering) |
| Offline only | App opens, all its packets are dropped by the agent's VPN |
| Blocked | App is suspended (setPackagesSuspended) and cannot open |

1. System apps that must never be blocked: Phone, Messages, Settings (restricted), the agent, emergency apps
1. New apps default to Blocked until approved (F4); configurable per child to Allowed
Done when: switching an app between states on the hub takes effect on the phone in under 5 s, and an Offline only app shows no network traffic in the agent log.

### F3 — Time rules
1. Daily limit per app and for the whole phone (minutes)
1. Schedules: bedtime, school hours (days + time ranges); during a schedule only an allow-list runs
1. Pause Internet: instantly sets all apps to Offline only until resumed
1. Time is counted on the phone using UsageStatsManager; limits are enforced on the phone, not the hub
1. Time zone and clock come from the network; the child cannot change them (F6)
Done when: with the laptop switched off, a 30-minute limit on YouTube blocks it after 30 minutes of foreground use.

### F4 — New-app approval
1. Agent detects installs (PACKAGE_ADDED) and sets the app to Blocked
1. Hub looks up name, category and content rating (Play Store listing) and sends a Telegram message with three buttons: Allow / Offline / Block
1. Parent's choice syncs to the phone; unanswered requests stay Blocked
Done when: installing an app produces a Telegram message within 60 s while the laptop is on, and tapping Allow lets it open.

### F5 — Activity and reports
Collected by the agent, stored on the hub:
1. Screen time per app per day, unlocks, use after bedtime
1. Domains contacted per app (from DNS queries and TLS SNI), with counts
1. Blocked attempts (app opened while Blocked, domain blocked, limit reached)
1. Current foreground app (sent every 5 s only while the dashboard is open on Live view)
Shown on the laptop dashboard and summarised in Telegram /report and the weekly email in plain language, e.g. "Ahmed: 3h 10m today, mostly YouTube after 21:00, 6 blocked gambling attempts."
Not collected: page URLs, search terms, message content, screenshots, location.
Done when: /report returns a correct summary matching the dashboard totals for the day.

### F6 — Child view and requests
1. Child app shows: remaining time per limited app, current schedule, list of blocked/offline apps, and a "What my parents can see" screen
1. Request button: 15 / 30 / 60 minutes for an app, or unblock an app, with an optional short reason
1. Requests go to the hub and to Telegram with Approve / Deny buttons
1. Persistent notification while the agent runs
Done when: a child request approved in Telegram extends the limit on the phone within 10 s.

## Tamper protection
Full mode makes the agent impossible for the child to remove; Lite mode only guarantees the parent is alerted.

|  | Full mode (recommended) | Lite mode |
| --- | --- | --- |
| Setup | Factory reset + QR provisioning; agent becomes Device Owner | Normal APK install + pairing, no reset |
| Can child uninstall the agent? | No | Yes, with effort |
| Parent guarantee | Agent cannot be removed or bypassed | Alert within 2 minutes if protection is removed |
| Target | Children up to ~15, new phones | Older teens, phones that cannot be reset |

Full mode restrictions applied by the agent (DevicePolicyManager)
1. setUninstallBlocked on the agent; Device Owner apps cannot be uninstalled
1. Always-on VPN with lockdown (setAlwaysOnVpnPackage(pkg, true)): no VPN = no internet
1. DISALLOW_CONFIG_VPN, DISALLOW_CONFIG_PRIVATE_DNS (Private DNS cannot be changed)
1. DISALLOW_SAFE_BOOT, DISALLOW_FACTORY_RESET, DISALLOW_DEBUGGING_FEATURES
1. DISALLOW_ADD_USER, DISALLOW_CONFIG_DATE_TIME, DISALLOW_APPS_CONTROL (no force stop / clear data)
1. DISALLOW_INSTALL_UNKNOWN_SOURCES
1. Factory Reset Protection policy: after a recovery-mode reset, setup requires the parent's Google account (setFactoryResetProtectionPolicy, Android 11+)
1. Agent restarts on boot (BOOT_COMPLETED) and runs as a foreground service
Lite mode protections
1. Device Admin + Accessibility service + Usage Access
1. Accessibility overlay blocks the Settings screens that remove admin or the agent, and the VPN settings page
1. Heartbeat to the hub every 60 s; missing for 2 minutes on home Wi-Fi → alert
Tamper alerts (both modes)
1. Agent stopped reporting (laptop on, phone expected on Wi-Fi)
1. VPN interrupted, permission revoked, admin removed
1. Phone reset or re-provisioned
Release device: only from the hub, with the parent PIN. The agent clears all restrictions and removes itself as Device Owner, after which it can be uninstalled normally.

## Data model
The hub is the source of truth for rules; the agent keeps a local copy of its own policy plus a queue of unsent events.
OutGate — new family.db (SQLite, beside rules.db in %LOCALAPPDATA%\OutboundWin\)

| Table | Key columns |
| --- | --- |
| family | id, parent_pin_hash, telegram_chat_id, email, smtp_settings, created_at |
| child | id, name, age_profile (under10 / 10-13 / teen), mode (full / lite), created_at |
| device | id, child_id, model, android_version, agent_version, device_key_pub, last_seen, status |
| app | device_id, package, label, category, content_rating, state (allowed / offline / blocked), first_seen |
| policy | child_id, version, json (full policy document), updated_at |
| schedule | id, child_id, name, days, start, end, allow_list (json) |
| limit | child_id, package (null = whole phone), minutes_per_day |
| usage_daily | device_id, date, package, foreground_seconds, launches |
| domain_daily | device_id, date, package, domain, count, blocked_count |
| event | id, device_id, ts, type, package, detail (json) |
| request | id, device_id, ts, type, package, minutes, reason, status, decided_at |
| command | id, device_id, ts, type, payload, status (queued / sent / acked) |

1. Retention: event 30 days, daily aggregates 365 days (configurable)
1. policy.json is the single document the agent receives; every change increments version
Agent — local store (Room / SQLite, encrypted)
1. Current policy JSON + version
1. Today's usage counters per app
1. Outbox of events and aggregates not yet acknowledged by the hub
1. Hub address, device key pair, hub public key
Event types: app_installed, app_removed, blocked_open, domain_blocked, limit_reached, schedule_started, vpn_interrupted, permission_revoked, request_created, heartbeat.

## Hub API and LAN sync protocol
The agent holds one WebSocket to the hub while on home Wi-Fi; everything else is REST on the laptop for the dashboard.
Discovery and transport
1. Hub advertises _outboundfamily._tcp via mDNS (Makaretu.Dns.Multicast); agent also stores the last known IP
1. HTTPS on port 47800 with a self-signed hub certificate; the agent pins the hub's public key from the pairing QR
1. Windows Firewall rule: inbound TCP 47800 on Private profile only
Pairing (one time per device)
1. Parent clicks Add child → hub creates a one-time token (valid 10 min) and shows a QR containing: hub IP, port, hub key fingerprint, token. In Full mode the QR is the Android provisioning QR with these values in PROVISIONING_ADMIN_EXTRAS_BUNDLE.
1. Agent generates an ECDSA P-256 key pair in the Android Keystore, calls POST /api/pair with token + public key + device info.
1. Hub stores the device and returns device_id + initial policy. Token is burned.
WebSocket wss://hub:47800/ws/agent (agent signs a challenge with its device key on connect)

| Direction | Message | Purpose |
| --- | --- | --- |
| agent → hub | hello {device_id, policy_version, agent_version} | Connect; hub replies with newer policy if any |
| hub → agent | policy {version, json} | Full policy replace |
| hub → agent | command {id, type, payload} | pause_internet, resume, extend_limit, release_device, refresh_apps |
| agent → hub | ack {command_id or policy_version} | Confirms applied |
| agent → hub | events {batch} | Outbox flush every 60 s or on reconnect |
| agent → hub | apps {list} | Installed apps with label and icon hash |
| agent → hub | live {package} | Foreground app every 5 s, only after live_on |
| hub → agent | live_on / live_off | Dashboard Live view opened/closed |
| agent → hub | heartbeat | Every 60 s |

Offline behaviour: commands queue in command with status queued and are sent on next hello; the agent keeps enforcing its last policy.
Inside OutGate (no REST needed)
1. WPF views call Outbound.Family services directly in-process (IFamilyService, IDeviceRegistry, IPolicyStore, IUsageStore)
1. The device switcher sets the data source for Overview, Activity, Rules, Review and Map: This PC uses the existing ETW pipeline; a phone uses flows reported by its agent
1. outboundctl gains family verbs over the existing named pipe: family devices, family report <child>, family pause <child>, family state <device> <package> <allowed|offline|blocked>
1. The existing MCP server exposes the same family queries, read-only by default; state changes go through OutGate's in-app approval as today

## Telegram bot
The bot is the parent's iPhone interface in v1: it runs inside the hub using long polling, so no router ports are opened.
Setup: parent creates a bot with @BotFather, pastes the token into the hub, then sends /start <6-digit code> shown on the laptop. The hub locks the bot to that chat ID; messages from any other chat are ignored.
Commands

| Command | Result |
| --- | --- |
| /report | Today's summary for every child |
| /report <name> | Today's summary for one child |
| /week | Last 7 days summary |
| /pause <name> | Pause Internet for that child |
| /resume <name> | Resume |
| /addtime <name> <minutes> | Extend today's whole-phone limit |
| /status | Each child: online/offline, current app, time left |

Alerts pushed to the parent
1. New app installed → buttons Allow / Offline / Block
1. Child request → buttons Approve / Deny
1. Tamper: agent stopped reporting, VPN interrupted, permission revoked, phone reset
1. Limit reached and bedtime started (optional, off by default)
All alerts are queued while the laptop is off and sent when it is back on. Message text leaves the home through Telegram's servers; the onboarding screen says so.
Weekly email: HTML summary every Sunday 20:00 via the parent's SMTP (Gmail or Outlook app password). Sent from the hub; skipped if the laptop is off and sent on next start.

## Non-functional requirements
Privacy and tamper resistance come first; battery and speed must be good enough that families keep it installed.
Privacy
1. All activity data stays on the laptop; no developer server, no analytics SDKs
1. Agent VPN is local only: traffic is filtered on the phone and sent straight to the internet, never tunnelled to a server
1. Child app shows exactly what is collected (F6); persistent notification always visible
1. Data export and Delete all data buttons on the hub
Security
1. Parent PIN (6+ digits, hashed with Argon2) required to open the dashboard and release devices
1. Agent ↔ hub: TLS with pinned hub key + per-device key signature
1. Only the agent WebSocket listens on the LAN; outboundctl stays on the local named pipe
1. SQLite DB encrypted at rest (SQLCipher) with a key in Windows DPAPI
1. Telegram bot accepts only the paired chat ID
Performance and battery
1. VPN packet path adds under 5 ms median latency
1. Agent battery use under 5% per day; no wake locks except the foreground service; event uploads batched every 60 s
1. Family module adds under 1% idle CPU and under 100 MB RAM to OutGate; existing ETW capture performance unchanged
Reliability
1. Agent enforces rules with no hub contact for unlimited time
1. Outbox holds at least 7 days of events if the hub is unreachable
1. OutGate tray process auto-starts with Windows and keeps the hub running with the window closed; a separate Windows Service for the hub comes after v1
Compliance
1. Google Play: complete the VpnService declaration (permitted category: parental control); in-app prominent disclosure with tap-to-accept before the VPN starts; Accessibility declaration for Lite mode
1. Full mode provisioning APK is also offered as a direct download (Gumroad / website) for families who prefer it
1. Privacy policy published on the product website

## Tech stack and repo layout
The hub is a new .NET 8 library inside the existing OutGate solution; the phone agent is a new Kotlin project in the same repo. Existing OutGate projects change only at the integration points listed in Build phases.

| Component | Stack |
| --- | --- |
| Hub: Outbound.Family | .NET 8 class library; ASP.NET Core Kestrel minimal API + WebSockets hosted in the OutGate tray process; Microsoft.Data.Sqlite with SQLitePCLRaw SQLCipher bundle; Makaretu.Dns.Multicast (mDNS); QRCoder; Telegram.Bot; MailKit; ECDSA P-256 via System.Security.Cryptography |
| Hub UI | Existing WPF + Wpf.Ui views; new Family page (children, Add child QR, schedules, limits, requests) and a device switcher in the main window |
| Hub tests | Outbound.Family.Tests (same test framework as Outbound.Tests) |
| Child agent | Kotlin, minSdk 29, Jetpack Compose, VpnService, DevicePolicyManager, UsageStatsManager, Room, OkHttp WebSocket, kotlinx.serialization, Android Keystore |
| Shared protocol | JSON message schemas + example messages in protocol\; C# records and Kotlin data classes match them field for field |
| Build | Hub: G:\tools\dotnet\dotnet build and dotnet test. Agent: gradlew assembleDebug (Android SDK + JDK 17), install with adb install |

Repo layout (new folders only)
G:\OutboundWin\
  ...existing OutGate projects...
  Outbound.Family\              # hub library
    Pairing\                    # tokens, QR, key pinning
    Sync\                       # Kestrel host, agent WebSocket, outbox ingest
    Policy\                     # policy model, versioning, push
    Storage\                    # family.db, repositories
    Telegram\                   # bot, commands, alerts
    Reports\                    # daily/weekly summaries, email
  Outbound.Family.Tests\
  android\agent\                 # Kotlin agent (Gradle)
    app\src\main\java\...\vpn\       # VpnService, packet path, DNS filter
    app\src\main\java\...\policy\    # enforcement, limits, schedules
    app\src\main\java\...\admin\     # Device Owner, restrictions
    app\src\main\java\...\sync\      # WebSocket client, outbox
    app\src\main\java\...\ui\        # child screens
  protocol\                      # message schemas + examples
  docs\PRD.md                    # this document

## Build phases
Each task is small enough for one agent session and ends with a check you can run. Do them in order; do not start a phase until the previous phase's checks pass.

### Phase 0 — Prepare (no feature code)
1. 0.1 Map OutGate. Read the solution and write docs\outgate-map.md: each project and its role, the flow/connection model class, the rules engine entry points, the Review queue, the view models behind Overview / Activity / Rules / Review / Map, DI and startup, tray flyout, Settings. Done: every item has a class name and file path.
1. 0.2 Baseline. Create git branch family. Run G:\tools\dotnet\dotnet test. Done: all 129 existing tests pass; result saved in docs\baseline.md.
1. 0.3 Android toolchain. Install Android Studio (SDK + platform-tools) and JDK 17; connect the spare test phone with USB debugging. Done: adb devices lists the phone.
1. 0.4 Protocol files. Write protocol\policy.schema.json, protocol\messages.md and one example JSON per message from the sync table above. Done: examples validate against the schema.

### Phase 1 — Agent firewall proof of concept
1. 1.1 Project. New Gradle project android\agent, package com.outgate.family.agent, minSdk 29, one Compose screen. Done: gradlew assembleDebug builds and the app installs.
1. 1.2 Offline only by blackhole. VpnService that includes only the Offline-only apps (addAllowedApplication), routes 0.0.0.0/0 and ::/0, reads the tun and drops every packet. Hard-code two test apps. Done: those apps show no internet; every other app works normally.
1. 1.3 Lite block (Accessibility + UID drop). No Device Owner. App inventory (launchable apps + uid via queryIntentActivities + `<queries>`); hardcoded local test policy (one app Blocked e.g. YouTube); Accessibility service: TYPE_WINDOW_STATE_CHANGED → blocked package in foreground → GLOBAL_ACTION_HOME; VPN relay: getConnectionOwnerUid cached per 5-tuple on new flows → blocked UID flows dropped (TCP RST, UDP drop). "Pause all enforcement" toggle in agent UI stops both. (setPackagesSuspended was re-scoped here and moved to a later Full-mode task: it needs a Device Owner, i.e. a factory-reset spare phone with no accounts, via adb shell dpm set-device-owner com.outgate.family.agent/.admin.AdminReceiver.) Done: opening the test app bounces to home and its traffic is dropped in the VPN while every other app works.
1. 1.4 Full packet path (hardest task). Route all apps through the VPN and forward allowed traffic with a userspace TCP/UDP stack, mapping each connection to its app with getConnectionOwnerUid. Evaluate hev-socks5-tunnel (MIT) with an in-app SOCKS5 relay on protected sockets before writing any custom TCP code. Offline-only apps are dropped; allowed apps pass. Done: browsing, YouTube and WhatsApp work normally for 24 h; Offline apps have zero successful connections; added latency under 5 ms median.
1. 1.5 DNS filter. All DNS goes to the agent's virtual DNS address; answer blocked domains with 0.0.0.0, apply SafeSearch rewrites, block DoH/DoT hosts and UDP 443. Done: a listed adult domain fails, YouTube shows Restricted Mode.
1. 1.6 Flow log. Record per connection: package, host (DNS or SNI), IP, port, bytes, start/end, in the same fields as OutGate's flow model from 0.1. Done: a local debug screen lists live flows per app.

### Phase 2 — Agent policy engine
1. 2.1 Policy model. Kotlin data classes matching protocol\policy.schema.json; load from a local JSON file. Done: unit tests parse every example.
1. 2.2 Enforcement. Apply app states, daily limits (UsageStatsManager), schedules, Pause Internet from the policy. Done: F2 and F3 criteria pass with the laptop off.
1. 2.3 App watcher. New installs default to Blocked and create an app_installed event. Done: installing an app blocks it and logs the event.
1. 2.4 Child UI. Remaining time, current rules, "What my parents can see", Request button. Done: screens match F6.
1. 2.5 Outbox. Room tables for events and daily aggregates, kept 7 days. Done: events survive a reboot.

### Phase 3 — OutGate Family module
1. 3.1 Library + storage. Create Outbound.Family and Outbound.Family.Tests; family.db with the tables in Data model. Done: repository tests pass; the 129 existing tests still pass.
1. 3.2 Sync host. Kestrel on port 47800 inside the tray process, agent WebSocket, mDNS advert, firewall rule on the Private profile only (reuse OutGate's firewall writer). Done: a test client completes hello and receives a policy.
1. 3.3 Pairing. Add child page shows the QR; agent pairs, keys pinned, token burned. Done: phone appears in family.db.
1. 3.4 Device switcher. Add a data-source abstraction so Overview, Activity and Map read either the ETW pipeline (This PC) or a phone's reported flows. Done: selecting the phone shows its flows on Activity and Map; This PC behaves exactly as before.
1. 3.5 Phone rules. In Rules and Review, phone apps get Allowed / Offline only / Blocked; Review queue lists new phone apps. Changes bump the policy version and push. Done: a state change applies on the phone in under 5 s.
1. 3.6 Family page. Children, schedules, limits, requests, Release device (parent PIN). Done: all editable from the UI and persisted.
1. 3.7 Settings toggle. Family mode off by default; when off, no port is opened and the UI is unchanged. Done: verified with Family mode off.

### Phase 4 — Telegram and reports
1. 4.1 Bot pairing with the 6-digit code and chat ID lock.
1. 4.2 Commands from the Telegram section, calling the same services as the UI.
1. 4.3 Alerts with inline buttons for new apps and requests; queued while OutGate is closed.
1. 4.4 Weekly email via MailKit. Done for the phase: F4, F5 and F6 criteria pass end to end.

### Phase 5 — Hardening
1. 5.1 QR provisioning for Device Owner from the Add child page.
1. 5.2 Full mode restrictions and the FRP policy from Tamper protection.
1. 5.3 Lite mode (Device Admin + Accessibility) with tamper alerts.
1. 5.4 SQLCipher for family.db with the key in DPAPI; agent store encrypted.
1. 5.5 Release build, Play Store disclosure screen, installer update. Done for the phase: a tester cannot remove or bypass the agent in Full mode over one week.

### Phase 6 — Final review
A full code review and polish pass of the whole branch: protocol consistency between C# and Kotlin, security of pairing and sync, battery use, UI finish, and test coverage. Done: review findings fixed and all tests pass.

## Instructions for the build agent
These rules apply to every session on this project.
Working rules
1. Work only on branch family in G:\OutboundWin. Commit after every task that passes its check, message family: <task id> <short title>.
1. One task per session. Start by reading docs\PRD.md, docs\outgate-map.md and docs\progress.md.
1. Plan first: list the files you will create or change and wait for approval before writing code.
1. Never change existing OutGate behaviour. Touch existing projects only at integration points (startup/DI, main window navigation, the view-model data source, Settings, tray). List every existing file you changed in the commit message.
1. After each change run G:\tools\dotnet\dotnet build and G:\tools\dotnet\dotnet test; for the agent run gradlew assembleDebug and the agent's unit tests. A task is not done while anything fails.
1. Do not add features outside this PRD. If something is unclear, write the question in docs\questions.md and stop.
1. Keep files small (under ~400 lines); one class per file.
1. Update docs\progress.md at the end of each task: task id, status, files changed, how it was tested, known issues.
1. Never put secrets (Telegram token, SMTP password, keys) in the repo; store them in DPAPI-protected settings.
Session prompt to start a task
Read docs\PRD.md, docs\outgate-map.md and docs\progress.md.
We are on task <id> "<title>" from Build phases.
Follow "Instructions for the build agent".
1) Show your plan: files to create/change and how you will test.
2) Wait for my OK.
3) Implement, build, test, update progress.md, commit.
Handoff for the final review (Phase 6)
1. docs\progress.md complete for every task
1. docs\questions.md with anything still open
1. List of known shortcuts or TODOs with file paths
1. All tests green on the family branch

## Risks and open questions
The biggest risks are technical (VPN packet handling, OEM battery killers) and store approval.
Risks

| Risk | Impact | Mitigation |
| --- | --- | --- |
| Userspace VPN packet handling is complex (TCP, IPv6, QUIC) | Apps break or leak traffic | Phase 1 first; use a proven tun2socks library; block QUIC (UDP 443) to force TCP |
| OEM battery savers (Samsung, Xiaomi, Oppo) kill the agent in Lite mode | Rules stop applying | Device Owner exempts itself; Lite mode onboarding guides battery whitelisting |
| Google Play rejects the VpnService or Accessibility declaration | No store listing | Direct APK download as fallback; clear in-app disclosure |
| Apps share CDNs, so domain lists per app are noisy | Confusing reports | Show top domains only; group by known services |
| Laptop often off | Late alerts and reports | Rules enforced on phone; alerts queued; optional "don't sleep on AC" |
| Factory reset from recovery mode | Agent removed | FRP requires parent's Google account; reset alert |

Open questions
1. ☐ Final product name: OutGate Family, or a separate brand for the phone agent?
1. ☐ Pricing: one-time licence via Gumroad, or yearly?
1. ☐ Which Android versions and brands to test first (the children's actual phones)?
1. ☐ Should new apps default to Blocked for all ages, or Allowed for teens?
1. ☐ Arabic UI in v1 or later?