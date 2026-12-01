using TargetPC.Models;

namespace TargetPC.Engine;

public sealed class DeviceRegistry
{
    private readonly object _lock = new();
    private readonly Dictionary<string, PeerDevice> _devices = new(StringComparer.OrdinalIgnoreCase);
    private readonly Dictionary<string, Dictionary<string, PeerRoute>> _routesByDevice = new(StringComparer.OrdinalIgnoreCase);

    public event Action? RegistryChanged;

    public void LoadInitial(IEnumerable<PeerDevice> initialPeers)
    {
        lock (_lock)
        {
            foreach (var p in initialPeers)
            {
                if (string.IsNullOrWhiteSpace(p.DeviceId)) continue;
                p.IsOnline = false;
                _devices[p.DeviceId] = p;
                if (!string.IsNullOrWhiteSpace(p.IpAddress))
                {
                    UpsertRouteLocked(p.DeviceId, p.IpAddress, "", TransportType.SameWifiLan, ProtocolConstants.FilePort, p.LastSeenMs, isReachable: false);
                }
            }
        }
    }

    public PeerDevice UpsertPeerAndRoute(
        string deviceId,
        string deviceName,
        string deviceType,
        string remoteIp,
        string localInterfaceIp,
        TransportType transport,
        bool receivingFiles,
        int filePort = ProtocolConstants.FilePort,
        IEnumerable<RouteAdvertiseEntry>? advertisedRoutes = null)
    {
        var now = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
        PeerDevice result;
        lock (_lock)
        {
            if (!_devices.TryGetValue(deviceId, out var existing))
            {
                existing = new PeerDevice
                {
                    DeviceId = deviceId,
                    DeviceName = string.IsNullOrWhiteSpace(deviceName) ? remoteIp : deviceName,
                    DeviceType = string.IsNullOrWhiteSpace(deviceType) ? "MOBILE" : deviceType,
                    IpAddress = remoteIp,
                    IsOnline = true,
                    ReceivingFiles = deviceType == "PC" || receivingFiles,
                    LastSeenMs = now
                };
                _devices[deviceId] = existing;
            }
            else
            {
                if (!string.IsNullOrWhiteSpace(deviceName)) existing.DeviceName = deviceName;
                if (!string.IsNullOrWhiteSpace(deviceType)) existing.DeviceType = deviceType;
                existing.IsOnline = true;
                existing.ReceivingFiles = existing.DeviceType == "PC" ? true : (receivingFiles || existing.ReceivingFiles);
                existing.LastSeenMs = Math.Max(existing.LastSeenMs, now);
            }

            if (!string.IsNullOrWhiteSpace(remoteIp))
            {
                UpsertRouteLocked(deviceId, remoteIp, localInterfaceIp, transport, filePort, now, isReachable: true);
            }

            if (advertisedRoutes != null)
            {
                foreach (var adv in advertisedRoutes)
                {
                    if (string.IsNullOrWhiteSpace(adv.IpAddress)) continue;
                    var t = Enum.TryParse<TransportType>(adv.Transport, true, out var parsed)
                        ? parsed
                        : TransportType.SameWifiLan;
                    UpsertRouteLocked(deviceId, adv.IpAddress, localInterfaceIp, t, filePort, now, isReachable: adv.IpAddress == remoteIp);
                }
            }

            var best = PickBestRouteLocked(deviceId);
            if (best != null) existing.IpAddress = best.IpAddress;
            result = existing;
        }
        RegistryChanged?.Invoke();
        return result;
    }

    public void UpdateRouteProbeResult(string deviceId, string ipAddress, bool reachable, double latencyMs, double estimatedMbps = 0, string? localIp = null, TransportType? transport = null)
    {
        var now = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
        lock (_lock)
        {
            if (!_routesByDevice.TryGetValue(deviceId, out var routes)) return;
            if (!routes.TryGetValue(ipAddress, out var route)) return;

            route.LastProbedMs = now;
            route.IsReachable = reachable;
            if (!string.IsNullOrWhiteSpace(localIp)) route.LocalInterfaceIp = localIp;
            if (transport.HasValue) route.Transport = transport.Value;

            if (reachable)
            {
                route.LatencyMs = latencyMs;
                if (estimatedMbps > 0) route.EstimatedThroughputMbps = estimatedMbps;
                route.FailureCount = 0;
                route.ConsecutiveSuccesses++;
                route.LastSeenMs = now;
            }
            else
            {
                route.FailureCount++;
                route.ConsecutiveSuccesses = 0;
            }

            if (_devices.TryGetValue(deviceId, out var peer))
            {
                var best = PickBestRouteLocked(deviceId);
                if (best != null) peer.IpAddress = best.IpAddress;
            }
        }
        RegistryChanged?.Invoke();
    }

    public List<PeerRoute> GetRoutesForDevice(string deviceId)
    {
        lock (_lock)
        {
            if (!_routesByDevice.TryGetValue(deviceId, out var routes)) return [];
            return routes.Values
                .OrderBy(ScoreRoute)
                .ToList();
        }
    }

    public PeerRoute? GetBestRoute(string deviceId)
    {
        lock (_lock) return PickBestRouteLocked(deviceId);
    }

    public PeerDevice? GetPeer(string deviceId)
    {
        lock (_lock) return _devices.TryGetValue(deviceId, out var p) ? p : null;
    }

    public List<PeerDevice> GetAllPeersSnapshot()
    {
        lock (_lock) return _devices.Values.ToList();
    }

    public bool MarkStaleOffline(long deviceTimeoutMs, long routeTimeoutMs)
    {
        var now = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
        bool changed = false;
        lock (_lock)
        {
            foreach (var p in _devices.Values)
            {
                if (p.IsOnline && now - p.LastSeenMs > deviceTimeoutMs)
                {
                    p.IsOnline = false;
                    p.ReceivingFiles = false;
                    changed = true;
                }
            }
            foreach (var (_, routes) in _routesByDevice)
            {
                foreach (var r in routes.Values)
                {
                    if (r.IsReachable && now - r.LastSeenMs > routeTimeoutMs)
                    {
                        r.IsReachable = false;
                        changed = true;
                    }
                }
            }
        }
        if (changed) RegistryChanged?.Invoke();
        return changed;
    }

    private void UpsertRouteLocked(
        string deviceId,
        string ip,
        string localIp,
        TransportType transport,
        int port,
        long seenMs,
        bool isReachable)
    {
        if (!_routesByDevice.TryGetValue(deviceId, out var map))
        {
            map = new Dictionary<string, PeerRoute>(StringComparer.OrdinalIgnoreCase);
            _routesByDevice[deviceId] = map;
        }

        if (!map.TryGetValue(ip, out var route))
        {
            route = new PeerRoute
            {
                DeviceId = deviceId,
                IpAddress = ip,
                LocalInterfaceIp = localIp,
                Transport = transport,
                Port = port,
                IsReachable = isReachable,
                LastSeenMs = seenMs
            };
            map[ip] = route;
        }
        else
        {
            if (!string.IsNullOrWhiteSpace(localIp)) route.LocalInterfaceIp = localIp;
            if (transport != TransportType.Unknown) route.Transport = transport;
            route.Port = port;
            route.LastSeenMs = Math.Max(route.LastSeenMs, seenMs);
            if (isReachable) route.IsReachable = true;
        }
    }

    private PeerRoute? PickBestRouteLocked(string deviceId)
    {
        if (!_routesByDevice.TryGetValue(deviceId, out var routes) || routes.Count == 0) return null;
        return routes.Values
            .OrderBy(r => r.IsReachable ? 0 : 1)
            .ThenBy(ScoreRoute)
            .FirstOrDefault();
    }

    private static double ScoreRoute(PeerRoute r)
    {
        // Lower score = preferred route. Combines priority (Ethernet=1..USB=5), latency, and stability penalties.
        double baseScore = r.Priority * 100.0;
        double latencyPenalty = r.LatencyMs < 10_000 ? Math.Min(r.LatencyMs, 200.0) * 0.5 : 50.0;
        double failurePenalty = r.FailureCount * 150.0;
        double stabilityBonus = Math.Min(r.ConsecutiveSuccesses, 10) * 2.0;
        return baseScore + latencyPenalty + failurePenalty - stabilityBonus;
    }
}
