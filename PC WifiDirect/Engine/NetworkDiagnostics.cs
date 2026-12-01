namespace TargetPC.Engine;

public sealed class DiagnosticsSnapshot
{
    public string LocalDeviceId { get; set; } = "";
    public string LocalDeviceName { get; set; } = "";
    public string TlsFingerprint { get; set; } = "";
    public TransferPolicyMode TransferMode { get; set; }
    public List<LocalInterfaceInfo> Interfaces { get; set; } = [];
    public List<string> HotspotHostGateways { get; set; } = [];
    public int DiscoveredPeerCount { get; set; }
    public Dictionary<string, List<PeerRoute>> RoutesByDevice { get; set; } = new();
    public List<TransferResumeRecord> ResumableTransfers { get; set; } = [];
}

public sealed class NetworkDiagnostics
{
    private readonly string _localDeviceId;
    private readonly string _localDeviceName;
    private readonly NetworkInterfaceDetector _ifDetector;
    private readonly DeviceRegistry _registry;
    private readonly SecurityManager _security;
    private readonly BandwidthController _bandwidth;
    private readonly TransferResumeManager _resumeManager;

    public NetworkDiagnostics(
        string localDeviceId,
        string localDeviceName,
        NetworkInterfaceDetector ifDetector,
        DeviceRegistry registry,
        SecurityManager security,
        BandwidthController bandwidth,
        TransferResumeManager resumeManager)
    {
        _localDeviceId = localDeviceId;
        _localDeviceName = localDeviceName;
        _ifDetector = ifDetector;
        _registry = registry;
        _security = security;
        _bandwidth = bandwidth;
        _resumeManager = resumeManager;
    }

    public Task<DiagnosticsSnapshot> CaptureAsync(CancellationToken token = default)
    {
        var peers = _registry.GetAllPeersSnapshot();
        var routeMap = new Dictionary<string, List<PeerRoute>>();
        foreach (var p in peers)
        {
            routeMap[p.DeviceId] = _registry.GetRoutesForDevice(p.DeviceId);
        }

        return Task.FromResult(new DiagnosticsSnapshot
        {
            LocalDeviceId = _localDeviceId,
            LocalDeviceName = _localDeviceName,
            TlsFingerprint = _security.LocalFingerprintSha256,
            TransferMode = _bandwidth.Mode,
            Interfaces = _ifDetector.GetActiveInterfaces(),
            HotspotHostGateways = _ifDetector.GetHotspotGatewayIps(),
            DiscoveredPeerCount = peers.Count,
            RoutesByDevice = routeMap,
            ResumableTransfers = _resumeManager.GetActiveOrPaused()
        });
    }
}
