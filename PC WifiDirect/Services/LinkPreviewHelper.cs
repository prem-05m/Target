using System.Collections.Concurrent;
using System.IO;
using System.Net;
using System.Net.Http;
using System.Text.RegularExpressions;
using System.Windows.Media.Imaging;

namespace TargetPC.Services;

public sealed record LinkPreviewMeta(
    string Url,
    string Host,
    string DisplayTitle,
    string Description,
    string BadgeGlyph,
    string BadgeHex
);

public sealed record FetchedLinkPreview(
    string? Title,
    string? Description,
    BitmapImage? Thumbnail
);

public static partial class LinkPreviewHelper
{
    [GeneratedRegex(@"((?:https?://|www\.)[^\s<>""']+)", RegexOptions.IgnoreCase)]
    private static partial Regex UrlRegex();

    private static readonly ConcurrentDictionary<string, FetchedLinkPreview?> RichCache = new();
    private static readonly HttpClient Http = CreateClient();

    private static HttpClient CreateClient()
    {
        var handler = new HttpClientHandler { AutomaticDecompression = DecompressionMethods.All };
        var c = new HttpClient(handler) { Timeout = TimeSpan.FromSeconds(4.5) };
        c.DefaultRequestHeaders.TryAddWithoutValidation("User-Agent", "WhatsApp/2.23.20 A");
        return c;
    }

    public static string? ExtractFirstUrl(string? text)
    {
        if (string.IsNullOrWhiteSpace(text)) return null;
        var m = UrlRegex().Match(text);
        if (!m.Success) return null;
        var raw = m.Value.TrimEnd('.', ',', ')', ']', ';', '!');
        return raw.StartsWith("www.", StringComparison.OrdinalIgnoreCase) ? "https://" + raw : raw;
    }

    public static LinkPreviewMeta? ResolveMeta(string? text)
    {
        var url = ExtractFirstUrl(text);
        if (string.IsNullOrEmpty(url)) return null;
        if (!Uri.TryCreate(url, UriKind.Absolute, out var uri)) return null;

        var host = uri.Host.ToLowerInvariant();
        if (host.StartsWith("www.")) host = host[4..];
        var cached = RichCache.TryGetValue(url, out var rich) ? rich : null;

        var (fallbackTitle, fallbackDesc, glyph, hex) = host switch
        {
            var h when h.Contains("music.youtube.com") => ("YouTube Music", "Listen to tracks, playlists, and music videos on YouTube Music.", "♫", "#EF4444"),
            var h when h.Contains("youtube.com") || h.Contains("youtu.be") => ("YouTube", "Watch videos and channels on YouTube.", "▶", "#EF4444"),
            var h when h.Contains("github.com") => ($"GitHub • {uri.AbsolutePath.Trim('/')}", "View repository releases, source code, and project details on GitHub.", "⌘", "#334155"),
            var h when h.Contains("instagram.com") => ("Instagram", "View photos, reels, and profiles on Instagram.", "◎", "#E1306C"),
            var h when h.Contains("spotify.com") => ("Spotify", "Stream music and playlists on Spotify.", "♫", "#1DB954"),
            var h when h.Contains("whatsapp.com") || h.Contains("wa.me") => ("WhatsApp", "Open conversation or link on WhatsApp.", "💬", "#22C55E"),
            var h when h.Contains("play.google.com") => ("Google Play", "View app details and downloads on Google Play.", "▷", "#0EA5E9"),
            var h when h.Contains("drive.google.com") => ("Google Drive", "Open shared file or folder in Google Drive.", "△", "#F59E0B"),
            var h when h.Contains("docs.google.com") => ("Google Docs", "Open collaborative document in Google Docs.", "📄", "#3B82F6"),
            var h when h.Contains("google.") => ("Google", "Open page on Google.", "G", "#4285F4"),
            _ => (ToFriendlyName(host), $"Open link on {host}", host.Length > 0 ? char.ToUpperInvariant(host[0]).ToString() : "🌐", "#1A84FF")
        };

        return new LinkPreviewMeta(
            url,
            host,
            string.IsNullOrWhiteSpace(cached?.Title) ? fallbackTitle : cached.Title!,
            string.IsNullOrWhiteSpace(cached?.Description) ? fallbackDesc : cached.Description!,
            glyph,
            hex
        );
    }

    private static string ToFriendlyName(string host)
    {
        var part = host.Split('.').FirstOrDefault() ?? host;
        if (string.IsNullOrEmpty(part)) return host;
        return char.ToUpperInvariant(part[0]) + part[1..];
    }

    public static async Task<FetchedLinkPreview?> FetchRichPreviewAsync(string url, string host)
    {
        if (string.IsNullOrWhiteSpace(url)) return null;
        if (RichCache.TryGetValue(url, out var cached)) return cached;

        string? title = null;
        string? desc = null;
        string? imageUrl = null;
        BitmapImage? thumb = null;

        try
        {
            var html = await Http.GetStringAsync(url);
            if (!string.IsNullOrEmpty(html))
            {
                if (html.Length > 120_000) html = html[..120_000];
                title = ExtractMeta(html, "og:title") ?? ExtractHtmlTitle(html);
                desc = ExtractMeta(html, "og:description") ?? ExtractMetaName(html, "description");
                imageUrl = ExtractMeta(html, "og:image");
            }
        }
        catch { }

        if (!string.IsNullOrWhiteSpace(imageUrl))
        {
            if (Uri.TryCreate(url, UriKind.Absolute, out var baseUri) && Uri.TryCreate(baseUri, imageUrl, out var absImg))
            {
                thumb = await DownloadImageAsync(absImg.ToString());
            }
        }

        if (thumb == null && !string.IsNullOrWhiteSpace(host))
        {
            thumb = await DownloadImageAsync($"https://www.google.com/s2/favicons?domain={Uri.EscapeDataString(host)}&sz=128");
        }

        var result = new FetchedLinkPreview(title, desc, thumb);
        RichCache[url] = result;
        return result;
    }

    private static async Task<BitmapImage?> DownloadImageAsync(string imgUrl)
    {
        try
        {
            var bytes = await Http.GetByteArrayAsync(imgUrl);
            if (bytes.Length < 64) return null;
            var bmp = new BitmapImage();
            bmp.BeginInit();
            bmp.CacheOption = BitmapCacheOption.OnLoad;
            bmp.StreamSource = new MemoryStream(bytes);
            bmp.EndInit();
            bmp.Freeze();
            return bmp;
        }
        catch
        {
            return null;
        }
    }

    private static string? ExtractMeta(string html, string property)
    {
        var m = Regex.Match(html, $@"<meta[^>]+property\s*=\s*[""']{Regex.Escape(property)}[""'][^>]+content\s*=\s*[""']([^""']+)[""']", RegexOptions.IgnoreCase);
        if (!m.Success)
            m = Regex.Match(html, $@"<meta[^>]+content\s*=\s*[""']([^""']+)[""'][^>]+property\s*=\s*[""']{Regex.Escape(property)}[""']", RegexOptions.IgnoreCase);
        return m.Success ? WebUtility.HtmlDecode(m.Groups[1].Value).Trim() : null;
    }

    private static string? ExtractMetaName(string html, string name)
    {
        var m = Regex.Match(html, $@"<meta[^>]+name\s*=\s*[""']{Regex.Escape(name)}[""'][^>]+content\s*=\s*[""']([^""']+)[""']", RegexOptions.IgnoreCase);
        if (!m.Success)
            m = Regex.Match(html, $@"<meta[^>]+content\s*=\s*[""']([^""']+)[""'][^>]+name\s*=\s*[""']{Regex.Escape(name)}[""']", RegexOptions.IgnoreCase);
        return m.Success ? WebUtility.HtmlDecode(m.Groups[1].Value).Trim() : null;
    }

    private static string? ExtractHtmlTitle(string html)
    {
        var m = Regex.Match(html, @"<title[^>]*>(.*?)</title>", RegexOptions.IgnoreCase | RegexOptions.Singleline);
        return m.Success ? WebUtility.HtmlDecode(m.Groups[1].Value).Trim() : null;
    }
}
