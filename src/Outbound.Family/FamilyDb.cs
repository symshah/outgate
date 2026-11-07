using System.Reflection;
using System.Security.Cryptography;
using System.Text;
using Microsoft.Data.Sqlite;

namespace Outbound.Family;

/// <summary>
/// OutGate Family hub database (Phase 3.1). Raw Microsoft.Data.Sqlite, mirroring the existing
/// Outbound.Core store style (Claude consult #6 approved the raw approach over EF).
///
/// Conventions:
///  - instants are UTC unix-millis INTEGERs; calendar days are TEXT 'YYYY-MM-DD' in the
///    device's LOCAL timezone (stored on the device row).
///  - `PRAGMA user_version` drives ordered migrations from embedded resources, applied in one
///    transaction (foreign_keys ON per connection; WAL once; busy_timeout 5000).
///  - policy_snapshot is append-only; the normalized schedule/limit/app tables are the
///    editable model the parent UI writes, and "publish" compiles them into a new snapshot.
///  - events dedup on (device_id, agent_event_id); requests and commands are separate tables.
///  - Secrets (device_key_pub, smtp) are DPAPI-encrypted at rest (see Secrets helper).
/// </summary>
public sealed class FamilyDb : IDisposable
{
    private readonly SqliteConnection _c;
    private readonly object _gate = new();

    /// <summary>Open (creating if needed) and migrate family.db.</summary>
    public FamilyDb(string dbPath)
    {
        var dir = Path.GetDirectoryName(Path.GetFullPath(dbPath));
        if (!string.IsNullOrEmpty(dir)) Directory.CreateDirectory(dir);
        _c = new SqliteConnection($"Data Source={dbPath}");
        _c.Open();
        using (var cmd = _c.CreateCommand())
        {
            cmd.CommandText = "PRAGMA journal_mode=WAL; PRAGMA busy_timeout=5000; PRAGMA foreign_keys=ON;";
            cmd.ExecuteNonQuery();
        }
        Migrate();
        Events = new EventRepository(this);
        Devices = new DeviceRepository(this);
        Policies = new PolicyRepository(this);
        Requests = new RequestRepository(this);
        Commands = new CommandRepository(this);
        Usage = new UsageRepository(this);
    }

    /// <summary>Ordered migration scripts from embedded resources (001_init.sql, ...).</summary>
    private static readonly string[] MigrationScripts = typeof(FamilyDb).Assembly
        .GetManifestResourceNames()
        .Where(n => n.EndsWith(".sql", StringComparison.OrdinalIgnoreCase))
        .OrderBy(n => n, StringComparer.Ordinal)
        .ToArray();

    private void Migrate()
    {
        foreach (var name in MigrationScripts)
        {
            // resource name: Outbound.Family.Migrations.001_init.sql -> "001"
            var tail = name[(name.LastIndexOf('.', name.Length - 5) + 1)..];
            var version = int.Parse(tail.Split('_')[0], System.Globalization.CultureInfo.InvariantCulture);
            if (version <= CurrentVersion()) continue;
            using var tx = _c.BeginTransaction();
            var script = ReadResource(name);
            using (var cmd = _c.CreateCommand())
            {
                cmd.Transaction = tx;
                cmd.CommandText = script;
                cmd.ExecuteNonQuery();
            }
            using (var cmd = _c.CreateCommand())
            {
                cmd.Transaction = tx;
                cmd.CommandText = "PRAGMA user_version = " + version;
                cmd.ExecuteNonQuery();
            }
            tx.Commit();
        }
    }

    private int CurrentVersion()
    {
        using var cmd = _c.CreateCommand();
        cmd.CommandText = "PRAGMA user_version;";
        return Convert.ToInt32(cmd.ExecuteScalar());
    }

    private static string ReadResource(string name)
    {
        using var s = typeof(FamilyDb).Assembly.GetManifestResourceStream(name)!;
        using var r = new StreamReader(s);
        return r.ReadToEnd();
    }

    // -- repositories -------------------------------------------------------

    public EventRepository Events { get; }
    public DeviceRepository Devices { get; }
    public PolicyRepository Policies { get; }
    public RequestRepository Requests { get; }
    public CommandRepository Commands { get; }
    public UsageRepository Usage { get; }

    internal SqliteConnection Connection => _c;
    internal object Gate => _gate;

    public void Dispose() => _c.Dispose();
}

/// <summary>DPAPI-protection for secrets at rest (device keys, smtp). Null bytes => not encrypted.</summary>
public static class Secrets
{
    public static string Protect(string plain)
    {
        if (string.IsNullOrEmpty(plain)) return plain;
        var bytes = System.Security.Cryptography.ProtectedData.Protect(
            Encoding.UTF8.GetBytes(plain),
            optionalEntropy: Encoding.UTF8.GetBytes("outgate-family"),
            DataProtectionScope.CurrentUser);
        return "DPAPI:" + Convert.ToBase64String(bytes);
    }

    public static string Unprotect(string stored)
    {
        if (string.IsNullOrEmpty(stored)) return stored;
        if (!stored.StartsWith("DPAPI:", StringComparison.Ordinal)) return stored;
        var bytes = Convert.FromBase64String(stored["DPAPI:".Length..]);
        return Encoding.UTF8.GetString(System.Security.Cryptography.ProtectedData.Unprotect(
            bytes, Encoding.UTF8.GetBytes("outgate-family"), DataProtectionScope.CurrentUser));
    }
}
