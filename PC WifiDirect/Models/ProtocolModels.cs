namespace TargetPC.Models;

public enum DeviceKind
{
    MOBILE,
    PC
}

public enum MessageContentKind
{
    TEXT,
    AUDIO,
    STICKER,
    GIF
}

public enum MessageDeliveryStatus
{
    PENDING,
    SENT,
    DELIVERED,
    READ
}

public class PeerDevice
{
    public string DeviceId { get; set; } = "";
    public string DeviceName { get; set; } = "";
    public string DeviceType { get; set; } = "MOBILE";
    public string IpAddress { get; set; } = "";
    public string TailscaleIp { get; set; } = "";
    public bool IsOnline { get; set; }
    public bool ReceivingFiles { get; set; }
    public long LastSeenMs { get; set; }
    public int UnreadCount { get; set; }

    public string DisplayBadge => DeviceType == "PC" ? "Windows PC" : "Android Mobile";
    public string AvatarInitial => string.IsNullOrWhiteSpace(DeviceName) ? "?" : DeviceName.Trim()[..1].ToUpperInvariant();
    public string StatusLine => IsOnline
        ? "Online" + (ReceivingFiles ? " • Ready to Receive" : "")
        : "Offline • Queued";
    public string LastMessagePreview { get; set; } = "Tap to start chatting";
    public string LastMessageTime { get; set; } = "";
    public long LastActivityMs { get; set; }
}

public class ChatMessage
{
    public string MessageId { get; set; } = "";
    public string ConversationId { get; set; } = "";
    public string SenderId { get; set; } = "";
    public string SenderName { get; set; } = "";
    public string SenderType { get; set; } = "PC";
    public string TargetId { get; set; } = "";
    public string ContentType { get; set; } = "TEXT";
    public string Text { get; set; } = "";
    public string? AudioFilePath { get; set; }
    public string AudioExt { get; set; } = "wav";
    public long AudioDurationMs { get; set; }
    public string? MediaFilePath { get; set; }
    public long Timestamp { get; set; }
    public bool IsFromMe { get; set; }
    public MessageDeliveryStatus Status { get; set; } = MessageDeliveryStatus.PENDING;
    public bool IsEdited { get; set; }
    public bool IsDeletedForAll { get; set; }
    public bool IsPinned { get; set; }
    public Dictionary<string, string> Reactions { get; set; } = new();
    public string? ReplyToMessageId { get; set; }
    public string? ReplyToSenderName { get; set; }
    public string? ReplyToPreview { get; set; }

    // View helper properties populated before binding
    public string DateHeaderText { get; set; } = "";
    public bool ShowDateHeader => !string.IsNullOrEmpty(DateHeaderText);
    public bool HasReply => !IsDeletedForAll && !string.IsNullOrWhiteSpace(ReplyToPreview);
    public string ReplySenderLabel => string.IsNullOrWhiteSpace(ReplyToSenderName) ? "Message" : ReplyToSenderName;

    public bool IsAudio => !IsDeletedForAll && ContentType == "AUDIO";
    public bool IsMedia => !IsDeletedForAll && (ContentType == "STICKER" || ContentType == "GIF") && !string.IsNullOrWhiteSpace(MediaFilePath);
    public bool IsText => IsDeletedForAll || (!IsAudio && !IsMedia);
    public string DisplayText => IsDeletedForAll ? "🚫 This message was deleted" : Text;
    public bool IsExpanded { get; set; }
    public bool IsLongMessage
    {
        get
        {
            if (IsDeletedForAll || !IsText || string.IsNullOrEmpty(Text)) return false;
            int lines = Text.Split('\n').Length;
            return lines >= 20 || Text.Length > 880;
        }
    }
    public string DisplayCollapsedText
    {
        get
        {
            if (IsDeletedForAll) return "🚫 This message was deleted";
            if (!IsLongMessage || IsExpanded) return Text;
            var split = Text.Split('\n');
            if (split.Length >= 20)
            {
                return string.Join("\n", split.Take(19)) + "\n...";
            }
            return Text.Length > 820 ? Text[..820] + "..." : Text;
        }
    }
    public string ExpandButtonText => IsExpanded ? "⌃ Show less" : "⌄ Read more";
    public string AudioFileNameText => string.IsNullOrWhiteSpace(AudioFilePath) ? "Voice Message" : System.IO.Path.GetFileName(AudioFilePath);
    public string PinMenuHeader => IsPinned ? "📌 Unpin" : "📌 Pin";

    private Services.LinkPreviewMeta? CachedLinkMeta => IsDeletedForAll || !IsText ? null : Services.LinkPreviewHelper.ResolveMeta(Text);
    public bool HasLink => CachedLinkMeta != null;
    public string LinkUrl => CachedLinkMeta?.Url ?? "";
    public string LinkHost => CachedLinkMeta?.Host ?? "";
    public string LinkAppTitle => CachedLinkMeta?.DisplayTitle ?? "";
    public string LinkDescription => CachedLinkMeta?.Description ?? "";
    public string LinkBadgeGlyph => CachedLinkMeta?.BadgeGlyph ?? "🌐";
    public string LinkBadgeColor => CachedLinkMeta?.BadgeHex ?? "#1A84FF";

    public string ReactionsSummary => IsDeletedForAll || Reactions.Count == 0
        ? ""
        : string.Join("  ", Reactions.Values.GroupBy(e => e).Select(g => g.Count() > 1 ? $"{g.Key} {g.Count()}" : g.Key));
    public bool HasReactions => !string.IsNullOrEmpty(ReactionsSummary);

    public string AudioDurationText
    {
        get
        {
            var sec = Math.Max(1, AudioDurationMs / 1000);
            return $"{sec / 60:D2}:{sec % 60:D2}";
        }
    }

    public string TimeText
    {
        get
        {
            var t = DateTimeOffset.FromUnixTimeMilliseconds(Timestamp).LocalDateTime.ToString("hh:mm tt");
            return IsEdited && !IsDeletedForAll ? $"edited • {t}" : t;
        }
    }

    public string StatusTicks => !IsFromMe ? "" : Status switch
    {
        MessageDeliveryStatus.READ => "✓✓",
        MessageDeliveryStatus.SENT or MessageDeliveryStatus.DELIVERED => "✓",
        _ => "⏳"
    };
}

public class WirePacket
{
    public string PacketType { get; set; } = "";
    public string DeviceId { get; set; } = "";
    public string DeviceName { get; set; } = "";
    public string DeviceType { get; set; } = "PC";
    public string IpAddress { get; set; } = "";
    public int FilePort { get; set; } = 8778;
    public int ChatPort { get; set; } = 8779;
    public bool ReceivingFiles { get; set; } = true;
    public string MessageId { get; set; } = "";
    public string SenderId { get; set; } = "";
    public string SenderName { get; set; } = "";
    public string SenderType { get; set; } = "PC";
    public string TargetId { get; set; } = "";
    public string ContentType { get; set; } = "TEXT";
    public string Text { get; set; } = "";
    public string AudioFileName { get; set; } = "";
    public string AudioExt { get; set; } = "wav";
    public string AudioBase64 { get; set; } = "";
    public long AudioDurationMs { get; set; }
    public long Timestamp { get; set; }
    public string ReactionEmoji { get; set; } = "";
    public List<string> TargetMessageIds { get; set; } = [];
    public string? ReplyToMessageId { get; set; }
    public string? ReplyToSenderName { get; set; }
    public string? ReplyToPreview { get; set; }
    public int ProtocolVersion { get; set; } = 2;
    public bool TlsSupported { get; set; } = true;
    public string Fingerprint { get; set; } = "";
    public string TailscaleIp { get; set; } = "";
    public List<TargetPC.Engine.RouteAdvertiseEntry> Routes { get; set; } = [];
}

public class AppSaveSettings
{
    public string SaveMode { get; set; } = "DEFAULT"; // DEFAULT, ASK, CUSTOM
    public string CustomSaveFolder { get; set; } = "";
}

public class DiscoveryBeacon
{
    public string App { get; set; } = "TARGET_SHARE";
    public string DeviceId { get; set; } = "";
    public string DeviceName { get; set; } = "";
    public string DeviceType { get; set; } = "PC";
    public string IpAddress { get; set; } = "";
    public int FilePort { get; set; } = 8778;
    public int ChatPort { get; set; } = 8779;
    public bool ReceivingFiles { get; set; } = true;
}

public class TransferLogEntry
{
    public string FileName { get; set; } = "";
    public string Direction { get; set; } = "";
    public string PeerName { get; set; } = "";
    public string SizeText { get; set; } = "";
    public string SpeedText { get; set; } = "";
    public string TimeText { get; set; } = "";
    public string SavedPath { get; set; } = "";

    public string Category
    {
        get
        {
            var ext = System.IO.Path.GetExtension(FileName).ToLowerInvariant();
            return ext switch
            {
                ".jpg" or ".jpeg" or ".png" or ".webp" or ".gif" or ".bmp" => "IMAGE",
                ".mp4" or ".mkv" or ".mov" or ".avi" or ".webm" => "VIDEO",
                ".pdf" or ".doc" or ".docx" or ".txt" or ".xlsx" or ".pptx" => "DOCUMENT",
                ".apk" => "APP",
                ".mp3" or ".wav" or ".m4a" or ".aac" or ".flac" => "AUDIO",
                _ => "OTHER"
            };
        }
    }

    public string CategoryColor => Category switch
    {
        "IMAGE" => "#F59E0B",
        "VIDEO" => "#8B5CF6",
        "DOCUMENT" => "#EF4444",
        "APP" => "#10B981",
        "AUDIO" => "#3B82F6",
        _ => "#64748B"
    };

    public string CategoryIcon => Category switch
    {
        "IMAGE" => "🖼️",
        "VIDEO" => "▶",
        "DOCUMENT" => "PDF",
        "APP" => "🤖",
        "AUDIO" => "🎵",
        _ => "📦"
    };

    public string DirectionArrow => Direction.StartsWith("Sent", System.StringComparison.OrdinalIgnoreCase) ? "↑" : "↓";

    public string SubtitleText => Direction.StartsWith("Sent", System.StringComparison.OrdinalIgnoreCase)
        ? $"Sent to {PeerName}"
        : $"Received from {PeerName}";

    [System.Text.Json.Serialization.JsonIgnore]
    public System.Windows.Media.Imaging.BitmapSource? ThumbnailImage => Services.ShellThumbnailHelper.GetThumbnail(SavedPath);

    [System.Text.Json.Serialization.JsonIgnore]
    public bool HasThumbnail => ThumbnailImage != null;
}

public class TargetFileItem
{
    public string Name { get; set; } = "";
    public string FilePath { get; set; } = "";
    public long SizeBytes { get; set; }
    public string SizeFormatted { get; set; } = "";
    public DateTime ModifiedTime { get; set; }
    public string ModifiedFormatted => ModifiedTime.ToString("MMM d, yyyy hh:mm tt");
    public string Category { get; set; } = "Documents";
    public string SenderDevice { get; set; } = "Nothing Phone (2a)";
    public string TypeLabel { get; set; } = "File";
    public string Duration { get; set; } = "03:24";
    public string Resolution { get; set; } = "1920 × 1080 (FHD)";
    public bool IsSelected { get; set; }
    public string IconText { get; set; } = "📄";
    public string IconColor { get; set; } = "#38BDF8";
}
