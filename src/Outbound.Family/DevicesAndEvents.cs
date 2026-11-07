using Microsoft.Data.Sqlite;

namespace Outbound.Family;

public sealed record DeviceRow(
    long Id, long? ChildId, string? Model, string? AndroidVersion, string? AgentVersion,
    string? Timezone, string? DeviceKeyPub, long? AssignedChildId, long? AppliedPolicyVersion,
    long? LastSeenAt, string Status);

public sealed class DeviceRepository
{
    private readonly FamilyDb _db;
    internal DeviceRepository(FamilyDb db) => _db = db;

    public DeviceRow? GetByAgentId(string agentId)
    {
        lock (_db.Gate)
        {
            using var cmd = _db.Connection.CreateCommand();
            cmd.CommandText = "SELECT id,child_id,model,android_version,agent_version,timezone,device_key_pub,assigned_child_id,applied_policy_version,last_seen_at,status FROM device WHERE agent_id=$a LIMIT 1;";
            cmd.Parameters.AddWithValue("$a", agentId);
            using var r = cmd.ExecuteReader();
            return r.Read() ? Read(r) : null;
        }
    }

    public void SetAgentId(long id, string agentId)
    {
        lock (_db.Gate)
        {
            using var cmd = _db.Connection.CreateCommand();
            cmd.CommandText = "UPDATE device SET agent_id=$a WHERE id=$id;";
            cmd.Parameters.AddWithValue("$a", agentId);
            cmd.Parameters.AddWithValue("$id", id);
            cmd.ExecuteNonQuery();
        }
    }

    public long Add(string model, string? timezone = null)
    {
        lock (_db.Gate)
        {
            using var cmd = _db.Connection.CreateCommand();
            cmd.CommandText = "INSERT INTO device(model,timezone,status) VALUES($m,$tz,'new') RETURNING id;";
            cmd.Parameters.AddWithValue("$m", model);
            cmd.Parameters.AddWithValue("$tz", (object?)timezone ?? DBNull.Value);
            return Convert.ToInt64(cmd.ExecuteScalar());
        }
    }

    public DeviceRow? Get(long id)
    {
        lock (_db.Gate)
        {
            using var cmd = _db.Connection.CreateCommand();
            cmd.CommandText = "SELECT id,child_id,model,android_version,agent_version,timezone,device_key_pub,assigned_child_id,applied_policy_version,last_seen_at,status FROM device WHERE id=$id;";
            cmd.Parameters.AddWithValue("$id", id);
            using var r = cmd.ExecuteReader();
            return r.Read() ? Read(r) : null;
        }
    }

    public List<DeviceRow> List()
    {
        lock (_db.Gate)
        {
            using var cmd = _db.Connection.CreateCommand();
            cmd.CommandText = "SELECT id,child_id,model,android_version,agent_version,timezone,device_key_pub,assigned_child_id,applied_policy_version,last_seen_at,status FROM device ORDER BY id;";
            using var r = cmd.ExecuteReader();
            var l = new List<DeviceRow>();
            while (r.Read()) l.Add(Read(r));
            return l;
        }
    }

    public void SetAgentVersion(long id, string version)
    {
        lock (_db.Gate)
        {
            using var cmd = _db.Connection.CreateCommand();
            cmd.CommandText = "UPDATE device SET agent_version=$v, last_seen_at=$t WHERE id=$id;";
            cmd.Parameters.AddWithValue("$v", version);
            cmd.Parameters.AddWithValue("$t", DateTimeOffset.UtcNow.ToUnixTimeMilliseconds());
            cmd.Parameters.AddWithValue("$id", id);
            cmd.ExecuteNonQuery();
        }
    }

    public void SetPublicKey(long id, string dpapiEncryptedKey)
    {
        lock (_db.Gate)
        {
            using var cmd = _db.Connection.CreateCommand();
            cmd.CommandText = "UPDATE device SET device_key_pub=$k WHERE id=$id;";
            cmd.Parameters.AddWithValue("$k", dpapiEncryptedKey);
            cmd.Parameters.AddWithValue("$id", id);
            cmd.ExecuteNonQuery();
        }
    }

    public void AssignChild(long id, long childId)
    {
        lock (_db.Gate)
        {
            using var cmd = _db.Connection.CreateCommand();
            cmd.CommandText = "UPDATE device SET assigned_child_id=$c WHERE id=$id;";
            cmd.Parameters.AddWithValue("$c", childId);
            cmd.Parameters.AddWithValue("$id", id);
            cmd.ExecuteNonQuery();
        }
    }

    public void SetLastSeen(long id, long utcMillis) => Touch(id, utcMillis);

    public void SetAppliedPolicyVersion(long id, long version)
    {
        lock (_db.Gate)
        {
            using var cmd = _db.Connection.CreateCommand();
            cmd.CommandText = "UPDATE device SET applied_policy_version=$v, last_seen_at=$t WHERE id=$id;";
            cmd.Parameters.AddWithValue("$v", version);
            cmd.Parameters.AddWithValue("$t", DateTimeOffset.UtcNow.ToUnixTimeMilliseconds());
            cmd.Parameters.AddWithValue("$id", id);
            cmd.ExecuteNonQuery();
        }
    }

    private void Touch(long id, long utcMillis)
    {
        lock (_db.Gate)
        {
            using var cmd = _db.Connection.CreateCommand();
            cmd.CommandText = "UPDATE device SET last_seen_at=$t WHERE id=$id;";
            cmd.Parameters.AddWithValue("$t", utcMillis);
            cmd.Parameters.AddWithValue("$id", id);
            cmd.ExecuteNonQuery();
        }
    }

    private static DeviceRow Read(SqliteDataReader r) => new(
        r.GetInt64(0), r.IsDBNull(1) ? null : r.GetInt64(1), r.IsDBNull(2) ? null : r.GetString(2),
        r.IsDBNull(3) ? null : r.GetString(3), r.IsDBNull(4) ? null : r.GetString(4),
        r.IsDBNull(5) ? null : r.GetString(5), r.IsDBNull(6) ? null : r.GetString(6),
        r.IsDBNull(7) ? null : r.GetInt64(7), r.IsDBNull(8) ? null : r.GetInt64(8),
        r.IsDBNull(9) ? null : r.GetInt64(9), r.IsDBNull(10) ? null : r.GetString(10));
}

public sealed record EventRow(long Id, long DeviceId, string AgentEventId, long Ts, string Type, string? Package, string? Detail);

public sealed class EventRepository
{
    private readonly FamilyDb _db;
    internal EventRepository(FamilyDb db) => _db = db;

    /// <summary>Insert an agent event, deduping on (device_id, agent_event_id). Returns true if inserted.</summary>
    public bool Add(long deviceId, string agentEventId, long tsUtcMillis, string type, string? package, string? detail)
    {
        lock (_db.Gate)
        {
            using var cmd = _db.Connection.CreateCommand();
            cmd.CommandText = """
                INSERT INTO event(device_id,agent_event_id,ts,type,package,detail) VALUES($d,$e,$t,$y,$p,$x)
                ON CONFLICT(device_id,agent_event_id) DO NOTHING;
                """;
            cmd.Parameters.AddWithValue("$d", deviceId);
            cmd.Parameters.AddWithValue("$e", agentEventId);
            cmd.Parameters.AddWithValue("$t", tsUtcMillis);
            cmd.Parameters.AddWithValue("$y", type);
            cmd.Parameters.AddWithValue("$p", (object?)package ?? DBNull.Value);
            cmd.Parameters.AddWithValue("$x", (object?)detail ?? DBNull.Value);
            return cmd.ExecuteNonQuery() > 0;
        }
    }

    public List<EventRow> List(long deviceId, int limit = 200)
    {
        lock (_db.Gate)
        {
            using var cmd = _db.Connection.CreateCommand();
            cmd.CommandText = "SELECT id,device_id,agent_event_id,ts,type,package,detail FROM event WHERE device_id=$d ORDER BY id DESC LIMIT $l;";
            cmd.Parameters.AddWithValue("$d", deviceId);
            cmd.Parameters.AddWithValue("$l", limit);
            using var r = cmd.ExecuteReader();
            var l = new List<EventRow>();
            while (r.Read())
                l.Add(new(r.GetInt64(0), r.GetInt64(1), r.GetString(2), r.GetInt64(3), r.GetString(4),
                    r.IsDBNull(5) ? null : r.GetString(5), r.IsDBNull(6) ? null : r.GetString(6)));
            return l;
        }
    }

    public void Prune(DateTime retainBeforeUtc)
    {
        lock (_db.Gate)
        {
            using var cmd = _db.Connection.CreateCommand();
            cmd.CommandText = "DELETE FROM event WHERE ts < $t;";
            cmd.Parameters.AddWithValue("$t", new DateTimeOffset(retainBeforeUtc).ToUnixTimeMilliseconds());
            cmd.ExecuteNonQuery();
        }
    }
}
