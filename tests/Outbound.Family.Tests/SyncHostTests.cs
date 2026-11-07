using System.Net.WebSockets;
using System.Text;
using System.Text.Json;
using Outbound.Family;

namespace Outbound.Family.Tests;

/// <summary>
/// 3.2 acceptance: "a test client completes hello and receives a policy" (PRD).
/// Spins a real Kestrel host on an ephemeral port + a real ClientWebSocket; pushes a policy
/// snapshot first so the hello reply has something to deliver.
/// </summary>
public sealed class SyncHostTests : IDisposable
{
    private readonly FamilyDbFixture _fx = new();
    private int _port = 48300 + Random.Shared.Next(200);

    public void Dispose() => _fx.Dispose();

    [Fact]
    public async Task Hello_registers_device_and_receives_policy()
    {
        // Seed a child + policy snapshot so hello has a policy to push.
        var childId = _fx.Db.Policies.AddChild("Aria", "teen", "lite");
        var snapshot = _fx.Db.Policies.Publish(childId, """{"t":"policy","policy_version":9,"child_id":"c-aria","mode":"lite","apps":{"com.whatsapp":"allowed"},"new_app_default":"allow","paused":false}""");
        var deviceId = _fx.Db.Devices.Add("S23 Ultra");
        _fx.Db.Devices.SetAgentId(deviceId, "agent-test-1");
        _fx.Db.Devices.AssignChild(deviceId, childId);

        await using var host = new FamilySyncHost(_fx.Db, _port);
        await host.StartAsync();

        using var ws = new ClientWebSocket();
        await ws.ConnectAsync(new Uri($"ws://127.0.0.1:{_port}/sync"), CancellationToken.None);

        // hello
        var hello = """{"t":"hello","id":"h1","ts":"2026-11-07T18:00:00Z","agent_id":"agent-test-1","device_name":"Aria Pixel 7a","android_api":34,"agent_version":"0.1.0","pub_key":"PUB12345","caps":["vpn"]}""";
        await ws.SendAsync(Encoding.UTF8.GetBytes(hello), WebSocketMessageType.Text, true, CancellationToken.None);

        var helloReply = await ReadJson(ws);
        Assert.Equal("hello", helloReply.GetProperty("t").GetString());
        Assert.Equal(deviceId, helloReply.GetProperty("device_id").GetInt64());
        Assert.True(helloReply.GetProperty("ok").GetBoolean());
        Assert.Equal(snapshot.Version, helloReply.GetProperty("policy_version").GetInt64());

        var policy = await ReadJson(ws);
        Assert.Equal("policy", policy.GetProperty("t").GetString());
        Assert.Equal(9L, policy.GetProperty("policy_version").GetInt64());
        Assert.Equal("com.whatsapp", policy.GetProperty("apps").EnumerateObject().First().Name);

        // pub key stored DPAPI-encrypted, round-trips.
        var dev = _fx.Db.Devices.Get(deviceId);
        Assert.Equal("PUB12345", Secrets.Unprotect(dev!.DeviceKeyPub!));
        Assert.True(host.Running);
    }

    [Fact]
    public async Task Repeated_hello_registers_once()
    {
        await using var host = new FamilySyncHost(_fx.Db, _port);
        await host.StartAsync();

        for (int i = 0; i < 2; i++)
        {
            using var ws = new ClientWebSocket();
            await ws.ConnectAsync(new Uri($"ws://127.0.0.1:{_port}/sync"), CancellationToken.None);
            var hello = """{"t":"hello","id":"h","ts":"t","agent_id":"agent-dup","device_name":"D","android_api":34,"agent_version":"0.1.0","pub_key":"K","caps":[]}""";
            await ws.SendAsync(Encoding.UTF8.GetBytes(hello), WebSocketMessageType.Text, true, CancellationToken.None);
            await ReadJson(ws); // hello reply
            ws.Dispose();
        }
        Assert.Single(_fx.Db.Devices.List().Where(d => d.Model == "D"));
    }

    [Fact]
    public async Task Unknown_message_gets_ack_false()
    {
        await using var host = new FamilySyncHost(_fx.Db, _port);
        await host.StartAsync();
        using var ws = new ClientWebSocket();
        await ws.ConnectAsync(new Uri($"ws://127.0.0.1:{_port}/sync"), CancellationToken.None);
        await ws.SendAsync(Encoding.UTF8.GetBytes("""{"t":"nonsense","id":"x"}"""), WebSocketMessageType.Text, true, CancellationToken.None);
        var reply = await ReadJson(ws);
        Assert.Equal("ack", reply.GetProperty("t").GetString());
        Assert.False(reply.GetProperty("ok").GetBoolean());
    }

    private static async Task<JsonElement> ReadJson(ClientWebSocket ws)
    {
        var buf = new byte[65536];
        using var ms = new MemoryStream();
        WebSocketReceiveResult res;
        do
        {
            res = await ws.ReceiveAsync(buf, CancellationToken.None);
            ms.Write(buf, 0, res.Count);
        } while (!res.EndOfMessage);
        using var doc = JsonDocument.Parse(ms.ToArray());
        return doc.RootElement.Clone();
    }
}
