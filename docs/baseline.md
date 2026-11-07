# Test Baseline (task 0.2)

- Date: 2026-11-07
- Branch: `family` (created from `ui/modern-indigo-style` @ `008a0f2`)
- Command: `DOTNET_ROLL_FORWARD=LatestMajor G:\tools\dotnet\dotnet test tests\Outbound.Tests\Outbound.Tests.csproj`
- Result: **Passed! — Failed: 0, Passed: 129, Skipped: 0, Total: 129, Duration: 4 s**
- Notes: warnings only (CA1416 windows-only counters in ProcessNetCounters, xUnit analyzer style nits in Phase2PolicyTests). No new warnings introduced by this task.

This is the reference: after every task, `dotnet test` must show 129+ passing with 0 failures.
