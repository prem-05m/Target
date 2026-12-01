package com.devotional.phynex.ChatActivity

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.text.Html
import android.util.LruCache
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.regex.Pattern

data class AndroidLinkMeta(
    val url: String,
    val host: String,
    val appTitle: String,
    val description: String,
    val glyph: String,
    val badgeColor: Int
)

data class AndroidRichLinkData(
    val title: String?,
    val description: String?,
    val thumbnail: Bitmap?
)

object LinkPreviewHelper {
    private val urlPattern = Pattern.compile("((?:https?://|www\\.)[^\\s<>\"']+)", Pattern.CASE_INSENSITIVE)
    private val richCache = LruCache<String, AndroidRichLinkData>(40)
    private val fetchExecutor = Executors.newFixedThreadPool(2)
    private val mainHandler = Handler(Looper.getMainLooper())

    fun resolveLinkMeta(text: String?): AndroidLinkMeta? {
        if (text.isNullOrBlank()) return null
        val m = urlPattern.matcher(text)
        if (!m.find()) return null
        var raw = m.group(1)?.trimEnd('.', ',', ')', ']', ';', '!') ?: return null
        if (raw.startsWith("www.", ignoreCase = true)) raw = "https://$raw"
        return try {
            val u = URL(raw)
            val hostRaw = u.host.lowercase()
            val host = if (hostRaw.startsWith("www.")) hostRaw.substring(4) else hostRaw
            val cached = richCache.get(raw)
            val (fallbackTitle, fallbackDesc, glyph, hex) = when {
                host.contains("music.youtube.com") -> arrayOf("YouTube Music", "Listen to tracks and playlists on YouTube Music.", "♫", "#EF4444")
                host.contains("youtube.com") || host.contains("youtu.be") -> arrayOf("YouTube", "Watch videos and playlists on YouTube.", "▶", "#EF4444")
                host.contains("github.com") -> arrayOf("GitHub • ${u.path.trim('/')}", "View repository releases, source code, and project details on GitHub.", "⌘", "#334155")
                host.contains("instagram.com") -> arrayOf("Instagram", "View photos, reels, and profiles on Instagram.", "◎", "#E1306C")
                host.contains("spotify.com") -> arrayOf("Spotify", "Stream music and playlists on Spotify.", "♫", "#1DB954")
                host.contains("whatsapp.com") || host.contains("wa.me") -> arrayOf("WhatsApp", "Open conversation or link on WhatsApp.", "💬", "#22C55E")
                host.contains("play.google.com") -> arrayOf("Google Play", "View app details on Google Play.", "▷", "#0EA5E9")
                host.contains("drive.google.com") -> arrayOf("Google Drive", "Open shared file or folder in Google Drive.", "△", "#F59E0B")
                host.contains("docs.google.com") -> arrayOf("Google Docs", "Open collaborative document in Google Docs.", "📄", "#3B82F6")
                host.contains("google.") -> arrayOf("Google", "Open page on Google.", "G", "#4285F4")
                else -> {
                    val part = host.substringBefore('.').replaceFirstChar { it.uppercaseChar() }.ifBlank { host }
                    val g = host.firstOrNull()?.uppercaseChar()?.toString() ?: "🌐"
                    arrayOf(part, "Tap to open link on $host", g, "#1A84FF")
                }
            }
            AndroidLinkMeta(
                url = raw,
                host = host,
                appTitle = cached?.title?.takeIf { it.isNotBlank() } ?: fallbackTitle,
                description = cached?.description?.takeIf { it.isNotBlank() } ?: fallbackDesc,
                glyph = glyph,
                badgeColor = Color.parseColor(hex)
            )
        } catch (_: Exception) {
            null
        }
    }

    fun loadRichPreviewAsync(url: String, host: String, callback: (AndroidRichLinkData?) -> Unit) {
        richCache.get(url)?.let {
            callback(it)
            return
        }
        fetchExecutor.execute {
            var title: String? = null
            var desc: String? = null
            var ogImg: String? = null
            var thumb: Bitmap? = null
            try {
                val conn = URL(url).openConnection() as HttpURLConnection
                conn.connectTimeout = 2500
                conn.readTimeout = 2500
                conn.setRequestProperty("User-Agent", "WhatsApp/2.23.20 A")
                conn.instanceFollowRedirects = true
                if (conn.responseCode in 200..299) {
                    val html = conn.inputStream.bufferedReader().use { r ->
                        val buf = CharArray(81920)
                        val read = r.read(buf)
                        if (read > 0) String(buf, 0, read) else ""
                    }
                    title = extractMeta(html, "og:title") ?: extractTitle(html)
                    desc = extractMeta(html, "og:description") ?: extractMetaName(html, "description")
                    ogImg = extractMeta(html, "og:image")
                }
                conn.disconnect()
            } catch (_: Exception) {
            }

            if (!ogImg.isNullOrBlank()) {
                try {
                    val resolved = URL(URL(url), ogImg).toString()
                    thumb = downloadBitmap(resolved)
                } catch (_: Exception) {
                }
            }
            if (thumb == null) {
                thumb = downloadBitmap("https://www.google.com/s2/favicons?domain=$host&sz=128")
            }

            val data = AndroidRichLinkData(title, desc, thumb)
            richCache.put(url, data)
            mainHandler.post { callback(data) }
        }
    }

    private fun downloadBitmap(imgUrl: String): Bitmap? {
        return try {
            val conn = URL(imgUrl).openConnection() as HttpURLConnection
            conn.connectTimeout = 2200
            conn.readTimeout = 2200
            conn.instanceFollowRedirects = true
            if (conn.responseCode in 200..299) {
                conn.inputStream.use { s ->
                    BitmapFactory.decodeStream(s)?.takeIf { it.width >= 16 }
                }
            } else null
        } catch (_: Exception) {
            null
        }
    }

    private fun decodeHtml(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        return Html.fromHtml(raw, Html.FROM_HTML_MODE_LEGACY).toString().trim().ifBlank { null }
    }

    private fun extractMeta(html: String, prop: String): String? {
        val p1 = Pattern.compile("<meta[^>]+property\\s*=\\s*[\"']${Pattern.quote(prop)}[\"'][^>]+content\\s*=\\s*[\"']([^\"']+)[\"']", Pattern.CASE_INSENSITIVE)
        val m1 = p1.matcher(html)
        if (m1.find()) return decodeHtml(m1.group(1))
        val p2 = Pattern.compile("<meta[^>]+content\\s*=\\s*[\"']([^\"']+)[\"'][^>]+property\\s*=\\s*[\"']${Pattern.quote(prop)}[\"']", Pattern.CASE_INSENSITIVE)
        val m2 = p2.matcher(html)
        return if (m2.find()) decodeHtml(m2.group(1)) else null
    }

    private fun extractMetaName(html: String, name: String): String? {
        val p1 = Pattern.compile("<meta[^>]+name\\s*=\\s*[\"']${Pattern.quote(name)}[\"'][^>]+content\\s*=\\s*[\"']([^\"']+)[\"']", Pattern.CASE_INSENSITIVE)
        val m1 = p1.matcher(html)
        if (m1.find()) return decodeHtml(m1.group(1))
        val p2 = Pattern.compile("<meta[^>]+content\\s*=\\s*[\"']([^\"']+)[\"'][^>]+name\\s*=\\s*[\"']${Pattern.quote(name)}[\"']", Pattern.CASE_INSENSITIVE)
        val m2 = p2.matcher(html)
        return if (m2.find()) decodeHtml(m2.group(1)) else null
    }

    private fun extractTitle(html: String): String? {
        val m = Pattern.compile("<title[^>]*>(.*?)</title>", Pattern.CASE_INSENSITIVE or Pattern.DOTALL).matcher(html)
        return if (m.find()) decodeHtml(m.group(1)) else null
    }
}
