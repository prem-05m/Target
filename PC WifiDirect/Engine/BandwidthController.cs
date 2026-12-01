using System.Diagnostics;

namespace TargetPC.Engine;

public sealed class BandwidthStrategyReport
{
    public TransferPolicyMode Mode { get; set; }
    public bool IsTransferIsolatedFromInternet { get; set; }
    public double EffectiveCapMbps { get; set; }
    public int RecommendedBufferBytes { get; set; }
    public string Explanation { get; set; } = "";
}

public sealed class BandwidthController
{
    private readonly NetworkInterfaceDetector _ifDetector;
    private readonly object _lock = new();
    private TransferPolicyMode _mode = TransferPolicyMode.MaximumSpeed;
    private double _customInternetSafeCapMbps = 12.0; // Default ~1.5 MB/s ceiling when sharing Wi-Fi radio

    private long _windowStartTicks = Stopwatch.GetTimestamp();
    private long _windowBytes;

    public BandwidthController(NetworkInterfaceDetector ifDetector)
    {
        _ifDetector = ifDetector;
    }

    public TransferPolicyMode Mode
    {
        get { lock (_lock) return _mode; }
        set { lock (_lock) _mode = value; }
    }

    public double CustomInternetSafeCapMbps
    {
        get { lock (_lock) return _customInternetSafeCapMbps; }
        set { lock (_lock) _customInternetSafeCapMbps = Math.Clamp(value, 1.0, 500.0); }
    }

    public bool IsTransferIsolatedFromInternet(string? localTransferIp)
    {
        if (string.IsNullOrWhiteSpace(localTransferIp)) return false;
        var active = _ifDetector.GetActiveInterfaces();
        var transferIface = active.FirstOrDefault(i => i.IpAddress == localTransferIp);
        if (transferIface == null) return false;

        if (transferIface.Transport == TransportType.PhoneHotspot)
        {
            return active.Any(i => i.IpAddress != localTransferIp && i.HasInternetGateway);
        }

        // Isolated if transfer runs over Wi-Fi (e.g. Phone Hotspot) while Ethernet (Fiber) owns internet
        if (transferIface.Transport == TransportType.SameWifiLan &&
            active.Any(i => i.IpAddress != localTransferIp && i.Transport == TransportType.Ethernet && i.HasInternetGateway))
        {
            return true;
        }

        // Isolated if another operational interface owns the internet gateway and transfer interface has no gateway
        if (!transferIface.HasInternetGateway && active.Any(i => i.IpAddress != localTransferIp && i.HasInternetGateway))
        {
            return true;
        }

        return false;
    }

    public BandwidthStrategyReport GetEffectiveStrategy(string? localTransferIp, TransportType transport)
    {
        var mode = Mode;
        var isolated = IsTransferIsolatedFromInternet(localTransferIp);
        var capMbps = GetEffectiveCapMbps(mode, isolated, transport);
        var bufferSize = mode switch
        {
            TransferPolicyMode.MaximumSpeed => ProtocolConstants.Buffer1Mb,
            TransferPolicyMode.Balanced => isolated ? ProtocolConstants.Buffer1Mb : ProtocolConstants.Buffer512Kb,
            TransferPolicyMode.InternetSafe => isolated ? ProtocolConstants.Buffer512Kb : ProtocolConstants.Buffer256Kb,
            _ => ProtocolConstants.Buffer512Kb
        };

        var explanation = isolated
            ? $"Dedicated interface ({transport}) isolated from internet interface; full local speed allowed."
            : mode switch
            {
                TransferPolicyMode.MaximumSpeed => "Shared interface: Maximum Speed mode (no artificial pacing).",
                TransferPolicyMode.Balanced => $"Shared interface: Balanced pacing (~{capMbps:F0} Mbps soft cap) to preserve browsing headroom.",
                TransferPolicyMode.InternetSafe => $"Shared interface: Internet-Safe pacing (~{capMbps:F1} Mbps cap). Note: shared Wi-Fi radio airtime cannot guarantee zero internet impact.",
                _ => ""
            };

        return new BandwidthStrategyReport
        {
            Mode = mode,
            IsTransferIsolatedFromInternet = isolated,
            EffectiveCapMbps = capMbps,
            RecommendedBufferBytes = bufferSize,
            Explanation = explanation
        };
    }

    public double GetEffectiveCapMbps(TransferPolicyMode mode, bool isolated, TransportType transport)
    {
        if (isolated || mode == TransferPolicyMode.MaximumSpeed) return 0; // 0 = unlimited
        return mode switch
        {
            TransferPolicyMode.Balanced => transport == TransportType.Ethernet ? 350.0 : 80.0,
            TransferPolicyMode.InternetSafe => CustomInternetSafeCapMbps,
            _ => 0
        };
    }

    public async Task ThrottleIfNeededAsync(int bytesJustProcessed, string? localTransferIp, TransportType transport, CancellationToken token)
    {
        var mode = Mode;
        if (mode == TransferPolicyMode.MaximumSpeed) return;
        if (IsTransferIsolatedFromInternet(localTransferIp)) return;

        var capMbps = GetEffectiveCapMbps(mode, false, transport);
        if (capMbps <= 0) return;

        var maxBytesPerSec = capMbps * 1_000_000.0 / 8.0;
        TimeSpan? delay = null;

        lock (_lock)
        {
            var now = Stopwatch.GetTimestamp();
            var elapsedSec = (now - _windowStartTicks) / (double)Stopwatch.Frequency;
            if (elapsedSec >= 0.25)
            {
                _windowStartTicks = now;
                _windowBytes = bytesJustProcessed;
                return;
            }

            _windowBytes += bytesJustProcessed;
            var expectedSec = _windowBytes / maxBytesPerSec;
            if (expectedSec > elapsedSec)
            {
                var waitMs = Math.Clamp((expectedSec - elapsedSec) * 1000.0, 1.0, 200.0);
                delay = TimeSpan.FromMilliseconds(waitMs);
            }
        }

        if (delay.HasValue)
        {
            await Task.Delay(delay.Value, token);
        }
    }
}
