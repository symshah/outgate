using Microsoft.Data.Sqlite;

namespace Outbound.Family;

public sealed record RequestRow(
    long Id, long DeviceId, string AgentEventId, string Kind, int? MinutesRequested,
    string? Package, string? Reason, string Status, long? ResolvedAt);

public sealed class RequestRepository
{
    private readonly FamilyDb _db;
    internal RequestRepository(FamilyDb db) => _db = db;

    /// <summary>Queue a request from the agent (dedup on agent_event_id).</summary>
    public bool Add(long deviceId, string agentEventId, string kind, int? minutes, string? package, string? reason)
    {
        lock (_db.Gate)
        {
            using var cmd = _db.Connection.CreateCommand();
            cmd.CommandText = """
                INSERT INTO request(device_id,agent_event_id,kind,minutes_requested,package,reason) VALUES($d,$e,$k,$m,$p,$r)
                ON CONFLICT(device_id,agent_event_id) DO NOTHING;
                """;
            cmd.Parameters.AddWithValue("$d", deviceId);
            cmd.Parameters.AddWithValue("$e", agentEventId);
            cmd.Parameters.AddWithValue("$k", kind);
            cmd.Parameters.AddWithValue("$m", (object?)minutes ?? DBNull.Value);
            cmd.Parameters.AddWithValue("$p", (object?)package ?? DBNull.Value);
            cmd.Parameters.AddWithValue("$r", (object?)reason ?? DBNull.Value);
            return cmd.ExecuteNonQuery() > 0;
        }
    }

    public List<RequestRow> List(string? status = null, int limit = 100)
    {
        lock (_db.Gate)
        {
            using var cmd = _db.Connection.CreateCommand();
            cmd.CommandText = status == null
                ? "SELECT id,device_id,agent_event_id,kind,minutes_requested,package,reason,status,resolved_at FROM request ORDER BY id DESC LIMIT $l;"
                : "SELECT id,device_id,agent_event_id,kind,minutes_requested,package,reason,status,resolved_at FROM request WHERE status=$s ORDER BY id DESC LIMIT $l;";
            if (status != null) cmd.Parameters.AddWithValue("$s", status);
            cmd.Parameters.AddWithValue("$l", limit);
            using var r = cmd.ExecuteReader();
            var l = new List<RequestRow>();
            while (r.Read())
                l.Add(new(r.GetInt64(0), r.GetInt64(1), r.GetString(2), r.GetString(3),
                    r.IsDBNull(4) ? null : r.GetInt32(4), r.IsDBNull(5) ? null : r.GetString(5),
                    r.IsDBNull(6) ? null : r.GetString(6), r.GetString(7),
                    r.IsDBNull(8) ? null : r.GetInt64(8)));
            return l;
        }
    }

    /// <summary>Resolve a pending request. Returns true if it was pending and got resolved.</summary>
    public bool Resolve(long id, string newStatus)
    {
        lock (_db.Gate)
        {
            using var cmd = _db.Connection.CreateCommand();
            cmd.CommandText = "UPDATE request SET status=$s, resolved_at=$t WHERE id=$id AND status='pending';";
            cmd.Parameters.AddWithValue("$s", newStatus);
            cmd.Parameters.AddWithValue("$t", DateTimeOffset.UtcNow.ToUnixTimeMilliseconds());
            cmd.Parameters.AddWithValue("$id", id);
            return cmd.ExecuteNonQuery() > 0;
        }
    }
}

public sealed record CommandRow(
    string CommandId, long DeviceId, string Type, string? PayloadJson, string Status,
    int Attempts, long CreatedAt, long? ExpiresAt);

public sealed class CommandRepository
{
    private readonly FamilyDb _db;
    internal CommandRepository(FamilyDb db) => _db = db;

    public void Enqueue(string commandId, long deviceId, string type, string? payloadJson, long? expiresAtUtcMillis = null)
    {
        lock (_db.Gate)
        {
            using var cmd = _db.Connection.CreateCommand();
            cmd.CommandText = "INSERT OR IGNORE INTO command(command_id,device_id,type,payload_json,created_at,expires_at) VALUES($i,$d,$t,$p,$c,$e);";
            cmd.Parameters.AddWithValue("$i", commandId);
            cmd.Parameters.AddWithValue("$d", deviceId);
            cmd.Parameters.AddWithValue("$t", type);
            cmd.Parameters.AddWithValue("$p", (object?)payloadJson ?? DBNull.Value);
            cmd.Parameters.AddWithValue("$c", DateTimeOffset.UtcNow.ToUnixTimeMilliseconds());
            cmd.Parameters.AddWithValue("$e", (object?)expiresAtUtcMillis ?? DBNull.Value);
            cmd.ExecuteNonQuery();
        }
    }

    public List<CommandRow> Pending(long deviceId)
    {
        lock (_db.Gate)
        {
            using var cmd = _db.Connection.CreateCommand();
            cmd.CommandText = """
                SELECT command_id,device_id,type,payload_json,status,attempts,created_at,expires_at
                FROM command WHERE device_id=$d AND status<>'acked' ORDER BY created_at LIMIT 50;
                """;
            cmd.Parameters.AddWithValue("$d", deviceId);
            using var r = cmd.ExecuteReader();
            var l = new List<CommandRow>();
            while (r.Read())
                l.Add(new(r.GetString(0), r.GetInt64(1), r.GetString(2), r.IsDBNull(3) ? null : r.GetString(3),
                    r.GetString(4), r.GetInt32(5), r.GetInt64(6), r.IsDBNull(7) ? null : r.GetInt64(7)));
            return l;
        }
    }

    public void MarkSent(string commandId)
    {
        lock (_db.Gate)
        {
            using var cmd = _db.Connection.CreateCommand();
            cmd.CommandText = "UPDATE command SET status='sent', attempts=attempts+1 WHERE command_id=$i;";
            cmd.Parameters.AddWithValue("$i", commandId);
            cmd.ExecuteNonQuery();
        }
    }

    public void MarkAcked(string commandId)
    {
        lock (_db.Gate)
        {
            using var cmd = _db.Connection.CreateCommand();
            cmd.CommandText = "UPDATE command SET status='acked' WHERE command_id=$i;";
            cmd.Parameters.AddWithValue("$i", commandId);
            cmd.ExecuteNonQuery();
        }
    }
}

public sealed class UsageRepository
{
    private readonly FamilyDb _db;
    internal UsageRepository(FamilyDb db) => _db = db;

    /// <summary>Upsert one app's foreground seconds + launches for a device-local date.</summary>
    public void UpsertDailyApp(long deviceId, string localDate, string package, long foregroundSeconds, int launches)
    {
        lock (_db.Gate)
        {
            using var cmd = _db.Connection.CreateCommand();
            cmd.CommandText = """
                INSERT INTO usage_daily(device_id,local_date,package,foreground_seconds,launches) VALUES($d,$t,$p,$s,$l)
                ON CONFLICT(device_id,local_date,package) DO UPDATE SET
                    foreground_seconds=foreground_seconds+$s, launches=launches+$l;
                """;
            cmd.Parameters.AddWithValue("$d", deviceId);
            cmd.Parameters.AddWithValue("$t", localDate);
            cmd.Parameters.AddWithValue("$p", package);
            cmd.Parameters.AddWithValue("$s", foregroundSeconds);
            cmd.Parameters.AddWithValue("$l", launches);
            cmd.ExecuteNonQuery();
        }
    }

    public void UpsertDailyDomain(long deviceId, string localDate, string package, string domain, long count, long blockedCount)
    {
        lock (_db.Gate)
        {
            using var cmd = _db.Connection.CreateCommand();
            cmd.CommandText = """
                INSERT INTO domain_daily(device_id,local_date,package,domain,count,blocked_count) VALUES($d,$t,$p,$g,$c,$b)
                ON CONFLICT(device_id,local_date,package,domain) DO UPDATE SET
                    count=count+$c, blocked_count=blocked_count+$b;
                """;
            cmd.Parameters.AddWithValue("$d", deviceId);
            cmd.Parameters.AddWithValue("$t", localDate);
            cmd.Parameters.AddWithValue("$p", package);
            cmd.Parameters.AddWithValue("$g", domain);
            cmd.Parameters.AddWithValue("$c", count);
            cmd.Parameters.AddWithValue("$b", blockedCount);
            cmd.ExecuteNonQuery();
        }
    }

    public List<(string Package, long Seconds, int Launches)> DailyByApp(long deviceId, string localDate)
    {
        lock (_db.Gate)
        {
            using var cmd = _db.Connection.CreateCommand();
            cmd.CommandText = "SELECT package,foreground_seconds,launches FROM usage_daily WHERE device_id=$d AND local_date=$t ORDER BY foreground_seconds DESC;";
            cmd.Parameters.AddWithValue("$d", deviceId);
            cmd.Parameters.AddWithValue("$t", localDate);
            using var r = cmd.ExecuteReader();
            var l = new List<(string, long, int)>();
            while (r.Read()) l.Add((r.GetString(0), r.GetInt64(1), r.GetInt32(2)));
            return l;
        }
    }

    public void Prune(string keepFromLocalDate)
    {
        lock (_db.Gate)
        {
            using var cmd = _db.Connection.CreateCommand();
            cmd.CommandText = "DELETE FROM usage_daily WHERE local_date < $t; DELETE FROM domain_daily WHERE local_date < $t;";
            cmd.Parameters.AddWithValue("$t", keepFromLocalDate);
            cmd.ExecuteNonQuery();
        }
    }
}
