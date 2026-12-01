using System.IO;
using System.Net.Security;
using System.Net.Sockets;
using System.Security.Authentication;
using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;
using System.Text;
using System.Text.Json;

namespace TargetPC.Engine;

public sealed class SecurityManager
{
    private readonly string _securityDir;
    private readonly string _certPath;
    private readonly string _trustedPeersPath;
    private readonly object _lock = new();
    private readonly Dictionary<string, TrustedPeerRecord> _trustedPeers = new(StringComparer.OrdinalIgnoreCase);

    public X509Certificate2 LocalCertificate { get; }
    public string LocalFingerprintSha256 { get; }

    public SecurityManager(string appDataDir, string localDeviceId)
    {
        _securityDir = Path.Combine(appDataDir, "security");
        Directory.CreateDirectory(_securityDir);
        _certPath = Path.Combine(_securityDir, "target_device_cert.pfx");
        _trustedPeersPath = Path.Combine(_securityDir, "trusted_peers.json");

        LocalCertificate = LoadOrCreateCertificate(localDeviceId);
        LocalFingerprintSha256 = ComputeCertFingerprint(LocalCertificate);
        LoadTrustedPeers();
    }

    private X509Certificate2 LoadOrCreateCertificate(string deviceId)
    {
        try
        {
            if (File.Exists(_certPath))
            {
#pragma warning disable SYSLIB0057
                var cert = new X509Certificate2(
                    _certPath,
                    (string?)null,
                    X509KeyStorageFlags.Exportable);
#pragma warning restore SYSLIB0057
                if (cert.HasPrivateKey && cert.NotAfter > DateTime.UtcNow.AddDays(30))
                {
                    return cert;
                }
            }
        }
        catch { }

        using var rsa = RSA.Create(2048);
        var req = new CertificateRequest(
            $"CN=TARGET-{SanitizeFileName(deviceId)}, O=Phynex, OU=TARGET_P2P",
            rsa,
            HashAlgorithmName.SHA256,
            RSASignaturePadding.Pkcs1);

        req.CertificateExtensions.Add(new X509BasicConstraintsExtension(false, false, 0, true));
        req.CertificateExtensions.Add(new X509KeyUsageExtension(
            X509KeyUsageFlags.DigitalSignature | X509KeyUsageFlags.KeyEncipherment,
            critical: true));
        req.CertificateExtensions.Add(new X509EnhancedKeyUsageExtension(
            [new Oid("1.3.6.1.5.5.7.3.1"), new Oid("1.3.6.1.5.5.7.3.2")],
            critical: false));

        var created = req.CreateSelfSigned(DateTimeOffset.UtcNow.AddDays(-1), DateTimeOffset.UtcNow.AddYears(10));
        var pfxBytes = created.Export(X509ContentType.Pfx);
        File.WriteAllBytes(_certPath, pfxBytes);
#pragma warning disable SYSLIB0057
        return new X509Certificate2(pfxBytes, (string?)null, X509KeyStorageFlags.Exportable);
#pragma warning restore SYSLIB0057
    }

    public static string ComputeCertFingerprint(X509Certificate cert)
    {
        var hash = SHA256.HashData(cert.GetRawCertData());
        return Convert.ToHexString(hash).ToLowerInvariant();
    }

    public TrustedPeerRecord? GetTrustedPeer(string deviceId)
    {
        if (string.IsNullOrWhiteSpace(deviceId)) return null;
        lock (_lock)
        {
            return _trustedPeers.TryGetValue(deviceId, out var rec) ? rec : null;
        }
    }

    public List<TrustedPeerRecord> GetAllTrustedPeers()
    {
        lock (_lock) return _trustedPeers.Values.ToList();
    }

    public bool IsPeerPaired(string deviceId)
    {
        var peer = GetTrustedPeer(deviceId);
        return peer != null && peer.RequireTls && !string.IsNullOrWhiteSpace(peer.FingerprintSha256);
    }

    public void TrustOrUpdatePeer(string deviceId, string deviceName, string deviceType, string fingerprintSha256, string? sharedSecretHex = null)
    {
        if (string.IsNullOrWhiteSpace(deviceId)) return;
        var now = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
        lock (_lock)
        {
            if (!_trustedPeers.TryGetValue(deviceId, out var existing))
            {
                existing = new TrustedPeerRecord
                {
                    DeviceId = deviceId,
                    PairedAtUtcMs = now
                };
                _trustedPeers[deviceId] = existing;
            }
            existing.DeviceName = string.IsNullOrWhiteSpace(deviceName) ? existing.DeviceName : deviceName;
            existing.DeviceType = string.IsNullOrWhiteSpace(deviceType) ? existing.DeviceType : deviceType;
            if (!string.IsNullOrWhiteSpace(fingerprintSha256))
                existing.FingerprintSha256 = fingerprintSha256.Trim().ToLowerInvariant();
            if (!string.IsNullOrWhiteSpace(sharedSecretHex))
                existing.SharedSecretHex = sharedSecretHex.Trim().ToLowerInvariant();
            existing.RequireTls = true;
            existing.LastAuthenticatedUtcMs = now;
            SaveTrustedPeersLocked();
        }
    }

    public void RevokeTrustedPeer(string deviceId)
    {
        lock (_lock)
        {
            if (_trustedPeers.Remove(deviceId))
            {
                SaveTrustedPeersLocked();
            }
        }
    }

    public async Task<SslStream> AuthenticateClientAsTlsAsync(
        NetworkStream networkStream,
        string targetHost,
        string? expectedPeerDeviceId,
        string? expectedFingerprint,
        int authTimeoutMs = 5000,
        CancellationToken token = default)
    {
        var pinned = !string.IsNullOrWhiteSpace(expectedFingerprint)
            ? expectedFingerprint.Trim().ToLowerInvariant()
            : (!string.IsNullOrWhiteSpace(expectedPeerDeviceId) ? GetTrustedPeer(expectedPeerDeviceId)?.FingerprintSha256 : null);

        var ssl = new SslStream(
            networkStream,
            leaveInnerStreamOpen: false,
            userCertificateValidationCallback: (_, cert, _, _) =>
            {
                if (cert == null) return false;
                var remoteFp = ComputeCertFingerprint(cert);
                if (!string.IsNullOrWhiteSpace(pinned))
                {
                    return CryptographicOperations.FixedTimeEquals(
                        Encoding.ASCII.GetBytes(remoteFp),
                        Encoding.ASCII.GetBytes(pinned));
                }
                return true; // Initial TOFU/QR-verified connection where fingerprint is pinned on pairing
            });

        using var timeoutCts = CancellationTokenSource.CreateLinkedTokenSource(token);
        timeoutCts.CancelAfter(authTimeoutMs);

        var opts = new SslClientAuthenticationOptions
        {
            TargetHost = string.IsNullOrWhiteSpace(targetHost) ? "target-p2p" : targetHost,
            EnabledSslProtocols = SslProtocols.Tls12 | SslProtocols.Tls13,
            ClientCertificates = [LocalCertificate],
            CertificateRevocationCheckMode = X509RevocationMode.NoCheck
        };

        await ssl.AuthenticateAsClientAsync(opts, timeoutCts.Token);
        return ssl;
    }

    public async Task<(SslStream Stream, string RemoteFingerprint)> AuthenticateServerAsTlsAsync(
        NetworkStream networkStream,
        string? claimedDeviceId,
        int authTimeoutMs = 5000,
        CancellationToken token = default)
    {
        var trusted = !string.IsNullOrWhiteSpace(claimedDeviceId) ? GetTrustedPeer(claimedDeviceId) : null;
        bool requireMutualCert = trusted != null && !string.IsNullOrWhiteSpace(trusted.FingerprintSha256);
        string remoteFp = "";

        var ssl = new SslStream(
            networkStream,
            leaveInnerStreamOpen: false,
            userCertificateValidationCallback: (_, cert, _, _) =>
            {
                if (cert != null)
                {
                    remoteFp = ComputeCertFingerprint(cert);
                }
                if (requireMutualCert)
                {
                    return !string.IsNullOrWhiteSpace(remoteFp) &&
                           CryptographicOperations.FixedTimeEquals(
                               Encoding.ASCII.GetBytes(remoteFp),
                               Encoding.ASCII.GetBytes(trusted!.FingerprintSha256));
                }
                return true;
            });

        using var timeoutCts = CancellationTokenSource.CreateLinkedTokenSource(token);
        timeoutCts.CancelAfter(authTimeoutMs);

        var opts = new SslServerAuthenticationOptions
        {
            ServerCertificate = LocalCertificate,
            ClientCertificateRequired = requireMutualCert,
            EnabledSslProtocols = SslProtocols.Tls12 | SslProtocols.Tls13,
            CertificateRevocationCheckMode = X509RevocationMode.NoCheck
        };

        await ssl.AuthenticateAsServerAsync(opts, timeoutCts.Token);
        return (ssl, remoteFp);
    }

    public static string GenerateSecureNonceHex(int numBytes = 16)
    {
        return Convert.ToHexString(RandomNumberGenerator.GetBytes(numBytes)).ToLowerInvariant();
    }

    public static string ComputeHmacSha256Hex(string secretHexOrUtf8, string message)
    {
        var key = Encoding.UTF8.GetBytes(secretHexOrUtf8);
        var data = Encoding.UTF8.GetBytes(message);
        return Convert.ToHexString(HMACSHA256.HashData(key, data)).ToLowerInvariant();
    }

    public static bool VerifyHmacSha256Hex(string secretHexOrUtf8, string message, string candidateHex)
    {
        if (string.IsNullOrWhiteSpace(candidateHex)) return false;
        var expected = ComputeHmacSha256Hex(secretHexOrUtf8, message);
        var a = Encoding.ASCII.GetBytes(expected);
        var b = Encoding.ASCII.GetBytes(candidateHex.Trim().ToLowerInvariant());
        return a.Length == b.Length && CryptographicOperations.FixedTimeEquals(a, b);
    }

    public static async Task<string> ComputeFileSha256Async(string filePath, CancellationToken token = default)
    {
        await using var fs = new FileStream(filePath, FileMode.Open, FileAccess.Read, FileShare.Read, ProtocolConstants.Buffer512Kb, useAsync: true);
        using var sha = SHA256.Create();
        var hash = await sha.ComputeHashAsync(fs, token);
        return Convert.ToHexString(hash).ToLowerInvariant();
    }

    public static async Task<string> ComputePartialSha256Async(string filePath, long maxBytes, CancellationToken token = default)
    {
        if (maxBytes <= 0 || !File.Exists(filePath)) return "";
        await using var fs = new FileStream(filePath, FileMode.Open, FileAccess.Read, FileShare.Read, ProtocolConstants.Buffer256Kb, useAsync: true);
        using var sha = SHA256.Create();
        var buffer = new byte[ProtocolConstants.Buffer256Kb];
        long remaining = maxBytes;
        while (remaining > 0)
        {
            var toRead = (int)Math.Min(buffer.Length, remaining);
            var read = await fs.ReadAsync(buffer.AsMemory(0, toRead), token);
            if (read <= 0) break;
            sha.TransformBlock(buffer, 0, read, null, 0);
            remaining -= read;
        }
        sha.TransformFinalBlock([], 0, 0);
        return Convert.ToHexString(sha.Hash ?? []).ToLowerInvariant();
    }

    public static string SanitizeFileName(string rawName)
    {
        var baseName = Path.GetFileName((rawName ?? "").Replace('\\', '/').Trim());
        if (string.IsNullOrWhiteSpace(baseName) || baseName is "." or "..")
        {
            return $"received_{DateTime.UtcNow:yyyyMMdd_HHmmss}";
        }
        var invalid = Path.GetInvalidFileNameChars();
        var sb = new StringBuilder(baseName.Length);
        foreach (var ch in baseName)
        {
            sb.Append(Array.IndexOf(invalid, ch) >= 0 ? '_' : ch);
        }
        return sb.ToString();
    }

    public static string ResolveSafeSubPath(string rootDir, string? relativePath, string fallbackFileName)
    {
        var fullRoot = Path.GetFullPath(rootDir);
        if (!fullRoot.EndsWith(Path.DirectorySeparatorChar))
        {
            fullRoot += Path.DirectorySeparatorChar;
        }

        if (string.IsNullOrWhiteSpace(relativePath))
        {
            var safeLeaf = SanitizeFileName(fallbackFileName);
            return Path.Combine(rootDir, safeLeaf);
        }

        var segments = relativePath
            .Replace('\\', '/')
            .Split('/', StringSplitOptions.RemoveEmptyEntries)
            .Where(s => s != "." && s != "..")
            .Select(SanitizeFileName)
            .ToArray();

        if (segments.Length == 0)
        {
            return Path.Combine(rootDir, SanitizeFileName(fallbackFileName));
        }

        var combined = Path.GetFullPath(Path.Combine([rootDir, .. segments]));
        if (!combined.StartsWith(fullRoot, StringComparison.OrdinalIgnoreCase))
        {
            throw new InvalidOperationException("Rejected path traversal attempt in relative path.");
        }
        return combined;
    }

    private void LoadTrustedPeers()
    {
        try
        {
            if (!File.Exists(_trustedPeersPath)) return;
            var list = JsonSerializer.Deserialize<List<TrustedPeerRecord>>(
                File.ReadAllText(_trustedPeersPath),
                ProtocolConstants.JsonOptions) ?? [];
            lock (_lock)
            {
                _trustedPeers.Clear();
                foreach (var item in list.Where(x => !string.IsNullOrWhiteSpace(x.DeviceId)))
                {
                    _trustedPeers[item.DeviceId] = item;
                }
            }
        }
        catch { }
    }

    private void SaveTrustedPeersLocked()
    {
        try
        {
            File.WriteAllText(_trustedPeersPath, JsonSerializer.Serialize(_trustedPeers.Values.ToList(), ProtocolConstants.JsonOptions));
        }
        catch { }
    }
}
