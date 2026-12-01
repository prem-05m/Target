using System.Diagnostics;
using System.IO;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Text;
using System.Text.Json;
using TargetPC.Engine;
using TargetPC.Models;
using TransportType = TargetPC.Engine.TransportType;

namespace TargetPC.Services;

public class TargetNetworkService : IDisposable
{
    public const int FilePort = 8778;
    public const int ChatPort = 8779;
    public const int DiscoveryPort = 8780;
    private const int BufferSize = 262144; // 256 KB buffer for full Wi-Fi speed

    private static readonly JsonSerializerOptions JsonOpts = new()
    {
        PropertyNamingPolicy = JsonNamingPolicy.CamelCase,
        PropertyNameCaseInsensitive = true
    };

    private readonly string _appDataDir;
    private readonly string _audioDir;
    private readonly string _mediaDir;
    private readonly string _peersFile;
    private readonly string _messagesFile;
    private readonly string _historyFile;
    private readonly string _settingsFile;
    private readonly string _downloadsDir;
    private readonly object _storeLock = new();
    private readonly HashSet<string> _syncInFlight = new();

    private readonly Dictionary<string, PeerDevice> _peers = new();
    private readonly List<ChatMessage> _messages = new();
    private readonly List<TransferLogEntry> _history = new();
    private AppSaveSettings _saveSettings = new();

    private CancellationTokenSource? _cts;
    private TcpListener? _fileListener;
    private TcpListener? _chatListener;
    private UdpClient? _udpListener;
    private readonly ConnectionManager _engine;

    public ConnectionManager Engine => _engine;
    public string LocalDeviceId { get; }
    public string LocalDeviceName { get; }
    public string DownloadsFolder
    {
        get => GetEffectiveSaveFolder();
        set => UpdateSaveSettings("CUSTOM", value);
    }
    public string LocalIp => GetLocalIpv4Addresses().FirstOrDefault() ?? "127.0.0.1";
    public int ActiveFilePort => FilePort;
    public int ActiveChatPort => ChatPort;
    public Func<string, string, Task<string?>>? AskSaveFolderAsync { get; set; }

    public event Action? PeersUpdated;
    public event Action<ChatMessage>? MessageReceived;
    public event Action<string>? MessageStatusChanged;
    public event Action<string, int, double, bool>? TransferProgress; // fileName, percent, speedMBps, isSend
    public event Action<string, long, long, double, bool>? TransferSessionProgress; // fileName, transferredBytes, totalBytes, bytesPerSec, isSend
    public event Action<TransferLogEntry>? TransferCompleted;
    public event Action<string>? StatusMessage;

    public TargetNetworkService()
    {
        _appDataDir = Path.Combine(
            Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
            "TargetPC");
        _audioDir = Path.Combine(_appDataDir, "chat_audio");
        _mediaDir = Path.Combine(_appDataDir, "chat_media");
        _peersFile = Path.Combine(_appDataDir, "peers.json");
        _messagesFile = Path.Combine(_appDataDir, "messages.json");
        _historyFile = Path.Combine(_appDataDir, "history.json");
        _settingsFile = Path.Combine(_appDataDir, "settings.json");
        _downloadsDir = Path.Combine(
            Environment.GetFolderPath(Environment.SpecialFolder.UserProfile),
            "Downloads",
            "Target");

        Directory.CreateDirectory(_appDataDir);
        Directory.CreateDirectory(_audioDir);
        Directory.CreateDirectory(_mediaDir);
        Directory.CreateDirectory(_downloadsDir);

        var idFile = Path.Combine(_appDataDir, "device_id.txt");
        if (File.Exists(idFile))
        {
            LocalDeviceId = File.ReadAllText(idFile).Trim();
        }
        else
        {
            LocalDeviceId = "PC-" + Guid.NewGuid().ToString("N")[..12].ToUpperInvariant();
            File.WriteAllText(idFile, LocalDeviceId);
        }

        LocalDeviceName = $"{Environment.MachineName} (PC)";
        LoadStore();

        _engine = new ConnectionManager(_appDataDir, LocalDeviceId, LocalDeviceName);
        lock (_storeLock)
        {
            _engine.Registry.LoadInitial(_peers.Values);
        }
        _engine.Transfer.GetSaveModeFunc = GetSaveMode;
        _engine.Transfer.GetEffectiveSaveFolderFunc = GetEffectiveSaveFolder;
        _engine.Transfer.GetDownloadsStagingDirFunc = () => Path.Combine(_downloadsDir, "._staging");
        _engine.Transfer.AskSaveFolderAsync = async (fileName, senderName) =>
            AskSaveFolderAsync != null ? await AskSaveFolderAsync(fileName, senderName) : null;
        _engine.Transfer.TransferProgress += (f, p, s, isSend) => TransferProgress?.Invoke(f, p, s, isSend);
        _engine.Transfer.TransferSessionProgress += (f, t, tot, bps, isSend) => TransferSessionProgress?.Invoke(f, t, tot, bps, isSend);
        _engine.Transfer.TransferCompleted += RecordHistory;
        _engine.Transfer.StatusMessage += msg => StatusMessage?.Invoke(msg);
        _engine.NetworkEnvironmentChanged += TriggerDiscovery;
    }

    public void Start()
    {
        if (_cts != null) return;
        _cts = new CancellationTokenSource();
        var token = _cts.Token;

        Task.Run(() => RunFileServerLoop(token), token);
        Task.Run(() => RunChatServerLoop(token), token);
        Task.Run(() => RunUdpDiscoveryLoop(token), token);
        Task.Run(() => RunBeaconAndWatchdogLoop(token), token);
        TriggerDiscovery();
    }

    public void Stop()
    {
        _cts?.Cancel();
        try { _fileListener?.Stop(); } catch { }
        try { _chatListener?.Stop(); } catch { }
        try { _udpListener?.Close(); } catch { }
        try { _engine.Transfer.CancelActiveTransfers(); } catch { }
        _cts = null;
    }

    public void Dispose()
    {
        Stop();
        _engine.Dispose();
    }

    public TransferPolicyMode GetTransferMode() => _engine.Bandwidth.Mode;
    public void SetTransferMode(TransferPolicyMode mode) => _engine.Bandwidth.Mode = mode;
    public void SetInternetSafeCapMbps(double mbps) => _engine.Bandwidth.CustomInternetSafeCapMbps = mbps;
    public List<PeerRoute> GetRoutesForPeer(string deviceId) => _engine.Registry.GetRoutesForDevice(deviceId);
    public Task<PeerRoute?> SelectBestRouteForPeerAsync(string deviceId) => _engine.ResolveBestRouteAsync(deviceId);
    public Task<DiagnosticsSnapshot> GetDiagnosticsAsync() => _engine.Diagnostics.CaptureAsync();
    public List<BufferBenchmarkResult> BenchmarkBuffers() => _engine.Transfer.BenchmarkDiskAndMemoryBuffers();
    public void PauseTransfers() => _engine.Transfer.PauseActiveTransfers();
    public void ResumeTransfers() => _engine.Transfer.ResumeActiveTransfers();
    public void CancelTransfers() => _engine.Transfer.CancelActiveTransfers();

    public string GetSaveMode()
    {
        lock (_storeLock) return _saveSettings.SaveMode;
    }

    public string GetCustomSaveFolder()
    {
        lock (_storeLock) return _saveSettings.CustomSaveFolder;
    }

    public string GetEffectiveSaveFolder()
    {
        lock (_storeLock)
        {
            if (_saveSettings.SaveMode == "CUSTOM" &&
                !string.IsNullOrWhiteSpace(_saveSettings.CustomSaveFolder) &&
                Directory.Exists(_saveSettings.CustomSaveFolder))
            {
                return _saveSettings.CustomSaveFolder;
            }
            return _downloadsDir;
        }
    }

    public string GetSaveSummary()
    {
        lock (_storeLock)
        {
            return _saveSettings.SaveMode switch
            {
                "ASK" => "Ask every time",
                "CUSTOM" when !string.IsNullOrWhiteSpace(_saveSettings.CustomSaveFolder) => $"Locate ({_saveSettings.CustomSaveFolder})",
                _ => $"Default ({_downloadsDir})"
            };
        }
    }

    public void UpdateSaveSettings(string mode, string customFolder = "")
    {
        lock (_storeLock)
        {
            _saveSettings.SaveMode = mode is "ASK" or "CUSTOM" ? mode : "DEFAULT";
            if (!string.IsNullOrWhiteSpace(customFolder))
            {
                _saveSettings.CustomSaveFolder = customFolder.Trim();
            }
            SaveSettings();
        }
    }

    public List<string> GetLocalIpv4Addresses()
    {
        return _engine.Interfaces.GetActiveInterfaces()
            .Select(i => i.IpAddress)
            .Distinct()
            .ToList();
    }

    private TcpClient CreateBoundTcpClient(string targetIp)
    {
        return _engine.Routes.CreateBoundTcpClient(targetIp);
    }

    public async Task<bool> ProbeFilePortAsync(string targetIp, int timeoutMs = 1100)
    {
        return await _engine.Routes.ProbePortAsync(targetIp, FilePort, timeoutMs);
    }

    private List<string> GetGatewayIpv4Addresses()
    {
        return _engine.Interfaces.GetGatewayIpv4Addresses();
    }

    public List<PeerDevice> GetAllPeers()
    {
        lock (_storeLock)
        {
            return _peers.Values
                .Select(p =>
                {
                    var lastMsg = _messages
                        .Where(m => m.ConversationId == p.DeviceId)
                        .OrderByDescending(m => m.Timestamp)
                        .FirstOrDefault();
                    var preview = lastMsg == null
                        ? "Tap to start chatting"
                        : lastMsg.IsDeletedForAll
                            ? "🚫 This message was deleted"
                            : lastMsg.ContentType switch
                            {
                                "AUDIO" => "🎤 Voice message",
                                "GIF" => "🎞️ GIF",
                                "STICKER" => "✨ Sticker",
                                _ => (lastMsg.Text ?? "").Replace('\n', ' ').Trim()
                            };
                    var timeStr = lastMsg == null
                        ? ""
                        : FormatChatListTime(lastMsg.Timestamp);
                    var activityMs = lastMsg?.Timestamp ?? p.LastSeenMs;

                    var hasLocalLanIp = !string.IsNullOrWhiteSpace(p.IpAddress) && !NetworkInterfaceDetector.IsTailscaleIp(p.IpAddress);
                    var canTransferFiles = hasLocalLanIp &&
                        (p.DeviceType == "PC" ? p.IsOnline : (p.IsOnline && _engine.Interfaces.IsAllowedMobileHotspotHost(p.IpAddress)));
                    return new PeerDevice
                    {
                        DeviceId = p.DeviceId,
                        DeviceName = p.DeviceName,
                        DeviceType = p.DeviceType,
                        IpAddress = (p.DeviceType == "PC" || _engine.Interfaces.IsAllowedMobileHotspotHost(p.IpAddress)) ? p.IpAddress : "",
                        TailscaleIp = p.TailscaleIp,
                        IsOnline = p.IsOnline && (p.DeviceType == "PC" || _engine.Interfaces.IsAllowedMobileHotspotHost(p.IpAddress) || !string.IsNullOrWhiteSpace(p.TailscaleIp)),
                        ReceivingFiles = canTransferFiles && (p.DeviceType == "PC" || p.ReceivingFiles),
                        LastSeenMs = p.LastSeenMs,
                        UnreadCount = p.UnreadCount,
                        LastMessagePreview = preview,
                        LastMessageTime = timeStr,
                        LastActivityMs = activityMs
                    };
                })
                .OrderByDescending(p => p.IsOnline)
                .ThenByDescending(p => p.LastActivityMs)
                .ToList();
        }
    }

    private static string FormatChatListTime(long timestampMs)
    {
        var dt = DateTimeOffset.FromUnixTimeMilliseconds(timestampMs).LocalDateTime;
        if (dt.Date == DateTime.Today) return dt.ToString("hh:mm tt");
        if (dt.Date == DateTime.Today.AddDays(-1)) return "Yesterday";
        return dt.ToString("dd/MM/yy");
    }

    public List<ChatMessage> GetMessages(string conversationId)
    {
        lock (_storeLock)
        {
            var list = _messages
                .Where(m => m.ConversationId == conversationId)
                .OrderBy(m => m.Timestamp)
                .ToList();
            DateTime? prevDate = null;
            foreach (var m in list)
            {
                var localDate = DateTimeOffset.FromUnixTimeMilliseconds(m.Timestamp).LocalDateTime.Date;
                if (prevDate != localDate)
                {
                    if (localDate == DateTime.Today) m.DateHeaderText = "Today";
                    else if (localDate == DateTime.Today.AddDays(-1)) m.DateHeaderText = "Yesterday";
                    else m.DateHeaderText = localDate.ToString("dd MMM yyyy");
                    prevDate = localDate;
                }
                else
                {
                    m.DateHeaderText = "";
                }
            }
            return list;
        }
    }

    public void MarkConversationRead(string conversationId)
    {
        bool changed = false;
        List<string> readIds = [];
        string? peerIp = null;
        lock (_storeLock)
        {
            if (_peers.TryGetValue(conversationId, out var p))
            {
                peerIp = p.IpAddress;
                if (p.UnreadCount != 0)
                {
                    p.UnreadCount = 0;
                    SavePeers();
                    changed = true;
                }
            }
            foreach (var m in _messages.Where(x => !x.IsFromMe && x.ConversationId == conversationId && x.Status != MessageDeliveryStatus.READ))
            {
                m.Status = MessageDeliveryStatus.READ;
                readIds.Add(m.MessageId);
                changed = true;
            }
            if (readIds.Count > 0) SaveMessages();
        }
        if (readIds.Count > 0)
        {
            var pkt = new WirePacket
            {
                PacketType = "CHAT_READ",
                SenderId = LocalDeviceId,
                TargetId = conversationId,
                TargetMessageIds = readIds,
                Timestamp = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds()
            };
            _ = SendRawPacketForPeerAsync(conversationId, pkt);
        }
        if (changed)
        {
            PeersUpdated?.Invoke();
        }
    }

    public void EditAndSyncMessage(string conversationId, string messageId, string newText)
    {
        lock (_storeLock)
        {
            var msg = _messages.FirstOrDefault(m => m.MessageId == messageId);
            if (msg == null || msg.IsDeletedForAll) return;
            msg.Text = newText;
            msg.IsEdited = true;
            SaveMessages();
        }
        MessageStatusChanged?.Invoke(conversationId);
        _ = SendRawPacketForPeerAsync(conversationId, new WirePacket
        {
            PacketType = "CHAT_EDIT",
            MessageId = messageId,
            SenderId = LocalDeviceId,
            TargetId = conversationId,
            Text = newText,
            Timestamp = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds()
        });
    }

    public void DeleteMessageForMe(string messageId)
    {
        string? convId = null;
        lock (_storeLock)
        {
            var msg = _messages.FirstOrDefault(m => m.MessageId == messageId);
            if (msg != null)
            {
                convId = msg.ConversationId;
                _messages.Remove(msg);
                SaveMessages();
            }
        }
        if (convId != null) MessageStatusChanged?.Invoke(convId);
    }

    public void DeleteMessageForEveryone(string conversationId, string messageId)
    {
        lock (_storeLock)
        {
            var msg = _messages.FirstOrDefault(m => m.MessageId == messageId);
            if (msg == null) return;
            msg.ContentType = "TEXT";
            msg.Text = "This message was deleted";
            msg.AudioFilePath = null;
            msg.MediaFilePath = null;
            msg.IsDeletedForAll = true;
            msg.Reactions.Clear();
            SaveMessages();
        }
        MessageStatusChanged?.Invoke(conversationId);
        _ = SendRawPacketForPeerAsync(conversationId, new WirePacket
        {
            PacketType = "CHAT_DELETE_ALL",
            MessageId = messageId,
            SenderId = LocalDeviceId,
            TargetId = conversationId,
            Timestamp = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds()
        });
    }

    public void TogglePinMessage(string conversationId, string messageId)
    {
        lock (_storeLock)
        {
            var msg = _messages.FirstOrDefault(m => m.MessageId == messageId);
            if (msg == null || msg.IsDeletedForAll) return;
            msg.IsPinned = !msg.IsPinned;
            SaveMessages();
        }
        MessageStatusChanged?.Invoke(conversationId);
    }

    public ChatMessage? ForwardMessageToPeer(ChatMessage source, string targetPeerId)
    {
        if (source.IsDeletedForAll) return null;
        if (source.ContentType == "AUDIO" && !string.IsNullOrWhiteSpace(source.AudioFilePath) && File.Exists(source.AudioFilePath))
        {
            return SendAudioMessage(targetPeerId, source.AudioFilePath, source.AudioDurationMs);
        }
        if ((source.ContentType == "STICKER" || source.ContentType == "GIF") && !string.IsNullOrWhiteSpace(source.MediaFilePath) && File.Exists(source.MediaFilePath))
        {
            var newId = Guid.NewGuid().ToString();
            var ext = Path.GetExtension(source.MediaFilePath).Trim('.');
            var permMedia = Path.Combine(_mediaDir, $"media_{newId}.{ext}");
            File.Copy(source.MediaFilePath, permMedia, overwrite: true);
            var msg = new ChatMessage
            {
                MessageId = newId,
                ConversationId = targetPeerId,
                SenderId = LocalDeviceId,
                SenderName = LocalDeviceName,
                SenderType = "PC",
                TargetId = targetPeerId,
                ContentType = source.ContentType,
                Text = source.Text,
                MediaFilePath = permMedia,
                AudioExt = ext,
                Timestamp = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds(),
                IsFromMe = true,
                Status = MessageDeliveryStatus.PENDING
            };
            AddMessage(msg, incrementUnread: false);
            MessageReceived?.Invoke(msg);
            Task.Run(() => TryDeliverMessageAsync(msg));
            return msg;
        }
        if (!string.IsNullOrWhiteSpace(source.Text))
        {
            return SendTextMessage(targetPeerId, source.Text);
        }
        return null;
    }

    public void ToggleReactionAndSync(string conversationId, string messageId, string emoji)
    {
        lock (_storeLock)
        {
            var msg = _messages.FirstOrDefault(m => m.MessageId == messageId);
            if (msg == null) return;
            if (msg.Reactions.TryGetValue(LocalDeviceId, out var existing) && existing == emoji)
            {
                msg.Reactions.Remove(LocalDeviceId);
            }
            else
            {
                msg.Reactions[LocalDeviceId] = emoji;
            }
            SaveMessages();
        }
        MessageStatusChanged?.Invoke(conversationId);
        _ = SendRawPacketForPeerAsync(conversationId, new WirePacket
        {
            PacketType = "CHAT_REACT",
            MessageId = messageId,
            SenderId = LocalDeviceId,
            TargetId = conversationId,
            ReactionEmoji = emoji,
            Timestamp = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds()
        });
    }

    private List<string> GetCandidateChatIps(PeerDevice peer)
    {
        var list = new List<string>(2);
        if (!string.IsNullOrWhiteSpace(peer.IpAddress) && !NetworkInterfaceDetector.IsTailscaleIp(peer.IpAddress))
            list.Add(peer.IpAddress);
        if (!string.IsNullOrWhiteSpace(peer.TailscaleIp) && !list.Contains(peer.TailscaleIp, StringComparer.OrdinalIgnoreCase))
            list.Add(peer.TailscaleIp);
        if (!string.IsNullOrWhiteSpace(peer.IpAddress) && !list.Contains(peer.IpAddress, StringComparer.OrdinalIgnoreCase))
            list.Add(peer.IpAddress);
        return list;
    }

    private async Task SendRawPacketForPeerAsync(string peerId, WirePacket pkt)
    {
        PeerDevice? peer;
        lock (_storeLock)
        {
            _peers.TryGetValue(peerId, out peer);
        }
        if (peer == null) return;
        foreach (var ip in GetCandidateChatIps(peer))
        {
            if (await SendRawPacketAsync(ip, pkt)) return;
        }
    }

    private async Task<bool> SendRawPacketAsync(string peerIp, WirePacket pkt)
    {
        try
        {
            using var client = CreateBoundTcpClient(peerIp);
            await client.ConnectAsync(peerIp, ChatPort).WaitAsync(TimeSpan.FromSeconds(3));
            using var stream = client.GetStream();
            using var writer = new StreamWriter(stream, new UTF8Encoding(false), leaveOpen: true) { AutoFlush = true };
            await writer.WriteLineAsync(JsonSerializer.Serialize(pkt, JsonOpts));
            return true;
        }
        catch
        {
            return false;
        }
    }

    public List<TransferLogEntry> GetHistory()
    {
        lock (_storeLock)
        {
            return _history.ToList();
        }
    }

    private void RecordHistory(TransferLogEntry entry)
    {
        lock (_storeLock)
        {
            _history.Insert(0, entry);
            SaveHistory();
        }
        TransferCompleted?.Invoke(entry);
    }

    private volatile bool _subnetScanInFlight;

    public void TriggerDiscovery()
    {
        Task.Run(async () =>
        {
            BroadcastBeaconOnce();
            List<PeerDevice> snapshot;
            lock (_storeLock)
            {
                snapshot = _peers.Values.ToList();
            }
            var probedIps = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
            foreach (var p in snapshot)
            {
                if (!string.IsNullOrWhiteSpace(p.IpAddress) && probedIps.Add(p.IpAddress))
                {
                    _ = SendHelloAndSyncAsync(p.IpAddress);
                }
                if (!string.IsNullOrWhiteSpace(p.TailscaleIp) && probedIps.Add(p.TailscaleIp))
                {
                    _ = SendHelloAndSyncAsync(p.TailscaleIp);
                }
            }
            foreach (var gw in GetGatewayIpv4Addresses())
            {
                if (probedIps.Add(gw))
                {
                    _ = SendHelloAndSyncAsync(gw);
                }
            }
            _ = ProbeTailscalePeersForChatAsync(probedIps);
            await ScanLocalSubnetsOnTapAsync(probedIps);
        });
    }

    private async Task ProbeTailscalePeersForChatAsync(HashSet<string>? alreadyProbed = null)
    {
        try
        {
            var localTs = _engine.Interfaces.GetTailscaleIpv4Address();
            if (string.IsNullOrWhiteSpace(localTs)) return;

            var tsPeers = await _engine.Interfaces.GetTailscalePeerIpv4sAsync();
            foreach (var tsIp in tsPeers)
            {
                if (string.Equals(tsIp, localTs, StringComparison.OrdinalIgnoreCase)) continue;
                if (alreadyProbed != null && !alreadyProbed.Add(tsIp)) continue;
                _ = SendHelloAndSyncAsync(tsIp);
            }

            List<string> savedTsIps;
            lock (_storeLock)
            {
                savedTsIps = _peers.Values
                    .Select(p => p.TailscaleIp)
                    .Where(ip => !string.IsNullOrWhiteSpace(ip))
                    .Distinct(StringComparer.OrdinalIgnoreCase)
                    .ToList();
            }
            foreach (var tsIp in savedTsIps)
            {
                if (alreadyProbed != null && !alreadyProbed.Add(tsIp)) continue;
                _ = SendHelloAndSyncAsync(tsIp);
            }
        }
        catch { }
    }

    private async Task ScanLocalSubnetsOnTapAsync(HashSet<string> alreadyProbed)
    {
        if (_subnetScanInFlight) return;
        _subnetScanInFlight = true;
        try
        {
            var active = _engine.Interfaces.GetActiveInterfaces();
            var localIps = active.Select(a => a.IpAddress).ToHashSet(StringComparer.OrdinalIgnoreCase);
            var prefixes = active
                .Where(a => !a.IsLinkLocal)
                .Select(a =>
                {
                    var parts = a.IpAddress.Split('.');
                    return parts.Length == 4 ? (Prefix: $"{parts[0]}.{parts[1]}.{parts[2]}.", LocalIp: a.IpAddress) : default;
                })
                .Where(x => !string.IsNullOrEmpty(x.Prefix))
                .DistinctBy(x => x.Prefix)
                .ToList();

            if (prefixes.Count == 0) return;

            using var sem = new SemaphoreSlim(32);
            var tasks = new List<Task>();
            foreach (var (prefix, localIp) in prefixes)
            {
                for (int host = 1; host <= 254; host++)
                {
                    var ip = prefix + host;
                    if (localIps.Contains(ip) || alreadyProbed.Contains(ip)) continue;
                    tasks.Add(Task.Run(async () =>
                    {
                        await sem.WaitAsync();
                        try
                        {
                            using var c = _engine.Routes.CreateBoundTcpClient(ip, localIp);
                            using var cts = new CancellationTokenSource(260);
                            await c.ConnectAsync(ip, ChatPort, cts.Token);
                            await SendHelloAndSyncAsync(ip);
                        }
                        catch
                        {
                            // Fallback probe on FilePort 8778 ONLY for the connected Phone Hotspot Gateway (no other non-PC IP!)
                            if (_engine.Interfaces.IsAllowedMobileHotspotHost(ip) && await ProbeFilePortAsync(ip, 260))
                            {
                                RegisterReachableFilePortPeer(ip);
                            }
                        }
                        finally
                        {
                            sem.Release();
                        }
                    }));
                }
            }
            await Task.WhenAll(tasks);
        }
        catch { }
        finally
        {
            _subnetScanInFlight = false;
        }
    }

    private PeerDevice RegisterReachableFilePortPeer(string ip)
    {
        var localIf = _engine.Interfaces.FindBestInterfaceForTarget(ip);
        var devId = $"IP-{ip}";
        var regPeer = _engine.Registry.UpsertPeerAndRoute(
            devId,
            ip,
            "MOBILE",
            ip,
            localIf?.IpAddress ?? "",
            TransportType.PhoneHotspot,
            receivingFiles: true,
            FilePort);

        return UpsertPeer(new PeerDevice
        {
            DeviceId = devId,
            DeviceName = ip,
            DeviceType = "MOBILE",
            IpAddress = ip,
            IsOnline = true,
            ReceivingFiles = true,
            LastSeenMs = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds()
        });
    }

    public async Task<(bool Success, string Message)> ConnectPeerByIpAsync(string ip)
    {
        var clean = ip.Trim();
        if (string.IsNullOrWhiteSpace(clean))
            return (false, "Invalid peer IP address.");

        var peer = await SendHelloAndSyncAsync(clean);
        if (peer != null)
            return (true, $"Connected to {peer.DeviceName}");

        if (_engine.Interfaces.IsAllowedMobileHotspotHost(clean) && await ProbeFilePortAsync(clean, 2000))
        {
            var fpPeer = RegisterReachableFilePortPeer(clean);
            return (true, $"Connected to {fpPeer.DeviceName}");
        }

        return (false, $"Could not reach {clean} on connected Phone Hotspot / PC Wi-Fi");
    }

    public async Task SendFileToPeerAsync(PeerDevice peer, string filePath)
    {
        var bestRoute = await _engine.ResolveBestRouteAsync(peer.DeviceId);
        var resolvedIp = bestRoute?.IpAddress ?? peer.IpAddress;
        if (string.IsNullOrWhiteSpace(resolvedIp))
            throw new InvalidOperationException("Target device IP is unknown.");
        if (!string.Equals(peer.DeviceType, "PC", StringComparison.OrdinalIgnoreCase) &&
            !_engine.Interfaces.IsAllowedMobileHotspotHost(resolvedIp))
        {
            throw new InvalidOperationException(
                "Phone <-> PC transfer is only allowed with the phone whose Mobile Hotspot this PC's Wi-Fi is connected to.");
        }
        await _engine.Transfer.SendFileWithFailoverAsync(peer.DeviceId, resolvedIp, peer.DeviceName, filePath);
    }

    public async Task SendFolderToPeerAsync(PeerDevice peer, string folderPath)
    {
        var bestRoute = await _engine.ResolveBestRouteAsync(peer.DeviceId);
        if (bestRoute != null) peer.IpAddress = bestRoute.IpAddress;
        if (!string.Equals(peer.DeviceType, "PC", StringComparison.OrdinalIgnoreCase) &&
            !_engine.Interfaces.IsAllowedMobileHotspotHost(peer.IpAddress))
        {
            throw new InvalidOperationException(
                "Phone <-> PC transfer is only allowed with the phone whose Mobile Hotspot this PC's Wi-Fi is connected to.");
        }
        await _engine.Transfer.SendFolderAsync(peer, folderPath);
    }

    public async Task SendFileToIpAsync(string targetIp, string targetName, string filePath)
    {
        PeerDevice? matchedPeer;
        lock (_storeLock)
        {
            matchedPeer = _peers.Values.FirstOrDefault(p =>
                string.Equals(p.IpAddress, targetIp, StringComparison.OrdinalIgnoreCase))
                ?? _engine.Registry.GetAllPeersSnapshot().FirstOrDefault(p =>
                    _engine.Registry.GetRoutesForDevice(p.DeviceId).Any(r =>
                        string.Equals(r.IpAddress, targetIp, StringComparison.OrdinalIgnoreCase)));
        }

        if (matchedPeer != null)
        {
            if (!string.Equals(matchedPeer.DeviceType, "PC", StringComparison.OrdinalIgnoreCase) &&
                !_engine.Interfaces.IsAllowedMobileHotspotHost(targetIp))
            {
                throw new InvalidOperationException(
                    "Phone <-> PC transfer is only allowed with the phone whose Mobile Hotspot this PC's Wi-Fi is connected to.");
            }
            var best = await _engine.ResolveBestRouteAsync(matchedPeer.DeviceId);
            var sendIp = !string.Equals(matchedPeer.DeviceType, "PC", StringComparison.OrdinalIgnoreCase)
                ? targetIp
                : (best?.IpAddress ?? targetIp);
            await _engine.Transfer.SendFileWithFailoverAsync(
                matchedPeer.DeviceId,
                sendIp,
                string.IsNullOrWhiteSpace(targetName) ? matchedPeer.DeviceName : targetName,
                filePath);
            return;
        }

        if (!_engine.Interfaces.IsAllowedMobileHotspotHost(targetIp))
        {
            throw new InvalidOperationException(
                "Unknown target or not connected via active Phone Hotspot Wi-Fi.");
        }

        await _engine.Transfer.SendFileWithFailoverAsync(null, targetIp, targetName, filePath);
    }

    public static string FormatReplyPreview(ChatMessage msg)
    {
        if (msg.IsDeletedForAll) return "Deleted message";
        return msg.ContentType switch
        {
            "AUDIO" => "🎤 Voice message",
            "GIF" => "🎞️ GIF",
            "STICKER" => "✨ Sticker",
            _ => (msg.Text ?? "").Replace('\n', ' ').Trim() is var t && t.Length > 80 ? t[..80] : (msg.Text ?? "").Replace('\n', ' ').Trim()
        };
    }

    public ChatMessage SendTextMessage(string peerId, string text, ChatMessage? replyTo = null)
    {
        var msg = new ChatMessage
        {
            MessageId = Guid.NewGuid().ToString(),
            ConversationId = peerId,
            SenderId = LocalDeviceId,
            SenderName = LocalDeviceName,
            SenderType = "PC",
            TargetId = peerId,
            ContentType = "TEXT",
            Text = text.TrimEnd(),
            Timestamp = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds(),
            IsFromMe = true,
            Status = MessageDeliveryStatus.PENDING,
            ReplyToMessageId = replyTo?.MessageId,
            ReplyToSenderName = replyTo == null ? null : (replyTo.IsFromMe ? "You" : replyTo.SenderName),
            ReplyToPreview = replyTo == null ? null : FormatReplyPreview(replyTo)
        };
        AddMessage(msg, incrementUnread: false);
        MessageReceived?.Invoke(msg);
        Task.Run(() => TryDeliverMessageAsync(msg));
        return msg;
    }

    public ChatMessage SendAudioMessage(string peerId, string wavFilePath, long durationMs, ChatMessage? replyTo = null)
    {
        var messageId = Guid.NewGuid().ToString();
        var permPath = Path.Combine(_audioDir, $"voice_{messageId}.wav");
        File.Copy(wavFilePath, permPath, overwrite: true);

        var msg = new ChatMessage
        {
            MessageId = messageId,
            ConversationId = peerId,
            SenderId = LocalDeviceId,
            SenderName = LocalDeviceName,
            SenderType = "PC",
            TargetId = peerId,
            ContentType = "AUDIO",
            Text = "",
            AudioFilePath = permPath,
            AudioExt = "wav",
            AudioDurationMs = durationMs,
            Timestamp = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds(),
            IsFromMe = true,
            Status = MessageDeliveryStatus.PENDING,
            ReplyToMessageId = replyTo?.MessageId,
            ReplyToSenderName = replyTo == null ? null : (replyTo.IsFromMe ? "You" : replyTo.SenderName),
            ReplyToPreview = replyTo == null ? null : FormatReplyPreview(replyTo)
        };
        AddMessage(msg, incrementUnread: false);
        MessageReceived?.Invoke(msg);
        Task.Run(() => TryDeliverMessageAsync(msg));
        return msg;
    }

    private async Task RunFileServerLoop(CancellationToken token)
    {
        try
        {
            _fileListener = new TcpListener(IPAddress.Any, FilePort);
            _fileListener.Server.ReceiveBufferSize = 512 * 1024;
            _fileListener.Start();
            App.Log($"File receiver listening on port {FilePort}");
            StatusMessage?.Invoke($"PC File Receiver listening on port {FilePort}");

            while (!token.IsCancellationRequested)
            {
                var client = await _fileListener.AcceptTcpClientAsync(token);
                _ = Task.Run(() => HandleIncomingFileClientAsync(client), token);
            }
        }
        catch (OperationCanceledException) { }
        catch (Exception ex)
        {
            App.Log($"File server error on port {FilePort}: {ex}");
            StatusMessage?.Invoke($"File server error on port {FilePort}: {ex.Message}");
        }
    }

    private async Task HandleIncomingFileClientAsync(TcpClient client)
    {
        await _engine.Transfer.HandleIncomingClientAsync(client, _cts?.Token ?? CancellationToken.None);
    }

    private async Task RunChatServerLoop(CancellationToken token)
    {
        try
        {
            _chatListener = new TcpListener(IPAddress.Any, ChatPort);
            _chatListener.Start();
            App.Log($"Chat receiver listening on port {ChatPort}");

            while (!token.IsCancellationRequested)
            {
                var client = await _chatListener.AcceptTcpClientAsync(token);
                _ = Task.Run(() => HandleIncomingChatClientAsync(client), token);
            }
        }
        catch (OperationCanceledException) { }
        catch (Exception ex)
        {
            App.Log($"Chat server error on port {ChatPort}: {ex}");
            StatusMessage?.Invoke($"Chat server error on port {ChatPort}: {ex.Message}");
        }
    }

    private async Task HandleIncomingChatClientAsync(TcpClient client)
    {
        try
        {
            using (client)
            {
                client.ReceiveTimeout = 15000;
                client.SendTimeout = 15000;
                var remoteIp = ((IPEndPoint?)client.Client.RemoteEndPoint)?.Address.ToString() ?? "";
                using var stream = client.GetStream();
                using var reader = new StreamReader(stream, Encoding.UTF8, leaveOpen: true);
                using var writer = new StreamWriter(stream, new UTF8Encoding(false), leaveOpen: true) { AutoFlush = true };

                while (true)
                {
                    var line = await reader.ReadLineAsync();
                    if (line == null) break;
                    if (string.IsNullOrWhiteSpace(line)) continue;

                    WirePacket? packet;
                    try
                    {
                        packet = JsonSerializer.Deserialize<WirePacket>(line, JsonOpts);
                    }
                    catch
                    {
                        continue;
                    }
                    if (packet == null) continue;

                    if (packet.PacketType == "HELLO")
                    {
                        if (string.IsNullOrWhiteSpace(packet.DeviceId) || packet.DeviceId == LocalDeviceId) continue;
                        var peerIp = !string.IsNullOrWhiteSpace(remoteIp) ? remoteIp : packet.IpAddress;
                        var peerType = string.IsNullOrWhiteSpace(packet.DeviceType) ? "MOBILE" : packet.DeviceType;
                        bool isTs = NetworkInterfaceDetector.IsTailscaleIp(peerIp);
                        bool isPc = string.Equals(peerType, "PC", StringComparison.OrdinalIgnoreCase);
                        if (!isPc && !isTs && !_engine.Interfaces.IsAllowedMobileHotspotHost(peerIp))
                        {
                            // Reject non-hotspot / client-device phones on hotspot or home router
                            await writer.WriteLineAsync(JsonSerializer.Serialize(new WirePacket
                            {
                                PacketType = "AUTH_REJECT",
                                DeviceId = LocalDeviceId,
                                DeviceName = LocalDeviceName,
                                Text = "HOTSPOT_HOST_ONLY"
                            }, JsonOpts));
                            continue;
                        }
                        var tsIp = !string.IsNullOrWhiteSpace(packet.TailscaleIp) ? packet.TailscaleIp : (isTs ? peerIp : "");

                        string finalLocalIp = isTs ? "" : peerIp;
                        bool receivingFiles = !isTs && (isPc || packet.ReceivingFiles);

                        if (!isTs)
                        {
                            var localIf = _engine.Interfaces.FindBestInterfaceForTarget(peerIp);
                            var regPeer = _engine.Registry.UpsertPeerAndRoute(
                                packet.DeviceId,
                                string.IsNullOrWhiteSpace(packet.DeviceName) ? peerIp : packet.DeviceName,
                                peerType,
                                peerIp,
                                localIf?.IpAddress ?? "",
                                isPc ? (localIf?.Transport ?? TransportType.SameWifiLan) : TransportType.PhoneHotspot,
                                receivingFiles,
                                packet.FilePort > 0 ? packet.FilePort : FilePort,
                                isPc ? packet.Routes : []);
                            finalLocalIp = isPc ? regPeer.IpAddress : peerIp;
                        }

                        var peer = UpsertPeer(new PeerDevice
                        {
                            DeviceId = packet.DeviceId,
                            DeviceName = string.IsNullOrWhiteSpace(packet.DeviceName) ? peerIp : packet.DeviceName,
                            DeviceType = peerType,
                            IpAddress = finalLocalIp,
                            TailscaleIp = tsIp,
                            IsOnline = true,
                            ReceivingFiles = receivingFiles,
                            LastSeenMs = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds()
                        });

                        await writer.WriteLineAsync(JsonSerializer.Serialize(BuildHelloPacket(peerIp), JsonOpts));
                        _ = Task.Run(() => FlushPendingMessagesAsync(peer));
                    }
                    else if (packet.PacketType == "CHAT_MSG")
                    {
                        if (string.IsNullOrWhiteSpace(packet.SenderId) || packet.SenderId == LocalDeviceId) continue;
                        var peerIp = string.IsNullOrWhiteSpace(remoteIp) ? packet.IpAddress : remoteIp;
                        var senderType = string.IsNullOrWhiteSpace(packet.SenderType) ? "MOBILE" : packet.SenderType;
                        bool isTs = NetworkInterfaceDetector.IsTailscaleIp(peerIp);
                        bool isPc = string.Equals(senderType, "PC", StringComparison.OrdinalIgnoreCase);
                        bool allowLocalHotspot = !isTs && (isPc || _engine.Interfaces.IsAllowedMobileHotspotHost(peerIp));
                        var tsIp = !string.IsNullOrWhiteSpace(packet.TailscaleIp) ? packet.TailscaleIp : (isTs ? peerIp : "");
                        UpsertPeer(new PeerDevice
                        {
                            DeviceId = packet.SenderId,
                            DeviceName = string.IsNullOrWhiteSpace(packet.SenderName) ? peerIp : packet.SenderName,
                            DeviceType = senderType,
                            IpAddress = allowLocalHotspot ? peerIp : "",
                            TailscaleIp = tsIp,
                            IsOnline = isTs || allowLocalHotspot,
                            ReceivingFiles = allowLocalHotspot && isPc,
                            LastSeenMs = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds()
                        });

                        string? audioPath = null;
                        string? mediaPath = null;
                        var normalizedType = (packet.ContentType ?? "TEXT").ToUpperInvariant();
                        if (normalizedType == "AUDIO" && !string.IsNullOrWhiteSpace(packet.AudioBase64))
                        {
                            try
                            {
                                var ext = string.IsNullOrWhiteSpace(packet.AudioExt) ? "m4a" : packet.AudioExt.Trim('.');
                                audioPath = Path.Combine(_audioDir, $"voice_{packet.MessageId}.{ext}");
                                File.WriteAllBytes(audioPath, Convert.FromBase64String(packet.AudioBase64));
                            }
                            catch { }
                        }
                        else if ((normalizedType == "STICKER" || normalizedType == "GIF") && !string.IsNullOrWhiteSpace(packet.AudioBase64))
                        {
                            try
                            {
                                var defExt = normalizedType == "GIF" ? "gif" : "png";
                                var ext = string.IsNullOrWhiteSpace(packet.AudioExt) ? defExt : packet.AudioExt.Trim('.');
                                mediaPath = Path.Combine(_mediaDir, $"media_{packet.MessageId}.{ext}");
                                File.WriteAllBytes(mediaPath, Convert.FromBase64String(packet.AudioBase64));
                            }
                            catch { }
                        }

                        var msg = new ChatMessage
                        {
                            MessageId = string.IsNullOrWhiteSpace(packet.MessageId) ? Guid.NewGuid().ToString() : packet.MessageId,
                            ConversationId = packet.SenderId,
                            SenderId = packet.SenderId,
                            SenderName = string.IsNullOrWhiteSpace(packet.SenderName) ? "Mobile" : packet.SenderName,
                            SenderType = string.IsNullOrWhiteSpace(packet.SenderType) ? "MOBILE" : packet.SenderType,
                            TargetId = LocalDeviceId,
                            ContentType = normalizedType is "AUDIO" or "STICKER" or "GIF" ? normalizedType : "TEXT",
                            Text = packet.Text ?? "",
                            AudioFilePath = audioPath,
                            AudioExt = string.IsNullOrWhiteSpace(packet.AudioExt) ? "m4a" : packet.AudioExt,
                            AudioDurationMs = packet.AudioDurationMs,
                            MediaFilePath = mediaPath,
                            Timestamp = packet.Timestamp > 0 ? packet.Timestamp : DateTimeOffset.UtcNow.ToUnixTimeMilliseconds(),
                            IsFromMe = false,
                            Status = MessageDeliveryStatus.SENT,
                            ReplyToMessageId = string.IsNullOrWhiteSpace(packet.ReplyToMessageId) ? null : packet.ReplyToMessageId,
                            ReplyToSenderName = string.IsNullOrWhiteSpace(packet.ReplyToSenderName) ? null : packet.ReplyToSenderName,
                            ReplyToPreview = string.IsNullOrWhiteSpace(packet.ReplyToPreview) ? null : packet.ReplyToPreview
                        };

                        bool inserted = AddMessage(msg, incrementUnread: true);
                        var ack = new WirePacket
                        {
                            PacketType = "CHAT_ACK",
                            MessageId = msg.MessageId,
                            DeviceId = LocalDeviceId,
                            DeviceName = LocalDeviceName
                        };
                        await writer.WriteLineAsync(JsonSerializer.Serialize(ack, JsonOpts));
                        if (inserted) MessageReceived?.Invoke(msg);
                    }
                    else if (packet.PacketType == "CHAT_ACK")
                    {
                        MarkMessageStatus(packet.MessageId, MessageDeliveryStatus.SENT, packet.DeviceId);
                    }
                    else if (packet.PacketType == "CHAT_READ")
                    {
                        var readerId = string.IsNullOrWhiteSpace(packet.SenderId) ? packet.DeviceId : packet.SenderId;
                        if (!string.IsNullOrWhiteSpace(readerId))
                        {
                            var ids = packet.TargetMessageIds.Count > 0
                                ? packet.TargetMessageIds.ToHashSet()
                                : (!string.IsNullOrWhiteSpace(packet.MessageId) ? new HashSet<string> { packet.MessageId } : new HashSet<string>());
                            bool changed = false;
                            lock (_storeLock)
                            {
                                foreach (var m in _messages.Where(x => x.IsFromMe && x.ConversationId == readerId && (ids.Count == 0 || ids.Contains(x.MessageId))))
                                {
                                    if (m.Status != MessageDeliveryStatus.READ)
                                    {
                                        m.Status = MessageDeliveryStatus.READ;
                                        changed = true;
                                    }
                                }
                                if (changed) SaveMessages();
                            }
                            if (changed) MessageStatusChanged?.Invoke(readerId);
                        }
                    }
                    else if (packet.PacketType == "CHAT_EDIT")
                    {
                        string? convId = null;
                        lock (_storeLock)
                        {
                            var m = _messages.FirstOrDefault(x => x.MessageId == packet.MessageId);
                            if (m != null && !m.IsDeletedForAll)
                            {
                                m.Text = packet.Text ?? "";
                                m.IsEdited = true;
                                convId = m.ConversationId;
                                SaveMessages();
                            }
                        }
                        if (convId != null) MessageStatusChanged?.Invoke(convId);
                    }
                    else if (packet.PacketType == "CHAT_DELETE_ALL")
                    {
                        string? convId = null;
                        lock (_storeLock)
                        {
                            var m = _messages.FirstOrDefault(x => x.MessageId == packet.MessageId);
                            if (m != null)
                            {
                                m.ContentType = "TEXT";
                                m.Text = "This message was deleted";
                                m.AudioFilePath = null;
                                m.MediaFilePath = null;
                                m.IsDeletedForAll = true;
                                m.Reactions.Clear();
                                convId = m.ConversationId;
                                SaveMessages();
                            }
                        }
                        if (convId != null) MessageStatusChanged?.Invoke(convId);
                    }
                    else if (packet.PacketType == "CHAT_REACT")
                    {
                        var reactorId = string.IsNullOrWhiteSpace(packet.SenderId) ? packet.DeviceId : packet.SenderId;
                        string? convId = null;
                        lock (_storeLock)
                        {
                            var m = _messages.FirstOrDefault(x => x.MessageId == packet.MessageId);
                            if (m != null && !string.IsNullOrWhiteSpace(reactorId))
                            {
                                if (string.IsNullOrEmpty(packet.ReactionEmoji) ||
                                    (m.Reactions.TryGetValue(reactorId, out var cur) && cur == packet.ReactionEmoji))
                                {
                                    m.Reactions.Remove(reactorId);
                                }
                                else
                                {
                                    m.Reactions[reactorId] = packet.ReactionEmoji;
                                }
                                convId = m.ConversationId;
                                SaveMessages();
                            }
                        }
                        if (convId != null) MessageStatusChanged?.Invoke(convId);
                    }
                }
            }
        }
        catch { }
    }

    private async Task RunUdpDiscoveryLoop(CancellationToken token)
    {
        try
        {
            _udpListener = new UdpClient();
            _udpListener.Client.SetSocketOption(SocketOptionLevel.Socket, SocketOptionName.ReuseAddress, true);
            _udpListener.Client.Bind(new IPEndPoint(IPAddress.Any, DiscoveryPort));
            _udpListener.EnableBroadcast = true;
            App.Log($"UDP discovery listening on port {DiscoveryPort}");

            while (!token.IsCancellationRequested)
            {
                var res = await _udpListener.ReceiveAsync(token);
                var raw = Encoding.UTF8.GetString(res.Buffer).Trim();
                var remoteIp = res.RemoteEndPoint.Address.ToString();

                PeerDevice regPeer;
                try
                {
                    regPeer = _engine.HandleDiscoveryBeacon(raw, remoteIp);
                }
                catch
                {
                    continue;
                }

                bool wasOffline;
                lock (_storeLock)
                {
                    wasOffline = !_peers.TryGetValue(regPeer.DeviceId, out var existing) || !existing.IsOnline;
                }

                var peer = UpsertPeer(new PeerDevice
                {
                    DeviceId = regPeer.DeviceId,
                    DeviceName = regPeer.DeviceName,
                    DeviceType = regPeer.DeviceType,
                    IpAddress = regPeer.IpAddress,
                    IsOnline = true,
                    ReceivingFiles = regPeer.ReceivingFiles,
                    LastSeenMs = regPeer.LastSeenMs
                });

                if (wasOffline)
                {
                    _ = Task.Run(() => SendHelloAndSyncAsync(remoteIp));
                }
                else
                {
                    _ = Task.Run(() => FlushPendingMessagesAsync(peer));
                }
            }
        }
        catch (OperationCanceledException) { }
        catch { }
    }

    private async Task RunBeaconAndWatchdogLoop(CancellationToken token)
    {
        int tick = 0;
        while (!token.IsCancellationRequested)
        {
            try
            {
                BroadcastBeaconOnce();
                MarkStalePeersOffline(10_000);

                // Probe Phone Hotspot Wi-Fi Gateway IPs every tick for fast M21/Nothing 2a discovery
                foreach (var gw in _engine.Interfaces.GetHotspotGatewayIps())
                {
                    _ = SendHelloAndSyncAsync(gw);
                }

                // Periodically probe Tailscale VPN peers for chat when on Tailscale
                if (tick % 4 == 0)
                {
                    _ = ProbeTailscalePeersForChatAsync();
                }

                // Flush any pending messages for online peers (LAN or Tailscale)
                List<PeerDevice> onlineWithPending;
                lock (_storeLock)
                {
                    var pendingTargetIds = _messages
                        .Where(m => m.IsFromMe && m.Status == MessageDeliveryStatus.PENDING)
                        .Select(m => m.TargetId)
                        .ToHashSet();
                    onlineWithPending = _peers.Values
                        .Where(p => (!string.IsNullOrWhiteSpace(p.IpAddress) || !string.IsNullOrWhiteSpace(p.TailscaleIp)) && pendingTargetIds.Contains(p.DeviceId))
                        .ToList();
                }
                foreach (var p in onlineWithPending)
                {
                    _ = Task.Run(() => FlushPendingMessagesAsync(p));
                }
                tick++;
            }
            catch { }

            try { await Task.Delay(2500, token); }
            catch (OperationCanceledException) { break; }
        }
    }

    private void BroadcastBeaconOnce()
    {
        _engine.BroadcastDiscoveryBeacons();
    }

    private async Task<PeerDevice?> SendHelloAndSyncAsync(string ip)
    {
        PeerDevice? resolved = null;
        try
        {
            using var client = CreateBoundTcpClient(ip);
            await client.ConnectAsync(ip, ChatPort).WaitAsync(TimeSpan.FromSeconds(3));
            using var stream = client.GetStream();
            using var writer = new StreamWriter(stream, new UTF8Encoding(false), leaveOpen: true) { AutoFlush = true };
            using var reader = new StreamReader(stream, Encoding.UTF8, leaveOpen: true);

            await writer.WriteLineAsync(JsonSerializer.Serialize(BuildHelloPacket(ip), JsonOpts));
            var respLine = await reader.ReadLineAsync().WaitAsync(TimeSpan.FromSeconds(4));
            if (!string.IsNullOrWhiteSpace(respLine))
            {
                var resp = JsonSerializer.Deserialize<WirePacket>(respLine, JsonOpts);
                if (resp != null && resp.PacketType == "HELLO" && !string.IsNullOrWhiteSpace(resp.DeviceId))
                {
                    var peerType = string.IsNullOrWhiteSpace(resp.DeviceType) ? "MOBILE" : resp.DeviceType;
                    bool isTs = NetworkInterfaceDetector.IsTailscaleIp(ip);
                    bool isPc = string.Equals(peerType, "PC", StringComparison.OrdinalIgnoreCase);
                    if (!isPc && !isTs && !_engine.Interfaces.IsAllowedMobileHotspotHost(ip))
                    {
                        return null;
                    }
                    var tsIp = !string.IsNullOrWhiteSpace(resp.TailscaleIp) ? resp.TailscaleIp : (isTs ? ip : "");
                    string finalLocalIp = isTs ? "" : ip;
                    bool receivingFiles = !isTs && (isPc || resp.ReceivingFiles);

                    if (!isTs)
                    {
                        var localIf = _engine.Interfaces.FindBestInterfaceForTarget(ip);
                        var regPeer = _engine.Registry.UpsertPeerAndRoute(
                            resp.DeviceId,
                            string.IsNullOrWhiteSpace(resp.DeviceName) ? ip : resp.DeviceName,
                            peerType,
                            ip,
                            localIf?.IpAddress ?? "",
                            isPc ? (localIf?.Transport ?? TransportType.SameWifiLan) : TransportType.PhoneHotspot,
                            receivingFiles,
                            resp.FilePort > 0 ? resp.FilePort : FilePort,
                            isPc ? resp.Routes : []);
                        finalLocalIp = isPc ? regPeer.IpAddress : ip;
                    }

                    resolved = UpsertPeer(new PeerDevice
                    {
                        DeviceId = resp.DeviceId,
                        DeviceName = string.IsNullOrWhiteSpace(resp.DeviceName) ? ip : resp.DeviceName,
                        DeviceType = peerType,
                        IpAddress = finalLocalIp,
                        TailscaleIp = tsIp,
                        IsOnline = true,
                        ReceivingFiles = receivingFiles,
                        LastSeenMs = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds()
                    });
                }
            }
        }
        catch { }

        if (resolved != null)
        {
            await FlushPendingMessagesAsync(resolved);
        }
        return resolved;
    }

    private async Task TryDeliverMessageAsync(ChatMessage msg)
    {
        PeerDevice? peer;
        lock (_storeLock)
        {
            _peers.TryGetValue(msg.TargetId, out peer);
        }
        if (peer == null || (string.IsNullOrWhiteSpace(peer.IpAddress) && string.IsNullOrWhiteSpace(peer.TailscaleIp))) return;
        await SendSingleMessageAsync(msg, peer);
    }

    private async Task FlushPendingMessagesAsync(PeerDevice peer)
    {
        lock (_syncInFlight)
        {
            if (!_syncInFlight.Add(peer.DeviceId)) return;
        }
        try
        {
            List<ChatMessage> pending;
            lock (_storeLock)
            {
                pending = _messages
                    .Where(m => m.IsFromMe && m.TargetId == peer.DeviceId && m.Status == MessageDeliveryStatus.PENDING)
                    .OrderBy(m => m.Timestamp)
                    .ToList();
            }
            foreach (var msg in pending)
            {
                await SendSingleMessageAsync(msg, peer);
            }
        }
        finally
        {
            lock (_syncInFlight)
            {
                _syncInFlight.Remove(peer.DeviceId);
            }
        }
    }

    private async Task<bool> SendSingleMessageAsync(ChatMessage msg, PeerDevice peer)
    {
        try
        {
            string audioB64 = "";
            if (msg.ContentType == "AUDIO" && !string.IsNullOrWhiteSpace(msg.AudioFilePath) && File.Exists(msg.AudioFilePath))
            {
                audioB64 = Convert.ToBase64String(await File.ReadAllBytesAsync(msg.AudioFilePath));
            }

            var packet = new WirePacket
            {
                PacketType = "CHAT_MSG",
                MessageId = msg.MessageId,
                SenderId = LocalDeviceId,
                SenderName = LocalDeviceName,
                SenderType = "PC",
                TargetId = peer.DeviceId,
                ContentType = msg.ContentType,
                Text = msg.Text,
                AudioFileName = Path.GetFileName(msg.AudioFilePath ?? "voice.wav"),
                AudioExt = msg.AudioExt,
                AudioBase64 = audioB64,
                AudioDurationMs = msg.AudioDurationMs,
                Timestamp = msg.Timestamp,
                TailscaleIp = _engine.Interfaces.GetTailscaleIpv4Address() ?? "",
                ReplyToMessageId = msg.ReplyToMessageId,
                ReplyToSenderName = msg.ReplyToSenderName,
                ReplyToPreview = msg.ReplyToPreview
            };

            foreach (var targetIp in GetCandidateChatIps(peer))
            {
                try
                {
                    using var client = CreateBoundTcpClient(targetIp);
                    await client.ConnectAsync(targetIp, ChatPort).WaitAsync(TimeSpan.FromSeconds(3));
                    using var stream = client.GetStream();
                    using var writer = new StreamWriter(stream, new UTF8Encoding(false), leaveOpen: true) { AutoFlush = true };
                    using var reader = new StreamReader(stream, Encoding.UTF8, leaveOpen: true);

                    await writer.WriteLineAsync(JsonSerializer.Serialize(packet, JsonOpts));
                    MarkMessageStatus(msg.MessageId, MessageDeliveryStatus.SENT, peer.DeviceId);

                    var ackLine = await reader.ReadLineAsync().WaitAsync(TimeSpan.FromSeconds(5));
                    if (!string.IsNullOrWhiteSpace(ackLine))
                    {
                        var ack = JsonSerializer.Deserialize<WirePacket>(ackLine, JsonOpts);
                        if (ack?.PacketType == "CHAT_ACK")
                        {
                            MarkMessageStatus(msg.MessageId, MessageDeliveryStatus.SENT, peer.DeviceId);
                        }
                    }
                    return true;
                }
                catch { }
            }
            return false;
        }
        catch
        {
            return false;
        }
    }

    private WirePacket BuildHelloPacket(string? forTargetIp = null)
    {
        var allIfs = _engine.Interfaces.GetActiveInterfaces();
        var matchIf = !string.IsNullOrWhiteSpace(forTargetIp) && !NetworkInterfaceDetector.IsTailscaleIp(forTargetIp)
            ? _engine.Interfaces.FindBestInterfaceForTarget(forTargetIp)
            : null;
        bool isMobileHotspotTarget = !string.IsNullOrWhiteSpace(forTargetIp) &&
                                     _engine.Interfaces.IsAllowedMobileHotspotHost(forTargetIp);
        var advertisedIfs = isMobileHotspotTarget && matchIf != null ? [matchIf] : allIfs;

        return new WirePacket
        {
            PacketType = "HELLO",
            DeviceId = LocalDeviceId,
            DeviceName = LocalDeviceName,
            DeviceType = "PC",
            IpAddress = matchIf?.IpAddress ?? GetLocalIpv4Addresses().FirstOrDefault() ?? "",
            TailscaleIp = _engine.Interfaces.GetTailscaleIpv4Address() ?? "",
            FilePort = FilePort,
            ChatPort = ChatPort,
            ReceivingFiles = true,
            ProtocolVersion = ProtocolConstants.ProtocolVersion,
            TlsSupported = true,
            Fingerprint = _engine.Security.LocalFingerprintSha256,
            Routes = advertisedIfs.Select(i => new RouteAdvertiseEntry
            {
                IpAddress = i.IpAddress,
                Transport = i.Transport.ToString(),
                Priority = i.Priority,
                LinkSpeedMbps = i.LinkSpeedBps > 0 ? i.LinkSpeedBps / 1_000_000 : 0
            }).ToList()
        };
    }

    private PeerDevice UpsertPeer(PeerDevice peer)
    {
        PeerDevice result;
        lock (_storeLock)
        {
            if (_peers.TryGetValue(peer.DeviceId, out var existing))
            {
                existing.DeviceName = string.IsNullOrWhiteSpace(peer.DeviceName) ? existing.DeviceName : peer.DeviceName;
                existing.DeviceType = peer.DeviceType;
                if (!string.IsNullOrWhiteSpace(peer.IpAddress) && !NetworkInterfaceDetector.IsTailscaleIp(peer.IpAddress))
                {
                    if (existing.DeviceType == "PC" || _engine.Interfaces.IsAllowedMobileHotspotHost(peer.IpAddress))
                        existing.IpAddress = peer.IpAddress;
                }
                if (!string.IsNullOrWhiteSpace(peer.TailscaleIp))
                    existing.TailscaleIp = peer.TailscaleIp;
                existing.IsOnline = peer.IsOnline;
                var allowLocal = !string.IsNullOrWhiteSpace(existing.IpAddress) &&
                    !NetworkInterfaceDetector.IsTailscaleIp(existing.IpAddress) &&
                    (existing.DeviceType == "PC" || _engine.Interfaces.IsAllowedMobileHotspotHost(existing.IpAddress));
                existing.ReceivingFiles = allowLocal &&
                    (peer.DeviceType == "PC" ? peer.IsOnline : (peer.ReceivingFiles || existing.ReceivingFiles));
                existing.LastSeenMs = Math.Max(peer.LastSeenMs, existing.LastSeenMs);
                result = existing;
            }
            else
            {
                _peers[peer.DeviceId] = peer;
                result = peer;
            }
            SavePeers();
        }
        PeersUpdated?.Invoke();
        return result;
    }

    private void MarkStalePeersOffline(long timeoutMs)
    {
        _engine.Registry.MarkStaleOffline(timeoutMs, timeoutMs * 2);
        var now = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
        bool changed = false;
        lock (_storeLock)
        {
            foreach (var p in _peers.Values)
            {
                if (p.DeviceType != "PC" && p.ReceivingFiles && !_engine.Interfaces.IsAllowedMobileHotspotHost(p.IpAddress))
                {
                    p.ReceivingFiles = false;
                    if (string.IsNullOrWhiteSpace(p.TailscaleIp)) p.IsOnline = false;
                    changed = true;
                }
                if (p.IsOnline && now - p.LastSeenMs > timeoutMs)
                {
                    p.IsOnline = false;
                    p.ReceivingFiles = false;
                    changed = true;
                }
            }
            if (changed) SavePeers();
        }
        if (changed) PeersUpdated?.Invoke();
    }

    private bool AddMessage(ChatMessage msg, bool incrementUnread)
    {
        lock (_storeLock)
        {
            if (_messages.Any(m => m.MessageId == msg.MessageId)) return false;
            _messages.Add(msg);
            if (incrementUnread && !msg.IsFromMe && _peers.TryGetValue(msg.ConversationId, out var peer))
            {
                peer.UnreadCount++;
                SavePeers();
            }
            SaveMessages();
        }
        PeersUpdated?.Invoke();
        return true;
    }

    private void MarkMessageStatus(string messageId, MessageDeliveryStatus status, string conversationId)
    {
        lock (_storeLock)
        {
            var msg = _messages.FirstOrDefault(m => m.MessageId == messageId);
            if (msg != null)
            {
                if (msg.Status != MessageDeliveryStatus.READ)
                {
                    msg.Status = status;
                    SaveMessages();
                }
                conversationId = msg.ConversationId;
            }
        }
        MessageStatusChanged?.Invoke(conversationId);
    }

    private void LoadStore()
    {
        try
        {
            if (File.Exists(_peersFile))
            {
                var loaded = JsonSerializer.Deserialize<List<PeerDevice>>(File.ReadAllText(_peersFile), JsonOpts) ?? [];
                foreach (var p in loaded)
                {
                    p.IsOnline = false;
                    _peers[p.DeviceId] = p;
                }
            }
        }
        catch { }

        try
        {
            if (File.Exists(_messagesFile))
            {
                var loaded = JsonSerializer.Deserialize<List<ChatMessage>>(File.ReadAllText(_messagesFile), JsonOpts) ?? [];
                _messages.AddRange(loaded);
            }
        }
        catch { }

        try
        {
            if (File.Exists(_historyFile))
            {
                var loaded = JsonSerializer.Deserialize<List<TransferLogEntry>>(File.ReadAllText(_historyFile), JsonOpts) ?? [];
                _history.AddRange(loaded);
            }
        }
        catch { }

        try
        {
            if (File.Exists(_settingsFile))
            {
                var loaded = JsonSerializer.Deserialize<AppSaveSettings>(File.ReadAllText(_settingsFile), JsonOpts);
                if (loaded != null) _saveSettings = loaded;
            }
        }
        catch { }
    }

    private void SaveSettings()
    {
        try { File.WriteAllText(_settingsFile, JsonSerializer.Serialize(_saveSettings, JsonOpts)); }
        catch { }
    }

    private void SavePeers()
    {
        try { File.WriteAllText(_peersFile, JsonSerializer.Serialize(_peers.Values.ToList(), JsonOpts)); }
        catch { }
    }

    private void SaveMessages()
    {
        try { File.WriteAllText(_messagesFile, JsonSerializer.Serialize(_messages, JsonOpts)); }
        catch { }
    }

    private void SaveHistory()
    {
        try { File.WriteAllText(_historyFile, JsonSerializer.Serialize(_history, JsonOpts)); }
        catch { }
    }
}

