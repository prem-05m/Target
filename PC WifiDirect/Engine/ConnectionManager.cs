using System.IO;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Text;
using System.Text.Json;
using TargetPC.Models;

namespace TargetPC.Engine;

public sealed class ConnectionManager : IDisposable
{
    private readonly NetworkInterfaceDetector _ifDetector;
    private readonly DeviceRegistry _registry;
    private readonly RouteManager _routeManager;
    private readonly SecurityManager _security;
    private readonly BandwidthController _bandwidth;
    private readonly TransferResumeManager _resumeManager;
    private readonly TcpTransferEngine _transferEngine;
    private readonly NetworkDiagnostics _diagnostics;

    private readonly string _localDeviceId;
    private readonly string _localDeviceName;

    public ConnectionManager(string appDataDir, string localDeviceId, string localDeviceName)
    {
        _localDeviceId = localDeviceId;
        _localDeviceName = localDeviceName;

        _ifDetector = new NetworkInterfaceDetector();
        _registry = new DeviceRegistry();
        _routeManager = new RouteManager(_ifDetector, _registry);
        _security = new SecurityManager(appDataDir, localDeviceId);
        _bandwidth = new BandwidthController(_ifDetector);
        _resumeManager = new TransferResumeManager(appDataDir);
        _transferEngine = new TcpTransferEngine(
            localDeviceId, localDeviceName, _ifDetector, _routeManager,
            _security, _resumeManager, _bandwidth, _registry);
        _diagnostics = new NetworkDiagnostics(
            localDeviceId, localDeviceName, _ifDetector,
            _registry, _security, _bandwidth, _resumeManager);

        NetworkChange.NetworkAddressChanged += OnNetworkAddressChanged;
    }

    public NetworkInterfaceDetector Interfaces => _ifDetector;
    public DeviceRegistry Registry => _registry;
    public RouteManager Routes => _routeManager;
    public SecurityManager Security => _security;
    public BandwidthController Bandwidth => _bandwidth;
    public TransferResumeManager Resume => _resumeManager;
    public TcpTransferEngine Transfer => _transferEngine;
    public NetworkDiagnostics Diagnostics => _diagnostics;

    public event Action? NetworkEnvironmentChanged;

    private void OnNetworkAddressChanged(object? sender, EventArgs e)
    {
        NetworkEnvironmentChanged?.Invoke();
    }

    public DiscoveryBeaconV2 BuildDiscoveryBeacon(LocalInterfaceInfo? forInterface = null)
    {
        var active = _ifDetector.GetActiveInterfaces();
        var primary = forInterface?.IpAddress ?? active.FirstOrDefault()?.IpAddress ?? "";
        var advertisedIfaces = forInterface != null ? [forInterface] : active;
        return new DiscoveryBeaconV2
        {
            App = ProtocolConstants.AppTag,
            ProtocolVersion = ProtocolConstants.ProtocolVersion,
            DeviceId = _localDeviceId,
            DeviceName = _localDeviceName,
            DeviceType = "PC",
            IpAddress = primary,
            FilePort = ProtocolConstants.FilePort,
            ChatPort = ProtocolConstants.ChatPort,
            ReceivingFiles = true,
            TlsSupported = true,
            Fingerprint = _security.LocalFingerprintSha256,
            Routes = advertisedIfaces.Select(i => new RouteAdvertiseEntry
            {
                IpAddress = i.IpAddress,
                Transport = i.Transport.ToString(),
                Priority = i.Priority,
                LinkSpeedMbps = i.LinkSpeedBps > 0 ? i.LinkSpeedBps / 1_000_000 : 0
            }).ToList()
        };
    }

    public void BroadcastDiscoveryBeacons()
    {
        var active = _ifDetector.GetActiveInterfaces();

        foreach (var iface in active)
        {
            if (!IPAddress.TryParse(iface.IpAddress, out var localAddr)) continue;
            // On each interface, advertise ONLY that interface's own IP (prevents Ethernet IP leaking over Wi-Fi Hotspot!)
            var beacon = BuildDiscoveryBeacon(iface);
            var bytes = Encoding.UTF8.GetBytes(JsonSerializer.Serialize(beacon, ProtocolConstants.JsonOptions));
            var targets = new HashSet<string> { "255.255.255.255" };
            if (!string.IsNullOrWhiteSpace(iface.BroadcastAddress))
            {
                targets.Add(iface.BroadcastAddress);
            }
            // Also send unicast UDP directly to the Phone Hotspot gateway if Wi-Fi is connected to a hotspot
            if (!string.IsNullOrWhiteSpace(iface.GatewayAddress) &&
                iface.Transport is TransportType.PhoneHotspot or TransportType.SameWifiLan)
            {
                targets.Add(iface.GatewayAddress);
            }
            try
            {
                using var sender = new UdpClient(new IPEndPoint(localAddr, 0)) { EnableBroadcast = true };
                foreach (var host in targets)
                {
                    try { sender.Send(bytes, bytes.Length, host, ProtocolConstants.DiscoveryPort); }
                    catch { }
                }
            }
            catch { }
        }

        if (active.Count == 0)
        {
            try
            {
                var bytes = Encoding.UTF8.GetBytes(JsonSerializer.Serialize(BuildDiscoveryBeacon(), ProtocolConstants.JsonOptions));
                using var sender = new UdpClient { EnableBroadcast = true };
                sender.Send(bytes, bytes.Length, "255.255.255.255", ProtocolConstants.DiscoveryPort);
            }
            catch { }
        }
    }

    public PeerDevice HandleDiscoveryBeacon(string rawJson, string remoteIp)
    {
        var beacon = JsonSerializer.Deserialize<DiscoveryBeaconV2>(rawJson, ProtocolConstants.JsonOptions)
            ?? throw new InvalidDataException("Invalid beacon");

        if (beacon.App != ProtocolConstants.AppTag ||
            string.IsNullOrWhiteSpace(beacon.DeviceId) ||
            beacon.DeviceId == _localDeviceId)
        {
            throw new InvalidOperationException("Ignored self or foreign beacon");
        }

        var peerType = string.IsNullOrWhiteSpace(beacon.DeviceType) ? "MOBILE" : beacon.DeviceType;
        var resolvedIp = string.IsNullOrWhiteSpace(remoteIp) ? beacon.IpAddress : remoteIp;
        if (!string.Equals(peerType, "PC", StringComparison.OrdinalIgnoreCase) &&
            !_ifDetector.IsAllowedMobileHotspotHost(resolvedIp))
        {
            throw new InvalidOperationException($"Ignored non-hotspot mobile beacon from {resolvedIp}");
        }

        var localIface = _ifDetector.FindBestInterfaceForTarget(resolvedIp);
        var transport = localIface?.Transport ?? TransportType.SameWifiLan;
        if (!string.Equals(peerType, "PC", StringComparison.OrdinalIgnoreCase))
        {
            transport = TransportType.PhoneHotspot;
        }

        var safeRoutes = string.Equals(peerType, "PC", StringComparison.OrdinalIgnoreCase)
            ? beacon.Routes
            : [];

        var peer = _registry.UpsertPeerAndRoute(
            beacon.DeviceId,
            beacon.DeviceName,
            peerType,
            resolvedIp,
            localIface?.IpAddress ?? "",
            transport,
            beacon.ReceivingFiles,
            beacon.FilePort > 0 ? beacon.FilePort : ProtocolConstants.FilePort,
            safeRoutes);

        return peer;
    }

    public async Task<PeerRoute?> ResolveBestRouteAsync(string deviceId, CancellationToken token = default)
    {
        return await _routeManager.SelectBestReachableRouteAsync(deviceId, ProtocolConstants.FilePort, token);
    }

    public void Dispose()
    {
        NetworkChange.NetworkAddressChanged -= OnNetworkAddressChanged;
    }
}
