using System.Security.Cryptography;
using System.Text;
using Microsoft.Data.Sqlite;

namespace Outbound.Family;

public sealed record ChildRow(long Id, string Name, string AgeProfile, string Mode, long CreatedAt);

public sealed record PolicySnapshotRow(long Version, long ChildId, string Json, string Sha256, long CreatedAt);

public sealed class PolicyRepository
{
    private readonly FamilyDb _db;
    internal PolicyRepository(FamilyDb db) => _db = db;

    // -- children ----------------------------------------------------------

    public long AddChild(string name, string ageProfile, string mode = "lite")
    {
        lock (_db.Gate)
        {
            using var cmd = _db.Connection.CreateCommand();
            cmd.CommandText = "INSERT INTO child(name,age_profile,mode,created_at) VALUES($n,$a,$m,$t) RETURNING id;";
            cmd.Parameters.AddWithValue("$n", name);
            cmd.Parameters.AddWithValue("$a", ageProfile);
            cmd.Parameters.AddWithValue("$m", mode);
            cmd.Parameters.AddWithValue("$t", DateTimeOffset.UtcNow.ToUnixTimeMilliseconds());
            return Convert.ToInt64(cmd.ExecuteScalar());
        }
    }

    public ChildRow? GetChild(long id)
    {
        lock (_db.Gate)
        {
            using var cmd = _db.Connection.CreateCommand();
            cmd.CommandText = "SELECT id,name,age_profile,mode,created_at FROM child WHERE id=$id;";
            cmd.Parameters.AddWithValue("$id", id);
            using var r = cmd.ExecuteReader();
            return r.Read() ? new(r.GetInt64(0), r.GetString(1), r.GetString(2), r.GetString(3), r.GetInt64(4)) : null;
        }
    }

    public List<ChildRow> ListChildren()
    {
        lock (_db.Gate)
        {
            using var cmd = _db.Connection.CreateCommand();
            cmd.CommandText = "SELECT id,name,age_profile,mode,created_at FROM child ORDER BY id;";
            using var r = cmd.ExecuteReader();
            var l = new List<ChildRow>();
            while (r.Read()) l.Add(new(r.GetInt64(0), r.GetString(1), r.GetString(2), r.GetString(3), r.GetInt64(4)));
            return l;
        }
    }

    // -- app states (editable model) ---------------------------------------

    public void UpsertAppState(long deviceId, string package, string state, string? label = null)
    {
        lock (_db.Gate)
        {
            using var cmd = _db.Connection.CreateCommand();
            cmd.CommandText = """
                INSERT INTO app(device_id,package,state,label,first_seen) VALUES($d,$p,$s,$l,$t)
                ON CONFLICT(device_id,package) DO UPDATE SET state=$s, label=COALESCE($l,label);
                """;
            cmd.Parameters.AddWithValue("$d", deviceId);
            cmd.Parameters.AddWithValue("$p", package);
            cmd.Parameters.AddWithValue("$s", state);
            cmd.Parameters.AddWithValue("$l", (object?)label ?? DBNull.Value);
            cmd.Parameters.AddWithValue("$t", DateTimeOffset.UtcNow.ToUnixTimeMilliseconds());
            cmd.ExecuteNonQuery();
        }
    }

    public string? GetAppState(long deviceId, string package)
    {
        lock (_db.Gate)
        {
            using var cmd = _db.Connection.CreateCommand();
            cmd.CommandText = "SELECT state FROM app WHERE device_id=$d AND package=$p;";
            cmd.Parameters.AddWithValue("$d", deviceId);
            cmd.Parameters.AddWithValue("$p", package);
            return cmd.ExecuteScalar() as string;
        }
    }

    public List<(string Package, string State)> ListAppStates(long deviceId)
    {
        lock (_db.Gate)
        {
            using var cmd = _db.Connection.CreateCommand();
            cmd.CommandText = "SELECT package,state FROM app WHERE device_id=$d ORDER BY package;";
            cmd.Parameters.AddWithValue("$d", deviceId);
            using var r = cmd.ExecuteReader();
            var l = new List<(string, string)>();
            while (r.Read()) l.Add((r.GetString(0), r.GetString(1)));
            return l;
        }
    }

    // -- policy snapshots (append-only, immutable) --------------------------

    /// <summary>Append a compiled policy document. version is global AUTOINCREMENT.</summary>
    public PolicySnapshotRow Publish(long childId, string jsonDocument)
    {
        lock (_db.Gate)
        {
            using var cmd = _db.Connection.CreateCommand();
            cmd.CommandText = """
                INSERT INTO policy_snapshot(child_id,json,sha256,created_at) VALUES($c,$j,$h,$t) RETURNING version,child_id,json,sha256,created_at;
                """;
            cmd.Parameters.AddWithValue("$c", childId);
            cmd.Parameters.AddWithValue("$j", jsonDocument);
            cmd.Parameters.AddWithValue("$h", Sha256(jsonDocument));
            cmd.Parameters.AddWithValue("$t", DateTimeOffset.UtcNow.ToUnixTimeMilliseconds());
            using var r = cmd.ExecuteReader();
            r.Read();
            return new(r.GetInt64(0), r.GetInt64(1), r.GetString(2), r.GetString(3), r.GetInt64(4));
        }
    }

    public PolicySnapshotRow? LatestSnapshot(long childId)
    {
        lock (_db.Gate)
        {
            using var cmd = _db.Connection.CreateCommand();
            cmd.CommandText = "SELECT version,child_id,json,sha256,created_at FROM policy_snapshot WHERE child_id=$c ORDER BY version DESC LIMIT 1;";
            cmd.Parameters.AddWithValue("$c", childId);
            using var r = cmd.ExecuteReader();
            return r.Read() ? new(r.GetInt64(0), r.GetInt64(1), r.GetString(2), r.GetString(3), r.GetInt64(4)) : null;
        }
    }

    public List<PolicySnapshotRow> ListSnapshots(long childId, int limit = 50)
    {
        lock (_db.Gate)
        {
            using var cmd = _db.Connection.CreateCommand();
            cmd.CommandText = "SELECT version,child_id,json,sha256,created_at FROM policy_snapshot WHERE child_id=$c ORDER BY version DESC LIMIT $l;";
            cmd.Parameters.AddWithValue("$c", childId);
            cmd.Parameters.AddWithValue("$l", limit);
            using var r = cmd.ExecuteReader();
            var l = new List<PolicySnapshotRow>();
            while (r.Read()) l.Add(new(r.GetInt64(0), r.GetInt64(1), r.GetString(2), r.GetString(3), r.GetInt64(4)));
            return l;
        }
    }

    // -- schedules & limits (editable model) --------------------------------

    public void UpsertSchedule(long childId, string name, string daysJson, string start, string end, string? allowListJson)
    {
        lock (_db.Gate)
        {
            using var cmd = _db.Connection.CreateCommand();
            cmd.CommandText = """
                INSERT INTO schedule(child_id,name,days,start,"end",allow_list) VALUES($c,$n,$d,$s,$e,$a)
                ON CONFLICT(id) DO UPDATE SET days=$d, start=$s, "end"=$e, allow_list=$a;
                """;
            cmd.Parameters.AddWithValue("$c", childId);
            cmd.Parameters.AddWithValue("$n", name);
            cmd.Parameters.AddWithValue("$d", daysJson);
            cmd.Parameters.AddWithValue("$s", start);
            cmd.Parameters.AddWithValue("$e", end);
            cmd.Parameters.AddWithValue("$a", (object?)allowListJson ?? DBNull.Value);
            cmd.ExecuteNonQuery();
        }
    }

    public void UpsertLimit(long childId, string? package, int minutesPerDay)
    {
        lock (_db.Gate)
        {
            using var cmd = _db.Connection.CreateCommand();
            cmd.CommandText = """
                INSERT INTO limit_row(child_id,package,minutes_per_day) VALUES($c,$p,$m)
                ON CONFLICT(child_id,package) DO UPDATE SET minutes_per_day=$m;
                """;
            cmd.Parameters.AddWithValue("$c", childId);
            cmd.Parameters.AddWithValue("$p", (object?)package ?? DBNull.Value);
            cmd.Parameters.AddWithValue("$m", minutesPerDay);
            cmd.ExecuteNonQuery();
        }
    }

    private static string Sha256(string s) =>
        Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(s))).ToLowerInvariant();
}
