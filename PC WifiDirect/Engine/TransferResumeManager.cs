using System.IO;
using System.Text.Json;

namespace TargetPC.Engine;

public sealed class TransferResumeManager
{
    private readonly string _transfersDir;
    private readonly string _resumeFile;
    private readonly object _lock = new();
    private readonly Dictionary<string, TransferResumeRecord> _records = new(StringComparer.OrdinalIgnoreCase);

    public TransferResumeManager(string appDataDir)
    {
        _transfersDir = Path.Combine(appDataDir, "transfers");
        Directory.CreateDirectory(_transfersDir);
        _resumeFile = Path.Combine(_transfersDir, "resume_state.json");
        Load();
    }

    public static string BuildKey(string peerDeviceId, string relativeOrFileName, long totalSize)
    {
        return $"{peerDeviceId}|{relativeOrFileName}|{totalSize}";
    }

    public TransferResumeRecord? FindResumable(string peerDeviceId, string relativeOrFileName, long totalSize)
    {
        var key = BuildKey(peerDeviceId, relativeOrFileName, totalSize);
        lock (_lock)
        {
            if (!_records.TryGetValue(key, out var rec)) return null;
            if (rec.State == TransferJobState.Completed) return null;
            if (!string.IsNullOrWhiteSpace(rec.PartialFilePath) && File.Exists(rec.PartialFilePath))
            {
                var len = new FileInfo(rec.PartialFilePath).Length;
                rec.TransferredBytes = Math.Min(len, totalSize);
                rec.ChunkOffset = rec.TransferredBytes;
                return rec;
            }
            return null;
        }
    }

    public TransferResumeRecord UpsertRecord(
        string transferId,
        string fileId,
        string peerDeviceId,
        string fileName,
        string relativePath,
        string sourceOrTargetPath,
        string partialPath,
        long totalSize,
        long transferredBytes,
        int chunkSize,
        string fileHash,
        TransferJobState state)
    {
        var relKey = string.IsNullOrWhiteSpace(relativePath) ? fileName : relativePath;
        var key = BuildKey(peerDeviceId, relKey, totalSize);
        lock (_lock)
        {
            var rec = new TransferResumeRecord
            {
                TransferId = transferId,
                FileId = fileId,
                PeerDeviceId = peerDeviceId,
                FileName = fileName,
                RelativePath = relativePath,
                SourcePath = sourceOrTargetPath,
                PartialFilePath = partialPath,
                TotalSize = totalSize,
                TransferredBytes = transferredBytes,
                ChunkOffset = transferredBytes,
                ChunkSize = chunkSize,
                FileHash = fileHash,
                State = state,
                UpdatedAtUtcMs = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds()
            };
            _records[key] = rec;
            SaveLocked();
            return rec;
        }
    }

    public void MarkCompleted(string peerDeviceId, string relativeOrFileName, long totalSize)
    {
        var key = BuildKey(peerDeviceId, relativeOrFileName, totalSize);
        lock (_lock)
        {
            if (_records.Remove(key))
            {
                SaveLocked();
            }
        }
    }

    public List<TransferResumeRecord> GetActiveOrPaused()
    {
        lock (_lock)
        {
            return _records.Values
                .Where(r => r.State is TransferJobState.Paused or TransferJobState.InProgress or TransferJobState.Failed)
                .OrderByDescending(r => r.UpdatedAtUtcMs)
                .ToList();
        }
    }

    private void Load()
    {
        try
        {
            if (!File.Exists(_resumeFile)) return;
            var list = JsonSerializer.Deserialize<List<TransferResumeRecord>>(
                File.ReadAllText(_resumeFile),
                ProtocolConstants.JsonOptions) ?? [];
            lock (_lock)
            {
                _records.Clear();
                foreach (var r in list)
                {
                    var relKey = string.IsNullOrWhiteSpace(r.RelativePath) ? r.FileName : r.RelativePath;
                    _records[BuildKey(r.PeerDeviceId, relKey, r.TotalSize)] = r;
                }
            }
        }
        catch { }
    }

    private void SaveLocked()
    {
        try
        {
            File.WriteAllText(_resumeFile, JsonSerializer.Serialize(_records.Values.ToList(), ProtocolConstants.JsonOptions));
        }
        catch { }
    }
}
