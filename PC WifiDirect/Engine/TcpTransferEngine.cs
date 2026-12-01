using System.Diagnostics;
using System.IO;
using System.Net;
using System.Net.Security;
using System.Net.Sockets;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using TargetPC.Models;

namespace TargetPC.Engine;

public sealed class TcpTransferEngine
{
    private readonly string _localDeviceId;
    private readonly string _localDeviceName;
    private readonly NetworkInterfaceDetector _ifDetector;
    private readonly RouteManager _routeManager;
    private readonly SecurityManager _security;
    private readonly TransferResumeManager _resumeManager;
    private readonly BandwidthController _bandwidth;
    private readonly DeviceRegistry _registry;

    private int _adaptiveBufferSize = ProtocolConstants.Buffer1Mb;
    private readonly object _cancelLock = new();
    private volatile bool _isPaused;
    private CancellationTokenSource _batchCancelCts = new();

    public Func<string, string, Task<string?>>? AskSaveFolderAsync { get; set; }
    public Func<string>? GetSaveModeFunc { get; set; }
    public Func<string>? GetEffectiveSaveFolderFunc { get; set; }
    public Func<string>? GetDownloadsStagingDirFunc { get; set; }

    public event Action<string, int, double, bool>? TransferProgress;
    public event Action<string, long, long, double, bool>? TransferSessionProgress;
    public event Action<TransferLogEntry>? TransferCompleted;
    public event Action<string>? StatusMessage;

    public TcpTransferEngine(
        string localDeviceId,
        string localDeviceName,
        NetworkInterfaceDetector ifDetector,
        RouteManager routeManager,
        SecurityManager security,
        TransferResumeManager resumeManager,
        BandwidthController bandwidth,
        DeviceRegistry registry)
    {
        _localDeviceId = localDeviceId;
        _localDeviceName = localDeviceName;
        _ifDetector = ifDetector;
        _routeManager = routeManager;
        _security = security;
        _resumeManager = resumeManager;
        _bandwidth = bandwidth;
        _registry = registry;
    }

    public int CurrentAdaptiveBufferSize => _adaptiveBufferSize;
    public bool IsPaused => _isPaused;

    public void PauseActiveTransfers()
    {
        _isPaused = true;
        StatusMessage?.Invoke("Transfer paused");
    }

    public void ResumeActiveTransfers()
    {
        _isPaused = false;
        StatusMessage?.Invoke("Transfer resumed");
    }

    public void CancelActiveTransfers()
    {
        _isPaused = false;
        CancellationTokenSource oldCts;
        lock (_cancelLock)
        {
            oldCts = _batchCancelCts;
            _batchCancelCts = new CancellationTokenSource();
        }
        try { oldCts.Cancel(); } catch { }
        try { oldCts.Dispose(); } catch { }
        StatusMessage?.Invoke("Transfer cancelled");
    }

    private CancellationTokenSource CreateLinkedTransferCts(CancellationToken externalToken)
    {
        lock (_cancelLock)
        {
            return CancellationTokenSource.CreateLinkedTokenSource(externalToken, _batchCancelCts.Token);
        }
    }

    public List<BufferBenchmarkResult> BenchmarkDiskAndMemoryBuffers(string? testFilePath = null)
    {
        int[] candidates = [ProtocolConstants.Buffer256Kb, ProtocolConstants.Buffer512Kb, ProtocolConstants.Buffer1Mb];
        var results = new List<BufferBenchmarkResult>();
        var payload = new byte[16 * 1024 * 1024];
        RandomNumberGenerator.Fill(payload);

        foreach (var bufSize in candidates)
        {
            var tmp = testFilePath ?? Path.Combine(Path.GetTempPath(), $"target_bench_{bufSize}.tmp");
            var sw = Stopwatch.StartNew();
            try
            {
                using (var fs = new FileStream(tmp, FileMode.Create, FileAccess.Write, FileShare.None, bufSize, useAsync: false))
                {
                    int offset = 0;
                    while (offset < payload.Length)
                    {
                        var count = Math.Min(bufSize, payload.Length - offset);
                        fs.Write(payload, offset, count);
                        offset += count;
                    }
                    fs.Flush();
                }
                using (var fs = new FileStream(tmp, FileMode.Open, FileAccess.Read, FileShare.Read, bufSize, useAsync: false))
                {
                    var readBuf = new byte[bufSize];
                    while (fs.Read(readBuf, 0, readBuf.Length) > 0) { }
                }
            }
            finally
            {
                sw.Stop();
                if (testFilePath == null)
                {
                    try { File.Delete(tmp); } catch { }
                }
            }

            var sec = Math.Max(0.001, sw.Elapsed.TotalSeconds);
            var mbps = (payload.Length * 2.0) / (1024.0 * 1024.0) / sec;
            results.Add(new BufferBenchmarkResult
            {
                BufferSizeBytes = bufSize,
                ElapsedMs = sw.ElapsedMilliseconds,
                ThroughputMBps = Math.Round(mbps, 2)
            });
        }

        var best = results.OrderByDescending(r => r.ThroughputMBps).FirstOrDefault();
        if (best != null)
        {
            _adaptiveBufferSize = best.BufferSizeBytes;
        }
        return results;
    }

    public async Task SendFolderAsync(PeerDevice peer, string folderPath, CancellationToken token = default)
    {
        if (!Directory.Exists(folderPath))
            throw new DirectoryNotFoundException($"Folder not found: {folderPath}");

        var rootName = new DirectoryInfo(folderPath).Name;
        var allFiles = Directory.GetFiles(folderPath, "*", SearchOption.AllDirectories);
        var transferId = Guid.NewGuid().ToString("N");
        long batchTotal = allFiles.Sum(f => new FileInfo(f).Length);

        for (int i = 0; i < allFiles.Length; i++)
        {
            token.ThrowIfCancellationRequested();
            var fullPath = allFiles[i];
            var rel = Path.Combine(rootName, Path.GetRelativePath(folderPath, fullPath)).Replace('\\', '/');
            await SendFileWithFailoverAsync(peer.DeviceId, peer.IpAddress, peer.DeviceName, fullPath, rel, transferId, i, allFiles.Length, batchTotal, token);
        }
    }

    public async Task SendFileWithFailoverAsync(
        string? peerDeviceId,
        string? fallbackIp,
        string targetName,
        string filePath,
        string? relativePath = null,
        string? transferId = null,
        int batchIndex = 0,
        int batchTotal = 1,
        long batchTotalBytes = 0,
        CancellationToken externalToken = default)
    {
        var fi = new FileInfo(filePath);
        if (!fi.Exists) throw new FileNotFoundException("File not found", filePath);

        using var linkedCts = CreateLinkedTransferCts(externalToken);
        var token = linkedCts.Token;

        var routes = !string.IsNullOrWhiteSpace(peerDeviceId)
            ? _routeManager.GetOrderedFailoverRoutes(peerDeviceId, fallbackIp)
            : [];

        if (routes.Count == 0 && !string.IsNullOrWhiteSpace(fallbackIp))
        {
            var localIf = _ifDetector.FindBestInterfaceForTarget(fallbackIp);
            routes.Add(new PeerRoute
            {
                DeviceId = peerDeviceId ?? fallbackIp,
                IpAddress = fallbackIp,
                LocalInterfaceIp = localIf?.IpAddress ?? "",
                Transport = localIf?.Transport ?? TransportType.SameWifiLan,
                Port = ProtocolConstants.FilePort
            });
        }

        if (routes.Count == 0)
            throw new InvalidOperationException("No reachable route available for target device.");

        var tid = transferId ?? Guid.NewGuid().ToString("N");
        var fileId = Guid.NewGuid().ToString("N");
        var sha256 = await SecurityManager.ComputeFileSha256Async(filePath, token);

        Exception? lastErr = null;
        foreach (var route in routes)
        {
            for (int attempt = 0; attempt < 2; attempt++)
            {
                token.ThrowIfCancellationRequested();
                try
                {
                    await SendFileOverRouteAsync(
                        route,
                        peerDeviceId ?? "",
                        targetName,
                        filePath,
                        relativePath ?? fi.Name,
                        tid,
                        fileId,
                        sha256,
                        batchIndex,
                        batchTotal,
                        batchTotalBytes > 0 ? batchTotalBytes : fi.Length,
                        token);

                    if (!string.IsNullOrWhiteSpace(peerDeviceId))
                    {
                        _registry.UpdateRouteProbeResult(peerDeviceId, route.IpAddress, true, 1.0);
                    }
                    return;
                }
                catch (OperationCanceledException) when (token.IsCancellationRequested)
                {
                    throw;
                }
                catch (Exception ex) when (token.IsCancellationRequested)
                {
                    throw new OperationCanceledException("Transfer cancelled by user.", ex, token);
                }
                catch (Exception ex)
                {
                    lastErr = ex;
                    if (!string.IsNullOrWhiteSpace(peerDeviceId))
                    {
                        _registry.UpdateRouteProbeResult(peerDeviceId, route.IpAddress, false, double.MaxValue);
                    }
                    StatusMessage?.Invoke($"Route {route.IpAddress} ({route.Transport}) interrupted: {ex.Message}.");
                    if (ex is OperationCanceledException or SocketException)
                    {
                        break;
                    }
                    await Task.Delay(300, token);
                }
            }
        }

        throw lastErr ?? new IOException("All candidate routes failed during transfer.");
    }

    private async Task SendFileOverRouteAsync(
        PeerRoute route,
        string peerDeviceId,
        string targetName,
        string filePath,
        string relativePath,
        string transferId,
        string fileId,
        string sha256,
        int batchIndex,
        int batchTotal,
        long batchTotalBytes,
        CancellationToken token)
    {
        var fi = new FileInfo(filePath);
        var localIface = _ifDetector.FindBestInterfaceForTarget(route.IpAddress);
        var localIp = !string.IsNullOrWhiteSpace(route.LocalInterfaceIp) ? route.LocalInterfaceIp : localIface?.IpAddress;
        var transport = localIface?.Transport ?? route.Transport;
        var strategy = _bandwidth.GetEffectiveStrategy(localIp, transport);
        int bufferSize = Math.Max(ProtocolConstants.Buffer512Kb, Math.Min(strategy.RecommendedBufferBytes, _adaptiveBufferSize));

        using var client = _routeManager.CreateBoundTcpClient(route.IpAddress, localIp);
        using var cancelSocketReg = token.Register(() => { try { client.Dispose(); } catch { } });
        client.NoDelay = true;
        client.SendBufferSize = ProtocolConstants.Buffer2Mb;
        client.ReceiveBufferSize = ProtocolConstants.Buffer2Mb;
        client.SendTimeout = 20000;
        client.ReceiveTimeout = 20000;

        using var connectCts = CancellationTokenSource.CreateLinkedTokenSource(token);
        connectCts.CancelAfter(6000);
        await client.ConnectAsync(route.IpAddress, ProtocolConstants.FilePort, connectCts.Token);

        var rawStream = client.GetStream();
        bool requireTls = !string.IsNullOrWhiteSpace(peerDeviceId) && _security.IsPeerPaired(peerDeviceId);

        SslStream? sslStream = null;
        var helloLine = $"TLS_HELLO|VER:{ProtocolConstants.ProtocolVersion}|DEVID:{_localDeviceId}|TYPE:PC|FP:{_security.LocalFingerprintSha256}\n";
        await rawStream.WriteAsync(Encoding.UTF8.GetBytes(helloLine), token);
        await rawStream.FlushAsync(token);

        var resp = await ReadLineAsync(rawStream, 4000, token);

        if (resp.StartsWith("TLS_READY", StringComparison.Ordinal))
        {
            var remoteFp = ExtractField(resp, "FP:", "|");
            var trusted = !string.IsNullOrWhiteSpace(peerDeviceId) ? _security.GetTrustedPeer(peerDeviceId) : null;
            if (trusted != null && !string.IsNullOrWhiteSpace(trusted.FingerprintSha256) &&
                !string.Equals(remoteFp, trusted.FingerprintSha256, StringComparison.OrdinalIgnoreCase))
            {
                throw new UnauthorizedAccessException("Peer TLS fingerprint mismatch! Connection rejected.");
            }
            var pinnedFp = trusted?.FingerprintSha256 ?? remoteFp;
            sslStream = await _security.AuthenticateClientAsTlsAsync(
                rawStream,
                route.IpAddress,
                peerDeviceId,
                pinnedFp,
                5000,
                token);
        }
        else if (resp.StartsWith("AUTH_REJECT", StringComparison.Ordinal))
        {
            throw new UnauthorizedAccessException($"Remote peer rejected authentication: {resp}");
        }
        else if (requireTls)
        {
            throw new UnauthorizedAccessException("Authenticated peer failed TLS upgrade; refusing insecure downgrade.");
        }
        else
        {
            client.Close();
            await SendLegacyV1OverRouteAsync(route, localIp, transport, targetName, filePath, fi, token);
            return;
        }

        await using var ioStream = sslStream;

        var headerV2 = new FileTransferHeaderV2
        {
            TransferId = transferId,
            FileId = fileId,
            FileName = fi.Name,
            RelativePath = relativePath,
            TotalSize = fi.Length,
            ChunkSize = bufferSize,
            Sha256 = sha256,
            SenderDeviceId = _localDeviceId,
            SenderDeviceName = _localDeviceName,
            ConnectionType = transport.ToString(),
            BatchIndex = batchIndex,
            BatchTotal = batchTotal,
            BatchTotalBytes = batchTotalBytes
        };

        var headerJson = $"FILE_V2|{JsonSerializer.Serialize(headerV2, ProtocolConstants.JsonOptions)}\n";
        await ioStream.WriteAsync(Encoding.UTF8.GetBytes(headerJson), token);
        await ioStream.FlushAsync(token);

        var offsetLine = await ReadLineAsync(ioStream, 6000, token);
        if (!offsetLine.StartsWith("OFFSET_V2|", StringComparison.Ordinal))
            throw new IOException($"Unexpected server response: {offsetLine}");

        var offsetResp = JsonSerializer.Deserialize<FileOffsetResponseV2>(
            offsetLine["OFFSET_V2|".Length..],
            ProtocolConstants.JsonOptions) ?? throw new IOException("Malformed OFFSET_V2 response.");

        if (!offsetResp.Accepted)
            throw new IOException($"Remote rejected transfer: {offsetResp.Error}");

        long offset = 0;
        if (offsetResp.ResumeOffset > 0 && offsetResp.ResumeOffset < fi.Length)
        {
            var localPartialHash = await SecurityManager.ComputePartialSha256Async(filePath, offsetResp.ResumeOffset, token);
            if (string.IsNullOrWhiteSpace(offsetResp.PartialSha256) ||
                string.Equals(localPartialHash, offsetResp.PartialSha256, StringComparison.OrdinalIgnoreCase))
            {
                offset = offsetResp.ResumeOffset;
            }
        }
        if (offsetResp.ResumeOffset > 0)
        {
            await ioStream.WriteAsync(Encoding.UTF8.GetBytes($"RESUME_CONFIRM|OFFSET:{offset}\n"), token);
            await ioStream.FlushAsync(token);
        }

        await using var fs = new FileStream(filePath, FileMode.Open, FileAccess.Read, FileShare.Read, bufferSize, useAsync: true);
        if (offset > 0) fs.Seek(offset, SeekOrigin.Begin);

        var buffer = new byte[bufferSize];
        long totalSent = offset;
        var sw = Stopwatch.StartNew();
        long lastReportMs = 0;
        TransferSessionProgress?.Invoke(fi.Name, offset, fi.Length, 0, true);

        int read;
        while ((read = await fs.ReadAsync(buffer.AsMemory(0, bufferSize), token)) > 0)
        {
            while (_isPaused)
            {
                token.ThrowIfCancellationRequested();
                await Task.Delay(150, token);
            }

            await ioStream.WriteAsync(buffer.AsMemory(0, read), token);
            totalSent += read;

            await _bandwidth.ThrottleIfNeededAsync(read, localIp, transport, token);

            var elapsedMs = sw.ElapsedMilliseconds;
            if (elapsedMs - lastReportMs >= 80 || totalSent >= fi.Length)
            {
                lastReportMs = elapsedMs;
                var pct = fi.Length > 0 ? (int)Math.Clamp(totalSent * 100 / fi.Length, 0, 100) : 100;
                var sec = Math.Max(0.05, sw.Elapsed.TotalSeconds);
                var bytesPerSec = (totalSent - offset) / sec;
                TransferProgress?.Invoke(fi.Name, pct, bytesPerSec / (1024.0 * 1024.0), true);
                TransferSessionProgress?.Invoke(fi.Name, totalSent, fi.Length, bytesPerSec, true);
            }
        }
        await ioStream.FlushAsync(token);

        var doneLine = await ReadLineAsync(ioStream, 15000, token);
        if (doneLine.StartsWith("FILE_DONE_V2|", StringComparison.Ordinal))
        {
            var doneAck = JsonSerializer.Deserialize<FileDoneAckV2>(
                doneLine["FILE_DONE_V2|".Length..],
                ProtocolConstants.JsonOptions);
            if (doneAck != null && !doneAck.Verified)
            {
                throw new IOException($"SHA-256 verification failed on receiver: {doneAck.Error}");
            }
        }
        sw.Stop();

        var totalSec = Math.Max(0.01, sw.Elapsed.TotalSeconds);
        var avgSpeed = (totalSent - offset) / (1024.0 * 1024.0) / totalSec;
        AdaptBufferFromThroughput(avgSpeed);

        TransferCompleted?.Invoke(new TransferLogEntry
        {
            FileName = fi.Name,
            Direction = "Sent",
            PeerName = targetName,
            SizeText = FormatBytes(fi.Length),
            SpeedText = $"{avgSpeed:F1} MB/s",
            TimeText = DateTime.Now.ToString("yyyy-MM-dd hh:mm tt"),
            SavedPath = filePath
        });
    }

    private async Task SendLegacyV1OverRouteAsync(
        PeerRoute route,
        string? localIp,
        TransportType transport,
        string targetName,
        string filePath,
        FileInfo fileInfo,
        CancellationToken token)
    {
        using var client = _routeManager.CreateBoundTcpClient(route.IpAddress, localIp);
        client.NoDelay = true;
        client.SendBufferSize = 512 * 1024;
        client.ReceiveBufferSize = 512 * 1024;

        using var connectCts = CancellationTokenSource.CreateLinkedTokenSource(token);
        connectCts.CancelAfter(6000);
        await client.ConnectAsync(route.IpAddress, ProtocolConstants.FilePort, connectCts.Token);
        using var stream = client.GetStream();

        var safeFileName = SecurityManager.SanitizeFileName(fileInfo.Name).Replace("|", "_").Replace("\n", "_");
        var safeLocalName = _localDeviceName.Replace("|", "_").Replace("\n", " ");
        var header = $"FILENAME:{safeFileName}|FILESIZE:{fileInfo.Length}|DEVICENAME:{safeLocalName}\n";
        await stream.WriteAsync(Encoding.UTF8.GetBytes(header), token);
        await stream.FlushAsync(token);

        var lineReader = await ReadLineAsync(stream, 5000, token);
        long offset = 0;
        if (!string.IsNullOrEmpty(lineReader))
        {
            var offsetPart = lineReader.Split("|DEVICENAME:")[0];
            if (offsetPart.StartsWith("OFFSET:", StringComparison.Ordinal) &&
                long.TryParse(offsetPart["OFFSET:".Length..], out var parsedOffset) &&
                parsedOffset > 0 && parsedOffset < fileInfo.Length)
            {
                offset = parsedOffset;
            }
        }

        int bufSize = ProtocolConstants.Buffer256Kb;
        await using var fs = new FileStream(filePath, FileMode.Open, FileAccess.Read, FileShare.Read, bufSize, useAsync: true);
        if (offset > 0) fs.Seek(offset, SeekOrigin.Begin);

        var buffer = new byte[bufSize];
        long totalSent = offset;
        var sw = Stopwatch.StartNew();
        long lastReportMs = 0;
        TransferSessionProgress?.Invoke(fileInfo.Name, offset, fileInfo.Length, 0, true);

        int read;
        while ((read = await fs.ReadAsync(buffer, token)) > 0)
        {
            while (_isPaused)
            {
                token.ThrowIfCancellationRequested();
                await Task.Delay(150, token);
            }
            await stream.WriteAsync(buffer.AsMemory(0, read), token);
            totalSent += read;
            await _bandwidth.ThrottleIfNeededAsync(read, localIp, transport, token);

            var elapsedMs = sw.ElapsedMilliseconds;
            if (elapsedMs - lastReportMs >= 80 || totalSent >= fileInfo.Length)
            {
                lastReportMs = elapsedMs;
                var pct = fileInfo.Length > 0 ? (int)Math.Clamp(totalSent * 100 / fileInfo.Length, 0, 100) : 100;
                var sec = Math.Max(0.05, sw.Elapsed.TotalSeconds);
                var bytesPerSec = (totalSent - offset) / sec;
                TransferProgress?.Invoke(fileInfo.Name, pct, bytesPerSec / (1024.0 * 1024.0), true);
                TransferSessionProgress?.Invoke(fileInfo.Name, totalSent, fileInfo.Length, bytesPerSec, true);
            }
        }
        await stream.FlushAsync(token);
        sw.Stop();

        var totalSec = Math.Max(0.01, sw.Elapsed.TotalSeconds);
        var avgSpeed = (totalSent - offset) / (1024.0 * 1024.0) / totalSec;
        TransferCompleted?.Invoke(new TransferLogEntry
        {
            FileName = fileInfo.Name,
            Direction = "Sent",
            PeerName = targetName,
            SizeText = FormatBytes(fileInfo.Length),
            SpeedText = $"{avgSpeed:F1} MB/s",
            TimeText = DateTime.Now.ToString("yyyy-MM-dd hh:mm tt"),
            SavedPath = filePath
        });
    }

    private bool IsIncomingPeerAllowedForFileTransfer(TcpClient client, string? claimedDevId, string? claimedType)
    {
        var remoteAddr = (client.Client.RemoteEndPoint as IPEndPoint)?.Address;
        if (remoteAddr == null) return false;
        if (IPAddress.IsLoopback(remoteAddr)) return true;

        var remoteIp = remoteAddr.ToString();
        if (NetworkInterfaceDetector.IsTailscaleIp(remoteIp)) return false;

        var regType = !string.IsNullOrWhiteSpace(claimedDevId) ? _registry.GetPeer(claimedDevId)?.DeviceType : null;
        var resolvedType = !string.IsNullOrWhiteSpace(claimedType) ? claimedType : regType;
        if (string.Equals(resolvedType, "PC", StringComparison.OrdinalIgnoreCase))
        {
            return true;
        }

        // Strict Phone <-> PC Hotspot Host isolation
        return _ifDetector.IsAllowedMobileHotspotHost(remoteIp);
    }

    public async Task HandleIncomingClientAsync(TcpClient client, CancellationToken serverToken)
    {
        using var linkedCts = CreateLinkedTransferCts(serverToken);
        var token = linkedCts.Token;
        try
        {
            using (client)
            {
                using var cancelSocketReg = token.Register(() => { try { client.Dispose(); } catch { } });
                client.NoDelay = true;
                client.ReceiveBufferSize = ProtocolConstants.Buffer2Mb;
                client.SendBufferSize = ProtocolConstants.Buffer2Mb;
                var rawStream = client.GetStream();

                var firstLine = await ReadLineAsync(rawStream, 8000, token);
                if (string.IsNullOrWhiteSpace(firstLine)) return;

                if (string.Equals(firstLine.Trim(), "PROBE", StringComparison.OrdinalIgnoreCase))
                {
                    await rawStream.WriteAsync("READY\n"u8.ToArray(), token);
                    await rawStream.FlushAsync(token);
                    return;
                }

                if (firstLine.StartsWith("TLS_HELLO|", StringComparison.Ordinal))
                {
                    await HandleV2TlsIncomingAsync(client, rawStream, firstLine, token);
                    return;
                }

                if (firstLine.Contains("FILENAME:", StringComparison.Ordinal))
                {
                    var remoteIp = ((IPEndPoint?)client.Client.RemoteEndPoint)?.Address.ToString() ?? "";
                    bool knownPc = _registry.GetAllPeersSnapshot().Any(p =>
                        string.Equals(p.DeviceType, "PC", StringComparison.OrdinalIgnoreCase) &&
                        string.Equals(p.IpAddress, remoteIp, StringComparison.OrdinalIgnoreCase));
                    if (!knownPc && !IsIncomingPeerAllowedForFileTransfer(client, null, "MOBILE"))
                    {
                        StatusMessage?.Invoke($"Blocked non-hotspot connection from {remoteIp}");
                        return;
                    }
                    await HandleLegacyV1IncomingAsync(client, rawStream, firstLine, token);
                }
            }
        }
        catch (OperationCanceledException) { }
        catch (Exception ex) when (token.IsCancellationRequested)
        {
            StatusMessage?.Invoke("Receive cancelled by user.");
        }
        catch (Exception ex)
        {
            StatusMessage?.Invoke($"Receive error: {ex.Message}");
        }
    }

    private async Task HandleV2TlsIncomingAsync(TcpClient client, NetworkStream rawStream, string tlsHelloLine, CancellationToken token)
    {
        var claimedDevId = ExtractField(tlsHelloLine, "DEVID:", "|");
        var claimedType = ExtractField(tlsHelloLine, "TYPE:", "|");
        var claimedFp = ExtractField(tlsHelloLine, "FP:", "|");

        if (!IsIncomingPeerAllowedForFileTransfer(client, claimedDevId, claimedType))
        {
            await rawStream.WriteAsync("AUTH_REJECT|REASON:HOTSPOT_HOST_ONLY\n"u8.ToArray(), token);
            await rawStream.FlushAsync(token);
            return;
        }

        var trusted = !string.IsNullOrWhiteSpace(claimedDevId) ? _security.GetTrustedPeer(claimedDevId) : null;
        if (trusted != null && !string.IsNullOrWhiteSpace(trusted.FingerprintSha256) &&
            !string.IsNullOrWhiteSpace(claimedFp) &&
            !string.Equals(trusted.FingerprintSha256, claimedFp, StringComparison.OrdinalIgnoreCase))
        {
            await rawStream.WriteAsync("AUTH_REJECT|REASON:FINGERPRINT_MISMATCH\n"u8.ToArray(), token);
            await rawStream.FlushAsync(token);
            return;
        }

        var readyLine = $"TLS_READY|VER:{ProtocolConstants.ProtocolVersion}|FP:{_security.LocalFingerprintSha256}|AUTH:OK\n";
        await rawStream.WriteAsync(Encoding.UTF8.GetBytes(readyLine), token);
        await rawStream.FlushAsync(token);

        var (sslStream, _) = await _security.AuthenticateServerAsTlsAsync(rawStream, claimedDevId, 5000, token);
        await using (sslStream)
        {
            var headerLine = await ReadLineAsync(sslStream, 8000, token);
            if (!headerLine.StartsWith("FILE_V2|", StringComparison.Ordinal)) return;

            var header = JsonSerializer.Deserialize<FileTransferHeaderV2>(
                headerLine["FILE_V2|".Length..],
                ProtocolConstants.JsonOptions);
            if (header == null || string.IsNullOrWhiteSpace(header.FileName)) return;

            var safeName = SecurityManager.SanitizeFileName(header.FileName);
            var saveMode = GetSaveModeFunc?.Invoke() ?? "DEFAULT";
            var askMode = saveMode == "ASK" && AskSaveFolderAsync != null;
            var targetBaseDir = GetEffectiveSaveFolderFunc?.Invoke() ?? Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.UserProfile), "Downloads", "Target");
            Directory.CreateDirectory(targetBaseDir);

            string partialPath;
            string finalIntendedPath;
            long resumeOffset = 0;
            string partialSha = "";

            if (askMode)
            {
                var stagingDir = GetDownloadsStagingDirFunc?.Invoke() ?? Path.Combine(targetBaseDir, "._staging");
                Directory.CreateDirectory(stagingDir);
                partialPath = Path.Combine(stagingDir, $"{header.TransferId}_{safeName}.part");
                finalIntendedPath = Path.Combine(targetBaseDir, safeName);
            }
            else
            {
                finalIntendedPath = SecurityManager.ResolveSafeSubPath(targetBaseDir, header.RelativePath, safeName);
                Directory.CreateDirectory(Path.GetDirectoryName(finalIntendedPath)!);
                var existingResume = _resumeManager.FindResumable(claimedDevId, header.RelativePath, header.TotalSize);
                if (existingResume != null && !string.IsNullOrWhiteSpace(existingResume.PartialFilePath) && File.Exists(existingResume.PartialFilePath))
                {
                    partialPath = existingResume.PartialFilePath;
                    resumeOffset = existingResume.TransferredBytes;
                    partialSha = await SecurityManager.ComputePartialSha256Async(partialPath, resumeOffset, token);
                }
                else
                {
                    partialPath = finalIntendedPath + ".targetpart";
                    if (File.Exists(partialPath))
                    {
                        var len = new FileInfo(partialPath).Length;
                        if (header.TotalSize > 0 && len < header.TotalSize)
                        {
                            resumeOffset = len;
                            partialSha = await SecurityManager.ComputePartialSha256Async(partialPath, resumeOffset, token);
                        }
                        else
                        {
                            File.Delete(partialPath);
                        }
                    }
                }
            }

            var offsetResp = new FileOffsetResponseV2
            {
                TransferId = header.TransferId,
                FileId = header.FileId,
                ResumeOffset = resumeOffset,
                PartialSha256 = partialSha,
                DeviceName = _localDeviceName,
                Accepted = true
            };
            await sslStream.WriteAsync(Encoding.UTF8.GetBytes($"OFFSET_V2|{JsonSerializer.Serialize(offsetResp, ProtocolConstants.JsonOptions)}\n"), token);
            await sslStream.FlushAsync(token);

            if (resumeOffset > 0)
            {
                var confirmLine = await ReadLineAsync(sslStream, 5000, token);
                if (confirmLine.StartsWith("RESUME_CONFIRM|OFFSET:", StringComparison.Ordinal) &&
                    long.TryParse(confirmLine["RESUME_CONFIRM|OFFSET:".Length..].Trim(), out var confirmedOffset) &&
                    confirmedOffset >= 0 && confirmedOffset <= resumeOffset)
                {
                    resumeOffset = confirmedOffset;
                }
                else
                {
                    resumeOffset = 0;
                }
            }

            int bufSize = Math.Clamp(header.ChunkSize, ProtocolConstants.Buffer256Kb, ProtocolConstants.Buffer2Mb);
            _resumeManager.UpsertRecord(
                header.TransferId,
                header.FileId,
                claimedDevId,
                safeName,
                header.RelativePath,
                finalIntendedPath,
                partialPath,
                header.TotalSize,
                resumeOffset,
                bufSize,
                header.Sha256,
                TransferJobState.InProgress);

            TransferSessionProgress?.Invoke(safeName, resumeOffset, Math.Max(header.TotalSize, resumeOffset), 0, false);
            var mode = resumeOffset > 0 ? FileMode.Append : FileMode.Create;
            long totalReceived = resumeOffset;
            var sw = Stopwatch.StartNew();
            using var inlineHash = resumeOffset == 0 ? IncrementalHash.CreateHash(HashAlgorithmName.SHA256) : null;

            await using (var fs = new FileStream(partialPath, mode, FileAccess.Write, FileShare.None, bufSize, useAsync: true))
            {
                var buffer = new byte[bufSize];
                long lastReportMs = 0;
                long remaining = header.TotalSize > 0 ? Math.Max(0, header.TotalSize - resumeOffset) : long.MaxValue;

                while (remaining > 0)
                {
                    var toRead = (int)Math.Min(buffer.Length, remaining);
                    var bytesRead = await sslStream.ReadAsync(buffer.AsMemory(0, toRead), token);
                    if (bytesRead <= 0) break;

                    inlineHash?.AppendData(buffer, 0, bytesRead);
                    await fs.WriteAsync(buffer.AsMemory(0, bytesRead), token);
                    totalReceived += bytesRead;
                    if (header.TotalSize > 0) remaining -= bytesRead;

                    var elapsedMs = sw.ElapsedMilliseconds;
                    if (elapsedMs - lastReportMs >= 80 || (header.TotalSize > 0 && totalReceived >= header.TotalSize))
                    {
                        lastReportMs = elapsedMs;
                        var pct = header.TotalSize > 0 ? (int)Math.Clamp(totalReceived * 100 / header.TotalSize, 0, 100) : 50;
                        var sec = Math.Max(0.05, sw.Elapsed.TotalSeconds);
                        var bytesPerSec = (totalReceived - resumeOffset) / sec;
                        TransferProgress?.Invoke(safeName, pct, bytesPerSec / (1024.0 * 1024.0), false);
                        TransferSessionProgress?.Invoke(safeName, totalReceived, Math.Max(header.TotalSize, totalReceived), bytesPerSec, false);
                    }
                }
                await fs.FlushAsync(token);
            }
            sw.Stop();

            var actualHash = inlineHash != null
                ? Convert.ToHexString(inlineHash.GetHashAndReset()).ToLowerInvariant()
                : await SecurityManager.ComputeFileSha256Async(partialPath, token);
            bool hashOk = string.IsNullOrWhiteSpace(header.Sha256) ||
                          string.Equals(actualHash, header.Sha256, StringComparison.OrdinalIgnoreCase);

            var doneAck = new FileDoneAckV2
            {
                TransferId = header.TransferId,
                FileId = header.FileId,
                Verified = hashOk && (header.TotalSize <= 0 || totalReceived == header.TotalSize),
                ReceivedSha256 = actualHash,
                BytesReceived = totalReceived,
                Error = hashOk ? "" : $"SHA-256 mismatch (expected {header.Sha256}, got {actualHash})"
            };

            if (!doneAck.Verified)
            {
                try { File.Delete(partialPath); } catch { }
                _resumeManager.UpsertRecord(
                    header.TransferId, header.FileId, claimedDevId, safeName, header.RelativePath,
                    finalIntendedPath, partialPath, header.TotalSize, 0, bufSize, header.Sha256, TransferJobState.Failed);
                await sslStream.WriteAsync(Encoding.UTF8.GetBytes($"FILE_DONE_V2|{JsonSerializer.Serialize(doneAck, ProtocolConstants.JsonOptions)}\n"), token);
                await sslStream.FlushAsync(token);
                StatusMessage?.Invoke($"Integrity failure on {safeName}: {doneAck.Error}");
                return;
            }

            string finalPath = finalIntendedPath;
            if (askMode && AskSaveFolderAsync != null)
            {
                await sslStream.WriteAsync(Encoding.UTF8.GetBytes($"FILE_DONE_V2|{JsonSerializer.Serialize(doneAck, ProtocolConstants.JsonOptions)}\n"), token);
                await sslStream.FlushAsync(token);

                var chosenDir = await AskSaveFolderAsync(safeName, header.SenderDeviceName);
                if (string.IsNullOrWhiteSpace(chosenDir))
                {
                    try { File.Delete(partialPath); } catch { }
                    _resumeManager.MarkCompleted(claimedDevId, header.RelativePath, header.TotalSize);
                    return;
                }
                Directory.CreateDirectory(chosenDir);
                finalPath = SecurityManager.ResolveSafeSubPath(chosenDir, header.RelativePath, safeName);
                Directory.CreateDirectory(Path.GetDirectoryName(finalPath)!);
                if (File.Exists(finalPath)) finalPath = GetUniquePath(finalPath);
                File.Move(partialPath, finalPath);
            }
            else
            {
                if (File.Exists(finalPath)) finalPath = GetUniquePath(finalPath);
                File.Move(partialPath, finalPath);
                await sslStream.WriteAsync(Encoding.UTF8.GetBytes($"FILE_DONE_V2|{JsonSerializer.Serialize(doneAck, ProtocolConstants.JsonOptions)}\n"), token);
                await sslStream.FlushAsync(token);
            }

            _resumeManager.MarkCompleted(claimedDevId, header.RelativePath, header.TotalSize);

            var finalBytesPerSec = (totalReceived - resumeOffset) / Math.Max(0.01, sw.Elapsed.TotalSeconds);
            TransferProgress?.Invoke(safeName, 100, finalBytesPerSec / (1024.0 * 1024.0), false);
            TransferSessionProgress?.Invoke(safeName, totalReceived, Math.Max(header.TotalSize, totalReceived), finalBytesPerSec, false);

            TransferCompleted?.Invoke(new TransferLogEntry
            {
                FileName = Path.GetFileName(finalPath),
                Direction = "Received",
                PeerName = string.IsNullOrWhiteSpace(header.SenderDeviceName) ? "Peer" : header.SenderDeviceName,
                SizeText = FormatBytes(totalReceived),
                SpeedText = $"{finalBytesPerSec / (1024.0 * 1024.0):F1} MB/s",
                TimeText = DateTime.Now.ToString("yyyy-MM-dd hh:mm tt"),
                SavedPath = finalPath
            });
        }
    }

    private async Task HandleLegacyV1IncomingAsync(TcpClient client, NetworkStream stream, string metadataLine, CancellationToken token)
    {
        var rawName = ExtractField(metadataLine, "FILENAME:", "|FILESIZE:");
        var safeName = SecurityManager.SanitizeFileName(rawName);

        long.TryParse(ExtractField(metadataLine, "|FILESIZE:", "|DEVICENAME:"), out var fileSize);
        var senderName = metadataLine.Contains("|DEVICENAME:", StringComparison.Ordinal)
            ? metadataLine.Split("|DEVICENAME:")[1].Trim()
            : ((IPEndPoint?)client.Client.RemoteEndPoint)?.Address.ToString() ?? "Mobile";

        var saveMode = GetSaveModeFunc?.Invoke() ?? "DEFAULT";
        var askMode = saveMode == "ASK" && AskSaveFolderAsync != null;
        var targetBaseDir = GetEffectiveSaveFolderFunc?.Invoke() ?? Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.UserProfile), "Downloads", "Target");
        Directory.CreateDirectory(targetBaseDir);

        string writePath;
        long resumeOffset = 0;
        if (askMode)
        {
            var stagingDir = GetDownloadsStagingDirFunc?.Invoke() ?? Path.Combine(targetBaseDir, "._staging");
            Directory.CreateDirectory(stagingDir);
            writePath = Path.Combine(stagingDir, $"{Guid.NewGuid():N}_{safeName}");
        }
        else
        {
            writePath = Path.Combine(targetBaseDir, safeName);
            if (File.Exists(writePath))
            {
                var existingLen = new FileInfo(writePath).Length;
                if (fileSize > 0 && existingLen < fileSize) resumeOffset = existingLen;
                else writePath = GetUniquePath(writePath);
            }
        }

        var ack = $"OFFSET:{resumeOffset}|DEVICENAME:{_localDeviceName.Replace("|", "_")}\n";
        await stream.WriteAsync(Encoding.UTF8.GetBytes(ack), token);
        await stream.FlushAsync(token);

        TransferSessionProgress?.Invoke(safeName, resumeOffset, Math.Max(fileSize, resumeOffset), 0, false);
        var mode = resumeOffset > 0 ? FileMode.Append : FileMode.Create;
        long totalReceived = resumeOffset;
        var sw = Stopwatch.StartNew();

        await using (var fs = new FileStream(writePath, mode, FileAccess.Write, FileShare.None, ProtocolConstants.Buffer256Kb, useAsync: true))
        {
            var buffer = new byte[ProtocolConstants.Buffer256Kb];
            long lastReportMs = 0;
            int bytesRead;
            while ((bytesRead = await stream.ReadAsync(buffer, token)) > 0)
            {
                await fs.WriteAsync(buffer.AsMemory(0, bytesRead), token);
                totalReceived += bytesRead;

                var elapsedMs = sw.ElapsedMilliseconds;
                if (elapsedMs - lastReportMs >= 80 || (fileSize > 0 && totalReceived >= fileSize))
                {
                    lastReportMs = elapsedMs;
                    var pct = fileSize > 0 ? (int)Math.Clamp(totalReceived * 100 / fileSize, 0, 100) : 50;
                    var sec = Math.Max(0.05, sw.Elapsed.TotalSeconds);
                    var bytesPerSec = (totalReceived - resumeOffset) / sec;
                    TransferProgress?.Invoke(safeName, pct, bytesPerSec / (1024.0 * 1024.0), false);
                    TransferSessionProgress?.Invoke(safeName, totalReceived, Math.Max(fileSize, totalReceived), bytesPerSec, false);
                }
            }
            await fs.FlushAsync(token);
        }
        sw.Stop();
        var finalBytesPerSec = (totalReceived - resumeOffset) / Math.Max(0.01, sw.Elapsed.TotalSeconds);
        TransferProgress?.Invoke(safeName, 100, finalBytesPerSec / (1024.0 * 1024.0), false);
        TransferSessionProgress?.Invoke(safeName, totalReceived, Math.Max(fileSize, totalReceived), finalBytesPerSec, false);

        string finalPath = writePath;
        if (askMode && AskSaveFolderAsync != null)
        {
            var chosenDir = await AskSaveFolderAsync(safeName, senderName);
            if (string.IsNullOrWhiteSpace(chosenDir))
            {
                try { File.Delete(writePath); } catch { }
                return;
            }
            Directory.CreateDirectory(chosenDir);
            finalPath = Path.Combine(chosenDir, safeName);
            if (File.Exists(finalPath)) finalPath = GetUniquePath(finalPath);
            File.Move(writePath, finalPath);
        }

        TransferCompleted?.Invoke(new TransferLogEntry
        {
            FileName = Path.GetFileName(finalPath),
            Direction = "Received",
            PeerName = senderName,
            SizeText = FormatBytes(totalReceived),
            SpeedText = $"{finalBytesPerSec / (1024.0 * 1024.0):F1} MB/s",
            TimeText = DateTime.Now.ToString("yyyy-MM-dd hh:mm tt"),
            SavedPath = finalPath
        });
    }

    private void AdaptBufferFromThroughput(double mbps)
    {
        if (mbps >= 45.0) _adaptiveBufferSize = ProtocolConstants.Buffer2Mb;
        else if (mbps >= 15.0) _adaptiveBufferSize = ProtocolConstants.Buffer1Mb;
        else _adaptiveBufferSize = ProtocolConstants.Buffer512Kb;
    }

    private static async Task<string> ReadLineAsync(Stream stream, int timeoutMs, CancellationToken token)
    {
        using var cts = CancellationTokenSource.CreateLinkedTokenSource(token);
        cts.CancelAfter(timeoutMs);
        var bytes = new List<byte>(256);
        var buf = new byte[1];
        while (bytes.Count < 65536)
        {
            int n = await stream.ReadAsync(buf, cts.Token);
            if (n <= 0) break;
            if (buf[0] == (byte)'\n') break;
            if (buf[0] != (byte)'\r') bytes.Add(buf[0]);
        }
        return Encoding.UTF8.GetString(bytes.ToArray());
    }

    private static string ExtractField(string line, string startMarker, string endMarker)
    {
        var startIdx = line.IndexOf(startMarker, StringComparison.Ordinal);
        if (startIdx < 0) return "";
        startIdx += startMarker.Length;
        var endIdx = line.IndexOf(endMarker, startIdx, StringComparison.Ordinal);
        return endIdx < 0 ? line[startIdx..] : line[startIdx..endIdx];
    }

    private static string GetUniquePath(string path)
    {
        var dir = Path.GetDirectoryName(path)!;
        var name = Path.GetFileNameWithoutExtension(path);
        var ext = Path.GetExtension(path);
        int count = 1;
        string candidate;
        do
        {
            candidate = Path.Combine(dir, $"{name}_{count}{ext}");
            count++;
        } while (File.Exists(candidate));
        return candidate;
    }

    private static string FormatBytes(long bytes)
    {
        if (bytes < 1024) return $"{bytes} B";
        if (bytes < 1024 * 1024) return $"{bytes / 1024.0:F1} KB";
        if (bytes < 1024 * 1024 * 1024) return $"{bytes / (1024.0 * 1024.0):F2} MB";
        return $"{bytes / (1024.0 * 1024.0 * 1024.0):F2} GB";
    }
}
