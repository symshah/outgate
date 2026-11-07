using System.Diagnostics;

namespace Outbound.Family;

/// <summary>
/// Windows Firewall rule for the family sync host (3.2). The hub listens on TCP 47800; child
/// devices on other PCs can only reach it if the firewall allows inbound connections.
///
/// Deliberately narrow:
///   - inbound only, TCP 47800 only (the discovery beacon, UDP 47801, needs no inbound rule —
///     the child *sends* to the hub, and the hub's reply is an outbound response)
///   - <c>profile=private</c> only — a Public network (café, airport) must not expose the hub
///
/// Implemented with <c>netsh advfirewall</c> (no extra dependency, no admin-only API surface).
/// Requires elevation: the app runs elevated for its core firewall role, so this is expected.
/// Every method returns a bool and logs via <see cref="HubLog"/> — none of them throw.
/// </summary>
public static class FamilyFirewall
{
    /// <summary>Rule name shown in Windows Defender Firewall with Advanced Security.</summary>
    public const string RuleName = "OutGate Family Hub";
    /// <summary>The hub's inbound port.</summary>
    public const int SyncPort = FamilySyncHost.DefaultPort;

    /// <summary>The exact netsh command that creates the rule (exposed for tests).</summary>
    public static string BuildAddCommand() =>
        $"netsh advfirewall firewall add rule name=\"{RuleName}\" dir=in action=allow protocol=TCP localport={SyncPort} profile=private";

    /// <summary>True when the rule already exists (case-insensitive netsh match on the rule name).</summary>
    public static bool RuleExists()
    {
        var (ok, output) = RunNetsh($"advfirewall firewall show rule name=\"{RuleName}\"");
        // netsh prints "No rules match the specified criteria." (or the elevation error) when absent.
        return ok && output.Contains(RuleName, StringComparison.OrdinalIgnoreCase);
    }

    /// <summary>
    /// Ensures the inbound rule exists. Idempotent: skips the add when the rule is already there.
    /// Returns true when the rule is present afterwards (existing or just created).
    /// </summary>
    public static bool EnsureInboundRule()
    {
        if (RuleExists())
        {
            HubLog.Write($"firewall: rule \"{RuleName}\" already present");
            return true;
        }

        var (ok, output) = RunNetsh(BuildAddCommand());
        if (!ok)
        {
            HubLog.Write($"firewall: failed to add rule \"{RuleName}\" (needs admin?): {FirstLine(output)}");
            return false;
        }
        HubLog.Write($"firewall: added inbound rule \"{RuleName}\" (TCP {SyncPort}, private profile)");
        return true;
    }

    /// <summary>Removes the rule (used by tests and a future "disable family" path). Idempotent.</summary>
    public static bool RemoveRule()
    {
        if (!RuleExists())
        {
            HubLog.Write($"firewall: rule \"{RuleName}\" not present — nothing to remove");
            return true;
        }
        var (ok, output) = RunNetsh($"advfirewall firewall delete rule name=\"{RuleName}\"");
        if (!ok)
        {
            HubLog.Write($"firewall: failed to delete rule \"{RuleName}\": {FirstLine(output)}");
            return false;
        }
        HubLog.Write($"firewall: removed rule \"{RuleName}\"");
        return true;
    }

    private static (bool ok, string output) RunNetsh(string args)
    {
        try
        {
            var psi = new ProcessStartInfo("netsh", args)
            {
                UseShellExecute = false,
                RedirectStandardOutput = true,
                RedirectStandardError = true,
                CreateNoWindow = true,
            };
            using var p = Process.Start(psi);
            if (p is null) return (false, "netsh did not start");
            string stdout = p.StandardOutput.ReadToEnd();
            string stderr = p.StandardError.ReadToEnd();
            p.WaitForExit(15000);
            return (p.ExitCode == 0, stdout + stderr);
        }
        catch (Exception ex)
        {
            return (false, ex.Message);
        }
    }

    private static string FirstLine(string s)
    {
        var line = s.Split('\n').FirstOrDefault(l => !string.IsNullOrWhiteSpace(l));
        return string.IsNullOrWhiteSpace(line) ? "(no output)" : line.Trim();
    }
}
