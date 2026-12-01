using System.Text.Json;

namespace TargetPC.Engine;

public enum TransportType
{
    Ethernet = 1,
    WifiDirect = 2,
    SameWifiLan = 3,
    PhoneHotspot = 4,
    Unknown = 99
}

public enum TransferPolicyMode
{
    MaximumSpeed = 0,
    Balanced = 1,
    InternetSafe = 2
}

public enum TransferJobState
{
    Queued,
    InProgress,
    Paused,
    Completed,
    Failed,
    Cancelled
}

public static class ProtocolConstants
{
    public const int ProtocolVersion = 2;
    public const int FilePort = 8778;
    public const int ChatPort = 8779;
    public const int DiscoveryPort = 8780;
    public const string AppTag = "TARGET_SHARE";

    public const int Buffer256Kb = 256 * 1024;
    public const int Buffer512Kb = 512 * 1024;
    public const int Buffer1Mb = 1024 * 1024;
    public const int Buffer2Mb = 2 * 1024 * 1024;

    public static readonly JsonSerializerOptions JsonOptions = new()
    {
        PropertyNamingPolicy = JsonNamingPolicy.CamelCase,
        PropertyNameCaseInsensitive = true
    };
}

public sealed class LocalInterfaceInfo
{
    public string InterfaceId { get; set; } = "";
    public string Name { get; set; } = "";
    public string Description { get; set; } = "";
    public string IpAddress { get; set; } = "";
    public string SubnetMask { get; set; } = "";
    public string BroadcastAddress { get; set; } = "";
    public string GatewayAddress { get; set; } = "";
    public TransportType Transport { get; set; } = TransportType.Unknown;
    public int Priority => (int)Transport;
    public long LinkSpeedBps { get; set; }
    public bool HasInternetGateway { get; set; }
    public bool IsLinkLocal { get; set; }
}

public sealed class RouteAdvertiseEntry
{
    public string IpAddress { get; set; } = "";
    public string Transport { get; set; } = "SameWifiLan";
    public int Priority { get; set; } = 3;
    public long LinkSpeedMbps { get; set; }
}

public sealed class PeerRoute
{
    public string DeviceId { get; set; } = "";
    public string IpAddress { get; set; } = "";
    public string LocalInterfaceIp { get; set; } = "";
    public TransportType Transport { get; set; } = TransportType.SameWifiLan;
    public int Priority => (int)Transport;
    public int Port { get; set; } = ProtocolConstants.FilePort;
    public double LatencyMs { get; set; } = double.MaxValue;
    public double EstimatedThroughputMbps { get; set; }
    public bool IsReachable { get; set; }
    public bool SecurityVerified { get; set; }
    public int FailureCount { get; set; }
    public int ConsecutiveSuccesses { get; set; }
    public long LastSeenMs { get; set; }
    public long LastProbedMs { get; set; }
}

public sealed class DiscoveryBeaconV2
{
    public string App { get; set; } = ProtocolConstants.AppTag;
    public int ProtocolVersion { get; set; } = ProtocolConstants.ProtocolVersion;
    public string DeviceId { get; set; } = "";
    public string DeviceName { get; set; } = "";
    public string DeviceType { get; set; } = "PC";
    public string IpAddress { get; set; } = "";
    public int FilePort { get; set; } = ProtocolConstants.FilePort;
    public int ChatPort { get; set; } = ProtocolConstants.ChatPort;
    public bool ReceivingFiles { get; set; } = true;
    public bool TlsSupported { get; set; } = true;
    public string Fingerprint { get; set; } = "";
    public List<string> Capabilities { get; set; } = ["TLS_V2", "SHA256", "RESUME_V2", "FOLDER_V2"];
    public List<RouteAdvertiseEntry> Routes { get; set; } = [];
}

public sealed class FileTransferHeaderV2
{
    public int ProtocolVersion { get; set; } = ProtocolConstants.ProtocolVersion;
    public string TransferId { get; set; } = "";
    public string FileId { get; set; } = "";
    public string FileName { get; set; } = "";
    public string RelativePath { get; set; } = "";
    public long TotalSize { get; set; }
    public int ChunkSize { get; set; } = ProtocolConstants.Buffer512Kb;
    public string Sha256 { get; set; } = "";
    public string SenderDeviceId { get; set; } = "";
    public string SenderDeviceName { get; set; } = "";
    public string ConnectionType { get; set; } = "SameWifiLan";
    public int BatchIndex { get; set; }
    public int BatchTotal { get; set; } = 1;
    public long BatchTotalBytes { get; set; }
}

public sealed class FileOffsetResponseV2
{
    public int ProtocolVersion { get; set; } = ProtocolConstants.ProtocolVersion;
    public string TransferId { get; set; } = "";
    public string FileId { get; set; } = "";
    public long ResumeOffset { get; set; }
    public string PartialSha256 { get; set; } = "";
    public string DeviceName { get; set; } = "";
    public bool Accepted { get; set; } = true;
    public string Error { get; set; } = "";
}

public sealed class FileDoneAckV2
{
    public int ProtocolVersion { get; set; } = ProtocolConstants.ProtocolVersion;
    public string TransferId { get; set; } = "";
    public string FileId { get; set; } = "";
    public bool Verified { get; set; }
    public string ReceivedSha256 { get; set; } = "";
    public long BytesReceived { get; set; }
    public string Error { get; set; } = "";
}

public sealed class TransferResumeRecord
{
    public string TransferId { get; set; } = "";
    public string FileId { get; set; } = "";
    public string PeerDeviceId { get; set; } = "";
    public string FileName { get; set; } = "";
    public string RelativePath { get; set; } = "";
    public string SourcePath { get; set; } = "";
    public string PartialFilePath { get; set; } = "";
    public long TotalSize { get; set; }
    public long TransferredBytes { get; set; }
    public long ChunkOffset { get; set; }
    public int ChunkSize { get; set; } = ProtocolConstants.Buffer512Kb;
    public string FileHash { get; set; } = "";
    public TransferJobState State { get; set; } = TransferJobState.Queued;
    public long UpdatedAtUtcMs { get; set; }
}

public sealed class TrustedPeerRecord
{
    public string DeviceId { get; set; } = "";
    public string DeviceName { get; set; } = "";
    public string DeviceType { get; set; } = "MOBILE";
    public string FingerprintSha256 { get; set; } = "";
    public string SharedSecretHex { get; set; } = "";
    public bool RequireTls { get; set; } = true;
    public long PairedAtUtcMs { get; set; }
    public long LastAuthenticatedUtcMs { get; set; }
}

public sealed class BufferBenchmarkResult
{
    public int BufferSizeBytes { get; set; }
    public double ThroughputMBps { get; set; }
    public long ElapsedMs { get; set; }
}
