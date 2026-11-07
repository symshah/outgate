using System.Net;
using System.Net.Sockets;
using System.Text;
using System.Text.Json;
using Outbound.Family;

namespace Outbound.Family.Tests;

/// <summary>
/// 3.2 discovery: the hub answers LAN queries on UDP 47801 with its sync port, so a child on
/// another device can find it without a host registry. Verified against a live MdnsAdvertiser
/// on an ephemeral port (no real broadcast traffic in tests — the query/answer path is the
/// contract; the beacon is the same payload).
/// </summary>
public sealed class MdnsAdvertiserTests
{
    [Fact]
    public async Task Query_gets_answer_with_sync_port_and_host()
    {
        int port = GetFreeUdpPort();
        using var adv = new MdnsAdvertiser(syncPort: 47800, port: port, interval: TimeSpan.FromMinutes(10));
        adv.Start();

        // Give the listener a moment to bind before querying.
        await Task.Delay(300);

        using var q = new UdpClient();
        q.Client.ReceiveTimeout = 5000;
        var query = Encoding.UTF8.GetBytes(FamilyDiscovery.QueryType);
        q.Send(query, query.Length, new IPEndPoint(IPAddress.Loopback, port));
        var remote = new IPEndPoint(IPAddress.Any, 0);
        byte[] data = q.Receive(ref remote);

        using var doc = JsonDocument.Parse(Encoding.UTF8.GetString(data));
        Assert.Equal(FamilyDiscovery.BeaconType, doc.RootElement.GetProperty("t").GetString());
        Assert.Equal(47800, doc.RootElement.GetProperty("port").GetInt32());
        Assert.False(string.IsNullOrWhiteSpace(doc.RootElement.GetProperty("host").GetString()));
    }

    [Fact]
    public void Beacon_payload_has_the_contract_shape()
    {
        using var adv = new MdnsAdvertiser(syncPort: 12345, port: GetFreeUdpPort());
        using var doc = JsonDocument.Parse(adv.BeaconPayload);
        Assert.Equal("outgate.family.hub", doc.RootElement.GetProperty("t").GetString());
        Assert.Equal(1, doc.RootElement.GetProperty("v").GetInt32());
        Assert.Equal(12345, doc.RootElement.GetProperty("port").GetInt32());
        Assert.False(string.IsNullOrWhiteSpace(doc.RootElement.GetProperty("host").GetString()));
    }

    [Fact]
    public void Discovery_ports_are_documented_constants()
    {
        Assert.Equal(47800, FamilySyncHost.DefaultPort); // TCP sync
        Assert.Equal(47801, MdnsAdvertiser.DefaultPort); // UDP discovery
        Assert.Equal(MdnsAdvertiser.DefaultPort, FamilyDiscovery.DiscoveryPort);
    }

    private static int GetFreeUdpPort()
    {
        var probe = new UdpClient();
        probe.Client.Bind(new IPEndPoint(IPAddress.Loopback, 0));
        int port = ((IPEndPoint)probe.Client.LocalEndPoint!).Port;
        probe.Dispose();
        return port;
    }
}

/// <summary>
/// 3.2 firewall: the netsh command is the contract (unit-tested as a string — running it needs
/// elevation). The rule is deliberately narrow: inbound, TCP 47800, private profile only.
/// </summary>
public sealed class FamilyFirewallTests
{
    [Fact]
    public void Add_command_is_inbound_tcp_47800_private_only()
    {
        string cmd = FamilyFirewall.BuildAddCommand();
        Assert.Contains("dir=in", cmd);
        Assert.Contains("action=allow", cmd);
        Assert.Contains("protocol=TCP", cmd);
        Assert.Contains($"localport={FamilySyncHost.DefaultPort}", cmd);
        Assert.Contains("profile=private", cmd);
        Assert.Contains(FamilyFirewall.RuleName, cmd);
    }
}
