using System.Net;
using System.Net.Sockets;

namespace Outbound.Family;

/// <summary>
/// LAN discovery for the family hub (3.2). Windows has no public mDNS API, so the hub advertises
/// itself the way a home router advertises its LAN: a small UDP beacon broadcast on the subnet,
/// plus on-demand answers to discovery queries. The child (3.4) finds the hub by sending a query
/// to <see cref="FamilyDiscovery.DiscoveryPort"/> and reading the JSON answer — no host registry,
/// no UPnP, no extra dependency.
///
/// Protocol (one JSON line per datagram, UTF-8):
///   beacon / query-ack:  {"t":"outgate.family.hub","v":1,"port":47800,"host":"DESKTOP-ABC"}
///   query:               {"t":"outgate.family.hub.query"}  (any datagram on the port counts as a query)
/// </summary>
public sealed class MdnsAdvertiser : IDisposable
{
    /// <summary>Default beacon port (UDP). The sync host listens on TCP 47800; discovery lives on 47801.</summary>
    public const int DefaultPort = 47801;
    /// <summary>Beacon interval.</summary>
    public static readonly TimeSpan DefaultInterval = TimeSpan.FromSeconds(10);

    private readonly int _port;
    private readonly TimeSpan _interval;
    private UdpClient? _udp;
    private CancellationTokenSource? _cts;
    private Task? _broadcast;
    private Task? _listen;

    /// <summary>Port the sync host is listening on (what the beacon tells the child to dial).</summary>
    public int SyncPort { get; }

    public MdnsAdvertiser(int syncPort = FamilySyncHost.DefaultPort, int port = DefaultPort, TimeSpan? interval = null)
    {
        SyncPort = syncPort;
        _port = port;
        _interval = interval ?? DefaultInterval;
    }

    /// <summary>The JSON payload every beacon and query-ack carries.</summary>
    public string BeaconPayload =>
        System.Text.Json.JsonSerializer.Serialize(new
        {
            t = "outgate.family.hub",
            v = 1,
            port = SyncPort,
            host = Environment.MachineName,
        });

    public bool Running { get; private set; }

    /// <summary>Bind, start broadcasting and answering queries. Idempotent.</summary>
    public void Start()
    {
        if (Running) return;
        _cts = new CancellationTokenSource();
        _udp = new UdpClient(_port);
        _udp.Client.SetSocketOption(SocketOptionLevel.Socket, SocketOptionName.Broadcast, 1);
        Running = true;
        _broadcast = Task.Run(() => BroadcastLoop(_cts.Token));
        _listen = Task.Run(() => ListenLoop(_cts.Token));
    }

    private async Task BroadcastLoop(CancellationToken ct)
    {
        string payload = BeaconPayload;
        using var timer = new PeriodicTimer(_interval);
        SendBeacon(payload); // immediate first beacon so the child doesn't wait an interval
        while (!ct.IsCancellationRequested)
        {
            try
            {
                if (!await timer.WaitForNextTickAsync(ct).ConfigureAwait(false)) break;
            }
            catch (OperationCanceledException) { break; }
            SendBeacon(payload);
        }
    }

    private async Task ListenLoop(CancellationToken ct)
    {
        string payload = BeaconPayload;
        while (!ct.IsCancellationRequested)
        {
            UdpReceiveResult result;
            try
            {
                result = await _udp!.ReceiveAsync(ct).ConfigureAwait(false);
            }
            catch (OperationCanceledException) { break; }
            catch (ObjectDisposedException) { break; }
            catch (Exception ex)
            {
                HubLog.Write($"mdns: receive failed: {ex.Message}");
                break;
            }
            AnswerQuery((IPEndPoint)result.RemoteEndPoint, payload);
        }
    }

    private void SendBeacon(string payload)
    {
        try
        {
            var data = System.Text.Encoding.UTF8.GetBytes(payload);
            // Subnet broadcast — a couple of datagrams per interval is negligible LAN traffic.
            _udp!.Send(data, data.Length, new IPEndPoint(IPAddress.Broadcast, _port));
        }
        catch (Exception ex)
        {
            HubLog.Write($"mdns: beacon failed: {ex.Message}");
        }
    }

    private void AnswerQuery(IPEndPoint from, string payload)
    {
        try
        {
            var data = System.Text.Encoding.UTF8.GetBytes(payload);
            _udp!.Send(data, data.Length, from);
        }
        catch (Exception ex)
        {
            HubLog.Write($"mdns: query answer failed: {ex.Message}");
        }
    }

    public void Dispose()
    {
        Running = false;
        try { _cts?.Cancel(); } catch { }
        try { _udp?.Dispose(); } catch { }
        try { Task.WaitAll(new[] { _broadcast, _listen }.Where(t => t is not null).Cast<Task>().ToArray(), TimeSpan.FromSeconds(1)); } catch { }
        _cts?.Dispose();
    }
}

/// <summary>Well-known constants shared by hub and child.</summary>
public static class FamilyDiscovery
{
    /// <summary>UDP port for hub discovery beacons/queries.</summary>
    public const int DiscoveryPort = MdnsAdvertiser.DefaultPort;
    /// <summary>The beacon's type tag.</summary>
    public const string BeaconType = "outgate.family.hub";
    /// <summary>The query's type tag (the child sends this).</summary>
    public const string QueryType = "outgate.family.hub.query";
}
