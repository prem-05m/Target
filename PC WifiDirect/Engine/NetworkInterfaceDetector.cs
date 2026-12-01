using System.Diagnostics;
using System.IO;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;

namespace TargetPC.Engine;

public sealed class NetworkInterfaceDetector
{
    private static readonly string[] VirtualKeywords =
    [
        "tailscale", "wireguard", "zerotier", "vpn", "vethernet", "hyper-v",
        "wsl", "vmware", "virtualbox", "vbox", "loopback", "bluetooth",
        "tap-", "tun", "nordlynx", "proton", "mullvad", "docker", "hamachi",
        "wi-fi direct", "wifi direct", "wfd", "rndis", "remote ndis", "usb", "ncm", "tether"
    ];

    public static bool IsVirtualOrVpnAdapter(NetworkInterface ni, IPAddress addr, out bool isEthernetLinkLocal)
    {
        isEthernetLinkLocal = false;
        var name = $"{ni.Name} {ni.Description}".ToLowerInvariant();
        foreach (var kw in VirtualKeywords)
        {
            if (name.Contains(kw, StringComparison.Ordinal))
            {
                return true;
            }
        }

        var b = addr.GetAddressBytes();
        // CGNAT 100.64.0.0/10
        if (b[0] == 100 && b[1] >= 64 && b[1] <= 127) return true;
        // Exclude 192.168.49.x (Android Wi-Fi Direct subnet) from Windows adapters
        if (b[0] == 192 && b[1] == 168 && b[2] == 49) return true;

        // APIPA 169.254.0.0/16: reject on virtual/Wi-Fi, allow ONLY on physical Ethernet for direct cable PC<->PC
        if (b[0] == 169 && b[1] == 254)
        {
            if (IsPhysicalEthernet(ni))
            {
                isEthernetLinkLocal = true;
                return false;
            }
            return true;
        }

        return false;
    }

    private static bool IsPhysicalEthernet(NetworkInterface ni)
    {
        return ni.NetworkInterfaceType is NetworkInterfaceType.Ethernet
            or NetworkInterfaceType.GigabitEthernet
            or NetworkInterfaceType.FastEthernetT
            or NetworkInterfaceType.FastEthernetFx;
    }

    private static bool IsWifiStationAdapter(NetworkInterface ni)
    {
        if (ni.NetworkInterfaceType == NetworkInterfaceType.Wireless80211) return true;
        var name = $"{ni.Name} {ni.Description}".ToLowerInvariant();
        return !IsPhysicalEthernet(ni) &&
               (name.Contains("wi-fi", StringComparison.Ordinal) ||
                name.Contains("wifi", StringComparison.Ordinal) ||
                name.Contains("wlan", StringComparison.Ordinal));
    }

    public static TransportType ClassifyTransport(NetworkInterface ni, IPAddress addr)
    {
        var b = addr.GetAddressBytes();
        if (IsWifiStationAdapter(ni) &&
            ((b[0] == 192 && b[1] == 168 && b[2] == 137) || (b[0] == 192 && b[1] == 168 && b[2] == 43)))
        {
            return TransportType.PhoneHotspot;
        }
        if (IsPhysicalEthernet(ni)) return TransportType.Ethernet;
        return TransportType.SameWifiLan;
    }

    public List<LocalInterfaceInfo> GetActiveInterfaces()
    {
        var results = new List<LocalInterfaceInfo>();
        try
        {
            foreach (var ni in NetworkInterface.GetAllNetworkInterfaces())
            {
                if (ni.OperationalStatus != OperationalStatus.Up) continue;
                if (ni.NetworkInterfaceType == NetworkInterfaceType.Loopback) continue;

                var ipProps = ni.GetIPProperties();
                var gatewayIp = ipProps.GatewayAddresses
                    .Select(g => g.Address)
                    .FirstOrDefault(a => a.AddressFamily == AddressFamily.InterNetwork && !IPAddress.IsLoopback(a) && !a.Equals(IPAddress.Any))
                    ?.ToString() ?? "";

                foreach (var ua in ipProps.UnicastAddresses)
                {
                    if (ua.Address.AddressFamily != AddressFamily.InterNetwork || IPAddress.IsLoopback(ua.Address))
                        continue;

                    if (IsVirtualOrVpnAdapter(ni, ua.Address, out var isEthLinkLocal))
                        continue;

                    var transport = ClassifyTransport(ni, ua.Address);
                    var mask = ua.IPv4Mask?.ToString() ?? "255.255.255.0";
                    var bcast = ComputeBroadcastAddress(ua.Address, ua.IPv4Mask);

                    results.Add(new LocalInterfaceInfo
                    {
                        InterfaceId = ni.Id,
                        Name = ni.Name,
                        Description = ni.Description,
                        IpAddress = ua.Address.ToString(),
                        SubnetMask = mask,
                        BroadcastAddress = bcast,
                        GatewayAddress = gatewayIp,
                        Transport = transport,
                        LinkSpeedBps = ni.Speed,
                        HasInternetGateway = !string.IsNullOrWhiteSpace(gatewayIp) && transport != TransportType.WifiDirect,
                        IsLinkLocal = isEthLinkLocal
                    });
                }
            }
        }
        catch { }

        return results
            .OrderBy(i => i.IsLinkLocal ? 1 : 0)
            .ThenBy(i => i.Priority)
            .ThenByDescending(i => i.LinkSpeedBps)
            .ToList();
    }

    public LocalInterfaceInfo? FindBestInterfaceForTarget(string targetIp)
    {
        if (IPAddress.TryParse(targetIp, out var parsedTarget) && IPAddress.IsLoopback(parsedTarget))
            return null;
        if (IsTailscaleIp(targetIp))
            return null;

        var active = GetActiveInterfaces();
        if (active.Count == 0) return null;

        if (IPAddress.TryParse(targetIp, out var targetAddr))
        {
            // Exact subnet mask match first
            foreach (var iface in active)
            {
                if (IPAddress.TryParse(iface.IpAddress, out var localAddr) &&
                    IPAddress.TryParse(iface.SubnetMask, out var maskAddr) &&
                    IsInSameSubnet(localAddr, targetAddr, maskAddr))
                {
                    return iface;
                }
            }
        }

        var parts = targetIp.Split('.');
        if (parts.Length == 4)
        {
            var p3 = $"{parts[0]}.{parts[1]}.{parts[2]}.";
            var m3 = active.FirstOrDefault(i => i.IpAddress.StartsWith(p3, StringComparison.Ordinal));
            if (m3 != null) return m3;

            var p2 = $"{parts[0]}.{parts[1]}.";
            var m2 = active.FirstOrDefault(i => i.IpAddress.StartsWith(p2, StringComparison.Ordinal));
            if (m2 != null) return m2;
        }

        return active.FirstOrDefault(i => !i.IsLinkLocal) ?? active[0];
    }

    public List<LocalInterfaceInfo> GetHotspotConnectedWifiInterfaces()
    {
        return GetActiveInterfaces()
            .Where(i => i.Transport is TransportType.PhoneHotspot or TransportType.SameWifiLan &&
                        !i.IsLinkLocal &&
                        !string.IsNullOrWhiteSpace(i.GatewayAddress))
            .ToList();
    }

    public List<string> GetHotspotGatewayIps()
    {
        return GetHotspotConnectedWifiInterfaces()
            .Select(i => i.GatewayAddress)
            .Distinct(StringComparer.OrdinalIgnoreCase)
            .ToList();
    }

    /// <summary>
    /// Strict PC &lt;-&gt; Phone isolation: for any MOBILE peer, ONLY the Phone Hotspot Gateway IP
    /// directly serving a local Windows Wi-Fi adapter is allowed (e.g. Nothing 2a or M21 when
    /// Laptop Wi-Fi is connected to that phone's hotspot).
    /// Other phones on the same hotspot or on Ethernet/Home-Router/Tailscale are rejected.
    /// </summary>
    public bool IsAllowedMobileHotspotHost(string? remoteIp)
    {
        if (string.IsNullOrWhiteSpace(remoteIp) || IsTailscaleIp(remoteIp))
            return false;
        var cleanIp = remoteIp.Trim();
        return GetHotspotConnectedWifiInterfaces()
            .Any(i => string.Equals(i.GatewayAddress, cleanIp, StringComparison.OrdinalIgnoreCase));
    }

    public List<string> GetGatewayIpv4Addresses()
    {
        return GetHotspotGatewayIps();
    }

    public static bool IsInSameSubnet(IPAddress a, IPAddress b, IPAddress mask)
    {
        var ab = a.GetAddressBytes();
        var bb = b.GetAddressBytes();
        var mb = mask.GetAddressBytes();
        if (ab.Length != 4 || bb.Length != 4 || mb.Length != 4) return false;
        for (int i = 0; i < 4; i++)
        {
            if ((ab[i] & mb[i]) != (bb[i] & mb[i])) return false;
        }
        return true;
    }

    private static string ComputeBroadcastAddress(IPAddress ip, IPAddress? mask)
    {
        if (mask == null) return "255.255.255.255";
        var ipBytes = ip.GetAddressBytes();
        var maskBytes = mask.GetAddressBytes();
        if (ipBytes.Length != 4 || maskBytes.Length != 4) return "255.255.255.255";
        var bcast = new byte[4];
        for (int i = 0; i < 4; i++) bcast[i] = (byte)(ipBytes[i] | ~maskBytes[i]);
        return new IPAddress(bcast).ToString();
    }

    public static bool IsTailscaleIp(string? ip)
    {
        if (string.IsNullOrWhiteSpace(ip) || !IPAddress.TryParse(ip.Trim(), out var addr)) return false;
        if (addr.AddressFamily != AddressFamily.InterNetwork) return false;
        var b = addr.GetAddressBytes();
        return b[0] == 100 && b[1] >= 64 && b[1] <= 127;
    }

    public string? GetTailscaleIpv4Address()
    {
        try
        {
            foreach (var ni in NetworkInterface.GetAllNetworkInterfaces())
            {
                if (ni.OperationalStatus != OperationalStatus.Up) continue;
                var name = $"{ni.Name} {ni.Description}".ToLowerInvariant();
                foreach (var ua in ni.GetIPProperties().UnicastAddresses)
                {
                    if (ua.Address.AddressFamily == AddressFamily.InterNetwork)
                    {
                        var ip = ua.Address.ToString();
                        if (IsTailscaleIp(ip) && (name.Contains("tailscale") || name.Contains("wintun") || name.Contains("tun")))
                            return ip;
                    }
                }
            }
            foreach (var ni in NetworkInterface.GetAllNetworkInterfaces())
            {
                if (ni.OperationalStatus != OperationalStatus.Up) continue;
                foreach (var ua in ni.GetIPProperties().UnicastAddresses)
                {
                    if (ua.Address.AddressFamily == AddressFamily.InterNetwork && IsTailscaleIp(ua.Address.ToString()))
                        return ua.Address.ToString();
                }
            }
        }
        catch { }
        return null;
    }

    public async Task<List<string>> GetTailscalePeerIpv4sAsync(CancellationToken token = default)
    {
        var result = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        try
        {
            var exe = ResolveTailscaleExecutable();
            if (exe == null) return [];

            var psi = new ProcessStartInfo
            {
                FileName = exe,
                Arguments = "status --json",
                RedirectStandardOutput = true,
                RedirectStandardError = true,
                UseShellExecute = false,
                CreateNoWindow = true
            };
            using var proc = Process.Start(psi);
            if (proc == null) return [];
            using var timeoutCts = CancellationTokenSource.CreateLinkedTokenSource(token);
            timeoutCts.CancelAfter(2500);
            var json = await proc.StandardOutput.ReadToEndAsync(timeoutCts.Token);
            await proc.WaitForExitAsync(timeoutCts.Token);

            if (string.IsNullOrWhiteSpace(json)) return [];
            using var doc = System.Text.Json.JsonDocument.Parse(json);
            if (doc.RootElement.TryGetProperty("Peer", out var peersEl) && peersEl.ValueKind == System.Text.Json.JsonValueKind.Object)
            {
                foreach (var prop in peersEl.EnumerateObject())
                {
                    var peerObj = prop.Value;
                    bool online = !peerObj.TryGetProperty("Online", out var onEl) || onEl.ValueKind != System.Text.Json.JsonValueKind.False;
                    if (!online) continue;
                    if (peerObj.TryGetProperty("TailscaleIPs", out var ipsEl) && ipsEl.ValueKind == System.Text.Json.JsonValueKind.Array)
                    {
                        foreach (var ipEl in ipsEl.EnumerateArray())
                        {
                            var ip = ipEl.GetString();
                            if (IsTailscaleIp(ip)) result.Add(ip!);
                        }
                    }
                }
            }
        }
        catch { }
        return result.ToList();
    }

    public static string? ResolveTailscaleExecutable()
    {
        var pathEnv = Environment.GetEnvironmentVariable("PATH") ?? "";
        foreach (var dir in pathEnv.Split(Path.PathSeparator, StringSplitOptions.RemoveEmptyEntries))
        {
            var candidate = Path.Combine(dir.Trim(), OperatingSystem.IsWindows() ? "tailscale.exe" : "tailscale");
            if (File.Exists(candidate)) return candidate;
        }
        var candidates = new[]
        {
            @"C:\Program Files\Tailscale\tailscale.exe",
            @"C:\Program Files (x86)\Tailscale\tailscale.exe"
        };
        return candidates.FirstOrDefault(File.Exists);
    }
}
