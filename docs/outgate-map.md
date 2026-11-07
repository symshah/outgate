# OutGate Codebase Map (task 0.1)

Generated: 2026-11-07 · Branch: `family` · Repo: `G:\OutboundWin`

Solution `Outbound.sln` — 5 projects. .NET 8 SDK at `G:\tools\dotnet`.

## Projects and roles

| Project | Target | Role |
| --- | --- | --- |
| `src/Outbound.App` | net8.0-windows | WPF UI (Wpf.Ui 4.0.0) + tray + named-pipe server. All view state lives in code-behind. |
| `src/Outbound.Core` | net8.0 | Pure logic: ETW engine, rules, policy, stores, identity, enforcement. No WPF references — this is where testable logic goes. |
| `src/outboundctl` | CLI | Named-pipe client + direct-DB read commands. |
| `src/outbound-mcp` | CLI | MCP server exposing read-only tools; launched via `outboundctl mcp`. |
| `tests/Outbound.Tests` | net8.0 | 129 tests; references ONLY Outbound.Core (so pure logic must live in Core). |

## Flow / connection model (the data source Family must abstract)

| Item | Location |
| --- | --- |
| `FlowKey(int Pid, Protocol, string RemoteIp, ushort RemotePort)` — record struct | `src/Outbound.Core/Engine/FlowStats.cs:7` |
| `FlowStats` — per-flow bytes, endpoints, start/end | `src/Outbound.Core/Engine/FlowStats.cs:10` |
| `FlowRow` — IP Helper snapshot row (fallback source) | `src/Outbound.Core/Network/NetworkTable.cs:7` |
| `FlowContext` — decision input (app, dest, port, proto) | `src/Outbound.Core/Rules/Rule.cs:161` |
| `OutboundEngine` — pipeline owner; `ConcurrentDictionary<FlowKey, FlowStats> _flows`; events `FlowStarted`, `DnsResolved`; `Source` = "etw"/fallback; 5 s reconciler | `src/Outbound.Core/Engine/OutboundEngine.cs:17` |
| `EtwNetworkCollector` — kernel TCP/IP + DNS-Client 3008 (elevated) | `src/Outbound.Core/Etw/EtwNetworkCollector.cs` |
| `NetworkWatcher` / `NetworkTable` — IP Helper fallback snapshot | `src/Outbound.Core/Network/` |
| `DnsMap` — pid → hostname back-fill | `src/Outbound.Core/Pipeline/DnsMap.cs` |
| `FlowMonitor` — flow activity watcher | `src/Outbound.Core/Monitoring/FlowMonitor.cs` |
| `TrafficStore` — SQLite traffic history | `src/Outbound.Core/Store/TrafficStore.cs` |
| `AppResolver` — exe path → app identity (`AppKey` = `exe:<lowercased path>`); `NoteProcess` | `src/Outbound.Core/Identity/AppResolver.cs` |

## Rules engine entry points

| Item | Location |
| --- | --- |
| `Rule` — app matcher × destination × port × proto → action + lifetime; enums `RuleAction`, `LifetimeKind`, `DestKind`, `ProtoSpec`; `RuleSources` | `src/Outbound.Core/Rules/Rule.cs:22` |
| `RuleStore` — SQLite CRUD for rules (rules.db) | `src/Outbound.Core/Store/RuleStore.cs` |
| `PolicyEngine.Decide(FlowContext)` → `Decision(Allow, Reason, Rule, Prompt, Review, ReviewNote)`; `Mode` Learn/Ask/Strict; `PolicySettings`; `Decisions` factory | `src/Outbound.Core/Policy/PolicyEngine.cs:50` |
| `EnforcementPlanner` — plans firewall changes from decisions | `src/Outbound.Core/Policy/EnforcementPlanner.cs` |
| `FirewallEnforcer` — applies Windows firewall rules (DRY-RUN in dev; `EnforceDeny=false`) | `src/Outbound.Core/Enforcement/FirewallEnforcer.cs` |
| `PolicyService` — facade over engine + settings, owned by MainWindow | `src/Outbound.Core/Policy/PolicyService.cs` |
| `AppTrustStore` + `Signer` — binary hash trust ("binary changed" review) | `src/Outbound.Core/Policy/AppTrustStore.cs`, `src/Outbound.Core/Identity/Signer.cs` |
| `ProfileService`, `BlocklistService`, `DataLimitService`, `PromptManager`, `ToastService` | `src/Outbound.Core/Policy/` |

## Review queue

| Item | Location |
| --- | --- |
| `ReviewStore` — SQLite `review` table in rules.db; `ReviewItem` record; `ReviewAction` Pending/Allowed/Blocked/Dismissed/Learned; `Add(...)` | `src/Outbound.Core/Policy/ReviewStore.cs:11` |
| UI: `RefreshReview()` in MainWindow; `ReviewRowVm` | `src/Outbound.App/MainWindow.xaml.cs:1365` |
| CLI: `outboundctl review` | `src/outboundctl/Program.cs:48` |

## Views and view models (Overview / Activity / Rules / Review / Map / Settings)

Single-window app — no separate page classes; six page `Grid`s toggled by `ShowPage(string)`.

| Item | Location |
| --- | --- |
| `MainWindow : FluentWindow` — nav rail (ListBox `NavList`, items tagged with page names), `ShowPage()` | `src/Outbound.App/MainWindow.xaml.cs:22`, `:271` |
| Pages: `PageOverview`, `PageActivity`, `PageRules`, `PageReview`, `PageMap`, `PageSettings` | `MainWindow.xaml.cs:274-279` |
| `Render()` — 1 s `DispatcherTimer` render loop; `RenderOverview()` | `MainWindow.xaml.cs:330`, `:868` |
| `UpdateInspector()` (Activity), `RefreshReview()` (Review), `ShowMapPage()` (Map) | `MainWindow.xaml.cs:287-292` |
| View models (defined at bottom of MainWindow.xaml.cs): `AppGroupVm` :1298, `DestRowVm` :1331, `ReviewRowVm` :1365, `RuleRowVm` :1376 | `src/Outbound.App/MainWindow.xaml.cs` |
| Map: WebView2 + Leaflet 1.9.4 over bundled imagery (`web/map.html`, `web/map.js`, `assets/cities.json`) | `src/Outbound.App/web/` |
| **Device-switcher integration point (task 3.4):** the render loop reads from `_engine`/`_policy` directly; a data-source abstraction must wrap the flow/usage reads so a phone's reported flows can feed the same pages. | — |

## DI and startup (no DI container — manual wiring)

| Item | Location |
| --- | --- |
| `App.OnStartup` — single-instance mutex `Local\OutboundWin.SingleInstance` (second instance `Environment.Exit(0)`), `TaskbarIcon` (H.NotifyIcon), `StartupMode` | `src/Outbound.App/App.xaml.cs:63` |
| `MainWindow` constructor — the "DI" site: `dbPath` → `RuleStore`, `OutboundEngine`, `PolicyService`, `IpcServer(this)`; 1 s refresh timer | `src/Outbound.App/MainWindow.xaml.cs:54-114` |
| DB path: `%LOCALAPPDATA%\OutboundWin\rules.db` (env override `OUTBOUND_RULES`) | `MainWindow.xaml.cs:54`, `outboundctl/Program.cs:17` |
| **Family integration points:** new `family.db` beside rules.db; Family services (`IFamilyService`, `IDeviceRegistry`, `IPolicyStore`, `IUsageStore`) instantiated in the MainWindow constructor; Family mode toggle in Settings; new Family page + nav item; tray flyout content. | — |

## Tray flyout

| Item | Location |
| --- | --- |
| `App.Tray` — `TaskbarIcon`, created in `OnStartup` | `src/Outbound.App/App.xaml.cs:14` |
| `TrayFlyout` — flyout panel inside tray popup; content driven by MainWindow | `src/Outbound.App/TrayFlyout.xaml.cs` |
| `CompactWindow` — compact always-on-top window (pinnable) | `src/Outbound.App/CompactWindow.xaml.cs` |

## Settings

| Item | Location |
| --- | --- |
| `AppSettingsFile` — `%LOCALAPPDATA%\OutboundWin\settings.json`, shared key-value JSON doc; ALWAYS merge via `Update(o => …)`, never rewrite wholesale (theme, policy, map location coexist) | `src/Outbound.App/App.xaml.cs:190` |
| `AppLocation` — map origin city (default Abu Dhabi) | `src/Outbound.App/App.xaml.cs:221` |
| Page loaders: `LoadProfilesUi()`, `LoadBlocklistsUi()`, `LoadLimitsUi()` | `MainWindow.xaml.cs:291` |

## IPC surface (named pipe "OutboundWin", flat JSON args)

| Item | Location |
| --- | --- |
| `IpcServer` — pipe server in the app; command switch | `src/Outbound.App/IpcServer.cs:125` |
| `outboundctl` verbs: `status, mode, rules, profiles, blocklists, limits, explain, export, ui, diag, mcp, flows, stats, watch, signer, enforce, review` | `src/outboundctl/Program.cs:30-48` |
| MCP tools (read-only by default; state changes go through in-app approval): `list_flows, explain_flow, list_rules, propose_rule` | `src/outbound-mcp/Program.cs:134-152` |
| **Family verbs (PRD):** `family devices`, `family report <child>`, `family pause <child>`, `family state <device> <package> <state>` over the same pipe. | — |

## Build and test

```
G:\tools\dotnet\dotnet build Outbound.sln
DOTNET_ROLL_FORWARD=LatestMajor G:\tools\dotnet\dotnet test tests\Outbound.Tests\Outbound.Tests.csproj
```

- Kill a running dev `Outbound.exe` before building (locks its own bin): `taskkill /F /IM Outbound.exe`.
- Enforcement stays DRY-RUN (SPEC §0.5): no firewall default change, no drivers, no reboot.
