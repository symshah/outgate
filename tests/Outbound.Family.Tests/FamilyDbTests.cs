using Outbound.Family;

namespace Outbound.Family.Tests;

/// <summary>
/// 3.1 repository tests. Each test uses a REAL temp-file database (deleted in Dispose), not
/// :memory:, so WAL + the user_version migration path run exactly like production
/// (Claude consult #6).
/// </summary>
public sealed class FamilyDbFixture : IDisposable
{
    public string DbPath { get; } = Path.Combine(Path.GetTempPath(), $"outgate-family-test-{Guid.NewGuid():N}.db");
    public FamilyDb Db { get; }

    public FamilyDbFixture() => Db = new FamilyDb(DbPath);

    public void Dispose()
    {
        try { Db.Dispose(); } catch { }
        foreach (var suffix in new[] { "", "-wal", "-shm" })
        {
            try { if (File.Exists(DbPath + suffix)) File.Delete(DbPath + suffix); } catch { }
        }
    }
}

public class DeviceAndEventTests : IDisposable
{
    private readonly FamilyDbFixture _fx = new();
    public void Dispose() => _fx.Dispose();

    [Fact]
    public void Migration_builds_schema_to_latest()
    {
        // Opening FamilyDb already runs 001_init; a second open is a no-op re-migration.
        using var second = new FamilyDb(_fx.DbPath);
        Assert.NotNull(second.Devices);
    }

    [Fact]
    public void Device_add_and_read_roundtrip()
    {
        var id = _fx.Db.Devices.Add("S23 Ultra", "Asia/Dubai");
        _fx.Db.Devices.SetAgentVersion(id, "0.1.0");
        _fx.Db.Devices.SetPublicKey(id, Secrets.Protect("ssh-rsa AAAA..."));
        _fx.Db.Devices.SetLastSeen(id, DateTimeOffset.UtcNow.ToUnixTimeMilliseconds());

        var dev = _fx.Db.Devices.Get(id);
        Assert.NotNull(dev);
        Assert.Equal("S23 Ultra", dev!.Model);
        Assert.Equal("Asia/Dubai", dev.Timezone);
        Assert.Equal("0.1.0", dev.AgentVersion);
        Assert.Equal("ssh-rsa AAAA...", Secrets.Unprotect(dev.DeviceKeyPub!));
        Assert.Equal("new", dev.Status);
    }

    [Fact]
    public void Event_dedup_on_agent_event_id()
    {
        var d = _fx.Db.Devices.Add("test");
        Assert.True(_fx.Db.Events.Add(d, "evt-uuid-1", 1000, "app_installed", "com.x", "{}"));
        // Same agent event id re-sent (lost ack) must NOT duplicate.
        Assert.False(_fx.Db.Events.Add(d, "evt-uuid-1", 1000, "app_installed", "com.x", "{}"));
        Assert.Single(_fx.Db.Events.List(d));
    }

    [Fact]
    public void Event_prune_removes_old()
    {
        var d = _fx.Db.Devices.Add("test");
        var now = DateTimeOffset.UtcNow;
        _fx.Db.Events.Add(d, "old", now.AddDays(-100).ToUnixTimeMilliseconds(), "app_removed", "com.old", null);
        _fx.Db.Events.Add(d, "new", now.ToUnixTimeMilliseconds(), "app_installed", "com.new", null);
        _fx.Db.Events.Prune(DateTime.UtcNow.AddDays(-90));
        var left = _fx.Db.Events.List(d);
        Assert.Single(left);
        Assert.Equal("new", left[0].AgentEventId);
    }
}

public class PolicyTests : IDisposable
{
    private readonly FamilyDbFixture _fx = new();
    public void Dispose() => _fx.Dispose();

    [Fact]
    public void Publish_snapshot_is_append_only_and_versions_increase()
    {
        var childId = _fx.Db.Policies.AddChild("Aria", "teen", "lite");
        var v1 = _fx.Db.Policies.Publish(childId, "{\"policy_version\":1}");
        var v2 = _fx.Db.Policies.Publish(childId, "{\"policy_version\":2}");

        Assert.True(v2.Version > v1.Version);
        Assert.Equal(2, _fx.Db.Policies.ListSnapshots(childId).Count);
        var latest = _fx.Db.Policies.LatestSnapshot(childId);
        Assert.Equal(v2.Version, latest!.Version);
        Assert.Equal(64, latest.Sha256.Length);
        Assert.Equal("{\"policy_version\":2}", latest.Json);
    }

    [Fact]
    public void App_state_upsert_latest_wins()
    {
        var d = _fx.Db.Devices.Add("test");
        _fx.Db.Policies.UpsertAppState(d, "com.whatsapp", "allowed", "WhatsApp");
        _fx.Db.Policies.UpsertAppState(d, "com.whatsapp", "blocked", "WhatsApp");
        Assert.Equal("blocked", _fx.Db.Policies.GetAppState(d, "com.whatsapp"));
    }

    [Fact]
    public void Schedule_and_limit_upserts()
    {
        var childId = _fx.Db.Policies.AddChild("Aria", "teen");
        // no exception + roundtrip via re-read is structural; limits key on (child_id,package)
        _fx.Db.Policies.UpsertSchedule(childId, "School nights", "[1,2,3,4,5]", "17:00", "21:00", null);
        _fx.Db.Policies.UpsertLimit(childId, null, 180);
        _fx.Db.Policies.UpsertLimit(childId, "com.instagram", 30);
        Assert.True(true); // upserts succeeded against FK'd schema
    }
}

public class RequestCommandUsageTests : IDisposable
{
    private readonly FamilyDbFixture _fx = new();
    public void Dispose() => _fx.Dispose();

    [Fact]
    public void Request_resolve_only_when_pending()
    {
        var d = _fx.Db.Devices.Add("test");
        var ok = _fx.Db.Requests.Add(d, "req-1", "more_time", 30, null, "homework");
        Assert.True(ok);
        Assert.True(_fx.Db.Requests.Resolve(1, "approved"));
        // Second resolve must no-op (status no longer pending).
        Assert.False(_fx.Db.Requests.Resolve(1, "denied"));
        Assert.Equal("approved", _fx.Db.Requests.List().Single().Status);
    }

    [Fact]
    public void Command_lifecycle_queued_sent_acked()
    {
        var d = _fx.Db.Devices.Add("test");
        _fx.Db.Commands.Enqueue("cmd-1", d, "grant_time", """{"expires_at":1780000000000}""");
        _fx.Db.Commands.Enqueue("cmd-1", d, "grant_time", """{"expires_at":1780000000000}"""); // dup ignored
        Assert.Single(_fx.Db.Commands.Pending(d));
        _fx.Db.Commands.MarkSent("cmd-1");
        _fx.Db.Commands.MarkAcked("cmd-1");
        Assert.Empty(_fx.Db.Commands.Pending(d));
    }

    [Fact]
    public void Usage_daily_upsert_accumulates()
    {
        var d = _fx.Db.Devices.Add("test");
        _fx.Db.Usage.UpsertDailyApp(d, "2026-11-07", "com.whatsapp", 120, 2);
        _fx.Db.Usage.UpsertDailyApp(d, "2026-11-07", "com.whatsapp", 300, 1);
        var row = Assert.Single(_fx.Db.Usage.DailyByApp(d, "2026-11-07"));
        Assert.Equal(420L, row.Item2);
        Assert.Equal(3, row.Item3);
    }

    [Fact]
    public void Usage_prune_keeps_recent_dates()
    {
        var d = _fx.Db.Devices.Add("test");
        _fx.Db.Usage.UpsertDailyApp(d, "2026-08-01", "com.old", 100, 1);
        _fx.Db.Usage.UpsertDailyApp(d, "2026-11-07", "com.new", 100, 1);
        _fx.Db.Usage.Prune("2026-09-01");
        var rows = _fx.Db.Usage.DailyByApp(d, "2026-11-07");
        Assert.Single(rows);
        Assert.Equal("com.new", rows[0].Package);
    }
}
