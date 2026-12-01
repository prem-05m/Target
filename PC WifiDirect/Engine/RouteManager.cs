using System.Diagnostics;
using System.Net;
using System.Net.Sockets;
using System.Text;

namespace TargetPC.Engine;

public sealed class RouteManager
{
    private readonly NetworkInterfaceDetector _ifDetector;
    private readonly DeviceRegistry _registry;

    public RouteManager(NetworkInterfaceDetector ifDetector, DeviceRegistry registry)
    {
        _ifDetector = ifDetector;
        _registry = registry;
    }

    public TcpClient CreateBoundTcpClient(string targetIp, string? preferredLocalIp = null)
    {
        if (IPAddress.TryParse(targetIp, out var targetParsed) && IPAddress.IsLoopback(targetParsed))
        {
            return new TcpClient();
        }
        if (NetworkInterfaceDetector.IsTailscaleIp(targetIp))
        {
            var tsLocal = _ifDetector.GetTailscaleIpv4Address();
            if (!string.IsNullOrWhiteSpace(tsLocal) && IPAddress.TryParse(tsLocal, out var tsParsed))
            {
                try { return new TcpClient(new IPEndPoint(tsParsed, 0)); }
                catch { }
            }
            return new TcpClient();
        }

        var localIp = !string.IsNullOrWhiteSpace(preferredLocalIp)
            ? preferredLocalIp
            : _ifDetector.FindBestInterfaceForTarget(targetIp)?.IpAddress;

        if (!string.IsNullOrWhiteSpace(localIp) && IPAddress.TryParse(localIp, out var parsed))
        {
            try
            {
                return new TcpClient(new IPEndPoint(parsed, 0));
            }
            catch { }
        }
        return new TcpClient();
    }

    public async Task<PeerRoute?> SelectBestReachableRouteAsync(string deviceId, int port = ProtocolConstants.FilePort, CancellationToken token = default)
    {
        var candidates = _registry.GetRoutesForDevice(deviceId);
        if (candidates.Count == 0) return null;

        var probeTasks = candidates.Select(c => ProbeSingleRouteAsync(deviceId, c, port, token)).ToArray();
        var results = await Task.WhenAll(probeTasks);

        var reachable = results.Where(r => r != null && r.IsReachable).Cast<PeerRoute>().ToList();
        if (reachable.Count > 0)
        {
            return _registry.GetBestRoute(deviceId) ?? reachable[0];
        }
        return _registry.GetBestRoute(deviceId);
    }

    public List<PeerRoute> GetOrderedFailoverRoutes(string deviceId, string? primaryIp = null)
    {
        var routes = _registry.GetRoutesForDevice(deviceId);
        if (string.IsNullOrWhiteSpace(primaryIp)) return routes;

        var primary = routes.FirstOrDefault(r => string.Equals(r.IpAddress, primaryIp, StringComparison.OrdinalIgnoreCase));
        if (primary == null) return routes;

        return new[] { primary }
            .Concat(routes.Where(r => !string.Equals(r.IpAddress, primaryIp, StringComparison.OrdinalIgnoreCase)))
            .ToList();
    }

    public async Task<bool> ProbePortAsync(string targetIp, int port = ProtocolConstants.FilePort, int timeoutMs = 1100, CancellationToken token = default)
    {
        try
        {
            using var client = CreateBoundTcpClient(targetIp);
            using var cts = CancellationTokenSource.CreateLinkedTokenSource(token);
            cts.CancelAfter(timeoutMs);
            await client.ConnectAsync(targetIp, port, cts.Token);
            using var stream = client.GetStream();
            if (port == ProtocolConstants.FilePort)
            {
                var probe = Encoding.UTF8.GetBytes("PROBE\n");
                await stream.WriteAsync(probe, cts.Token);
                await stream.FlushAsync(cts.Token);
                var reply = await ReadLineAsync(stream, cts.Token);
                return string.Equals(reply?.Trim(), "READY", StringComparison.OrdinalIgnoreCase);
            }
            return true;
        }
        catch
        {
            return false;
        }
    }

    private async Task<PeerRoute?> ProbeSingleRouteAsync(string deviceId, PeerRoute candidate, int port, CancellationToken token)
    {
        var localIface = _ifDetector.FindBestInterfaceForTarget(candidate.IpAddress);
        var sw = Stopwatch.StartNew();
        bool ok = false;
        try
        {
            using var client = CreateBoundTcpClient(candidate.IpAddress, localIface?.IpAddress);
            using var cts = CancellationTokenSource.CreateLinkedTokenSource(token);
            cts.CancelAfter(1200);
            await client.ConnectAsync(candidate.IpAddress, port, cts.Token);
            if (port == ProtocolConstants.FilePort)
            {
                using var stream = client.GetStream();
                await stream.WriteAsync("PROBE\n"u8.ToArray(), cts.Token);
                await stream.FlushAsync(cts.Token);
                var reply = await ReadLineAsync(stream, cts.Token);
                ok = string.Equals(reply?.Trim(), "READY", StringComparison.OrdinalIgnoreCase);
            }
            else
            {
                ok = true;
            }
        }
        catch
        {
            ok = false;
        }
        sw.Stop();

        var estMbps = localIface != null && localIface.LinkSpeedBps > 0
            ? localIface.LinkSpeedBps / 1_000_000.0
            : 0;

        _registry.UpdateRouteProbeResult(
            deviceId,
            candidate.IpAddress,
            ok,
            ok ? sw.Elapsed.TotalMilliseconds : double.MaxValue,
            estMbps,
            localIface?.IpAddress,
            localIface?.Transport ?? candidate.Transport);

        return _registry.GetRoutesForDevice(deviceId).FirstOrDefault(r => r.IpAddress == candidate.IpAddress);
    }

    private static async Task<string?> ReadLineAsync(NetworkStream stream, CancellationToken token)
    {
        var bytes = new List<byte>(64);
        var buf = new byte[1];
        while (true)
        {
            int n = await stream.ReadAsync(buf, token);
            if (n <= 0) break;
            if (buf[0] == (byte)'\n') break;
            if (buf[0] != (byte)'\r') bytes.Add(buf[0]);
        }
        return Encoding.UTF8.GetString(bytes.ToArray());
    }
}
