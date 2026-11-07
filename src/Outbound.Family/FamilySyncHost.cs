using System.Net.WebSockets;
using System.Text;
using System.Text.Json;
using Microsoft.AspNetCore.Builder;
using Microsoft.AspNetCore.Hosting;
using Microsoft.AspNetCore.Http;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.Hosting;

namespace Outbound.Family;

/// <summary>Minimal hub-side log sink (kept inside Outbound.Family so the library stays
/// independent of Outbound.Core — Claude consult #6). Console by default; the host wires its own.</summary>
public static class HubLog
{
    public static Action<string> Write { get; set; } = s => Console.WriteLine($"[family] {s}");
}

/// <summary>
/// Task 3.2 sync host — Kestrel, port 47800, WebSocket at /sync (PRD: "Kestrel on port 47800
/// inside the tray process, agent WebSocket"). A device agent connects, sends `hello`, and the
/// hub: registers/updates the device row (DPAPI-encrypted pub key), replies `hello`, pushes the
/// latest policy snapshot, and queues pending commands. mDNS advert + firewall rule are
/// separate helpers ([MdnsAdvertiser], [FamilyFirewall]).
///
/// Protocol follows protocol/messages.md: JSON objects with a `t` discriminator. Unknown
/// messages are acked(false); parsing errors ack(false) — never silently hang the agent.
/// </summary>
public sealed class FamilySyncHost : IAsyncDisposable
{
    private readonly FamilyDb _db;
    private readonly int _port;
    private WebApplication? _app;

    public const int DefaultPort = 47800;

    public FamilySyncHost(FamilyDb db, int port = DefaultPort)
    {
        _db = db;
        _port = port;
    }

    public bool Running { get; private set; }

    public async Task StartAsync(CancellationToken ct = default)
    {
        var builder = WebApplication.CreateSlimBuilder();
        // Listen on ALL interfaces (not just loopback): child devices on other PCs/phones reach
        // the hub via its LAN address (discovered by mDNS beacon, 47801). Inbound reachability is
        // gated by the private-profile firewall rule (FamilyFirewall, TCP 47800).
        builder.WebHost.ConfigureKestrel(o => o.ListenAnyIP(_port));
        _app = builder.Build();
        _app.UseWebSockets(new WebSocketOptions { KeepAliveInterval = TimeSpan.FromSeconds(30) });
        _app.Map("/sync", HandleSync);
        await _app.StartAsync(ct);
        Running = true;
    }

    private async Task HandleSync(HttpContext ctx)
    {
        if (!ctx.WebSockets.IsWebSocketRequest)
        {
            ctx.Response.StatusCode = StatusCodes.Status400BadRequest;
            return;
        }
        using var ws = await ctx.WebSockets.AcceptWebSocketAsync();
        var buf = new byte[64 * 1024];
        while (ws.State == WebSocketState.Open)
        {
            string? line = null;
            try
            {
                using var ms = new MemoryStream();
                WebSocketReceiveResult res;
                do
                {
                    res = await ws.ReceiveAsync(buf, CancellationToken.None);
                    if (res.MessageType == WebSocketMessageType.Close) { await ws.CloseAsync(WebSocketCloseStatus.NormalClosure, "bye", CancellationToken.None); return; }
                    ms.Write(buf, 0, res.Count);
                } while (!res.EndOfMessage);
                line = Encoding.UTF8.GetString(ms.ToArray());
            }
            catch (Exception ex)
            {
                HubLog.Write($"sync: receive failed: {ex.Message}");
                return;
            }
            if (string.IsNullOrWhiteSpace(line)) continue;
            await HandleMessage(ws, line);
        }
    }

    private async Task HandleMessage(WebSocket ws, string json)
    {
        string? id = null, type = null;
        try
        {
            using var doc = JsonDocument.Parse(json);
            type = doc.RootElement.TryGetProperty("t", out var t) ? t.GetString() : null;
            id = doc.RootElement.TryGetProperty("id", out var i) ? i.GetString() : null;
            switch (type)
            {
                case "hello": await OnHello(ws, doc.RootElement, id); break;
                case "ack": OnAck(doc.RootElement, id); break;
                default:
                    await Send(ws, Msg($"ack", id, new { ok = false, error = "unknown message type" }));
                    break;
            }
        }
        catch (Exception ex)
        {
            HubLog.Write($"sync: message failed: {ex.Message}");
            await Send(ws, Msg("ack", id, new { ok = false, error = ex.Message }));
        }
    }

    private async Task OnHello(WebSocket ws, JsonElement root, string? id)
    {
        var agentId = root.TryGetProperty("agent_id", out var a) ? a.GetString() : null;
        var deviceName = root.TryGetProperty("device_name", out var n) ? n.GetString() : null;
        var agentVersion = root.TryGetProperty("agent_version", out var v) ? v.GetString() : null;
        var pubKey = root.TryGetProperty("pub_key", out var k) ? k.GetString() : null;
        var androidApi = root.TryGetProperty("android_api", out var ap) ? ap.GetInt32() : 0;

        if (string.IsNullOrEmpty(agentId))
        {
            await Send(ws, Msg("ack", id, new { ok = false, error = "missing agent_id" }));
            return;
        }

        // Device identity: reuse existing by stored agent_id affinity is 3.3 pairing scope;
        // for 3.2 every hello registers (idempotently) a device and stores its key.
        var device = FindOrCreateDevice(agentId, deviceName, agentVersion, pubKey);
        // Policy is looked up by ASSIGNED child (3.3 pairing sets assigned_child_id; the device's
        // own child_id column stays null until a pairing settles) — Claude consult #6 design.
        var snapshot = _db.Policies.LatestSnapshot(device.AssignedChildId ?? 0);

        // 1) hello_ack, 2) current policy (if any), 3) pending commands.
        await Send(ws, Msg("hello", id, new
        {
            device_id = device.Id,
            hub_version = "0.1.0",
            policy_version = snapshot?.Version ?? 0,
            ok = true,
        }));
        if (snapshot != null)
        {
            using var doc = JsonDocument.Parse(snapshot.Json);
            await Send(ws, Msg("policy", null, doc.RootElement));
        }
        foreach (var cmd in _db.Commands.Pending(device.Id))
        {
            await Send(ws, Msg("command", null, new { cmd_id = cmd.CommandId, type = cmd.Type, payload = cmd.PayloadJson }));
            _db.Commands.MarkSent(cmd.CommandId);
        }
    }

    private void OnAck(JsonElement root, string? id)
    {
        var refId = root.TryGetProperty("ref", out var r) ? r.GetString() : null;
        if (string.IsNullOrEmpty(refId)) return;
        _db.Commands.MarkAcked(refId);
        HubLog.Write($"sync: command {refId} acked");
    }

    /// <summary>Idempotent device registration keyed on agent_id (migration 002). The first
    /// hello creates the row; later hellos (reconnects, reboots) reuse it. 3.3 pairing will
    /// additionally gate device creation on a pairing token before any child is assigned.</summary>
    private DeviceRow FindOrCreateDevice(string agentId, string? name, string? version, string? pubKey)
    {
        lock (_db.Gate)
        {
            var existing = _db.Devices.GetByAgentId(agentId);
            if (existing != null)
            {
                if (!string.IsNullOrEmpty(version)) _db.Devices.SetAgentVersion(existing.Id, version);
                if (!string.IsNullOrEmpty(pubKey)) _db.Devices.SetPublicKey(existing.Id, Secrets.Protect(pubKey));
                _db.Devices.SetLastSeen(existing.Id, DateTimeOffset.UtcNow.ToUnixTimeMilliseconds());
                return existing;
            }
            var d = _db.Devices.Add(name ?? agentId);
            _db.Devices.SetAgentId(d, agentId);
            if (!string.IsNullOrEmpty(version)) _db.Devices.SetAgentVersion(d, version);
            if (!string.IsNullOrEmpty(pubKey)) _db.Devices.SetPublicKey(d, Secrets.Protect(pubKey));
            return _db.Devices.Get(d)!;
        }
    }

    private static string Msg(string type, string? id, object payload)
    {
        var obj = new Dictionary<string, object?> { ["t"] = type, ["ts"] = DateTimeOffset.UtcNow.ToString("O") };
        if (id != null) obj["id"] = id;
        if (payload != null)
        {
            using var doc = JsonSerializer.SerializeToDocument(payload);
            foreach (var p in doc.RootElement.EnumerateObject()) obj[p.Name] = p.Value.Clone();
        }
        return JsonSerializer.Serialize(obj);
    }

    private static async Task Send(WebSocket ws, string json)
    {
        var bytes = Encoding.UTF8.GetBytes(json);
        await ws.SendAsync(bytes, WebSocketMessageType.Text, endOfMessage: true, CancellationToken.None);
    }

    public async ValueTask DisposeAsync()
    {
        if (_app != null) { try { await _app.StopAsync(); } catch { } await _app.DisposeAsync(); }
        Running = false;
    }
}
