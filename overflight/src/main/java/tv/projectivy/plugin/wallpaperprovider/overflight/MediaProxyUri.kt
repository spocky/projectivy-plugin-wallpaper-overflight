package tv.projectivy.plugin.wallpaperprovider.overflight

import android.net.Uri
import android.os.Build
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal object MediaProxyUri {

    data class ProxiedHost(
        val pathPrefix: String,
        val host: String,
    )

    val PROXIED_HOSTS: List<ProxiedHost> = listOf(
        ProxiedHost(pathPrefix = "sylvan", host = "sylvan.apple.com"),
    )

    const val AUTHORITY = "${BuildConfig.APPLICATION_ID}.media"

    private val ALLOWED_EXTENSIONS = setOf(
        "mov", "mp4", "m4v", "mkv", "webm",
        "jpg", "jpeg", "png", "webp",
    )

    fun isAllowedHost(host: String): Boolean {
        return PROXIED_HOSTS.any { it.host.equals(host, ignoreCase = true) }
    }

    fun rewriteIfNeeded(rawUri: String): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return rawUri
        val httpUrl = rawUri.toHttpUrlOrNull() ?: return rawUri
        val proxiedHost = findProxiedHost(httpUrl) ?: return rawUri

        val segments = httpUrl.pathSegments
        if (!areValidMediaSegments(segments)) return rawUri

        val builder = Uri.Builder()
            .scheme("content")
            .authority(AUTHORITY)
            .appendPath(proxiedHost.pathPrefix)

        segments.forEach { builder.appendPath(it) }
        return builder.build().toString()
    }

    fun resolveUpstreamUrl(contentUri: Uri): HttpUrl? {
        if (contentUri.scheme != "content") return null
        if (contentUri.authority != AUTHORITY) return null
        if (!contentUri.query.isNullOrEmpty() || !contentUri.fragment.isNullOrEmpty()) return null

        val segments = contentUri.pathSegments
        if (segments.size < 2) return null

        val proxiedHost = PROXIED_HOSTS.firstOrNull { it.pathPrefix == segments[0] } ?: return null
        val mediaSegments = segments.subList(1, segments.size)
        if (!areValidMediaSegments(mediaSegments)) return null

        val urlBuilder = HttpUrl.Builder()
            .scheme("https")
            .host(proxiedHost.host)

        mediaSegments.forEach { urlBuilder.addPathSegment(it) }
        return urlBuilder.build()
    }

    fun inferMimeType(upstreamUrl: HttpUrl): String {
        val ext = upstreamUrl.pathSegments.lastOrNull()
            ?.substringAfterLast('.', "")
            ?.lowercase()
            .orEmpty()
        return when (ext) {
            "mov" -> "video/quicktime"
            "mp4", "m4v" -> "video/mp4"
            "mkv" -> "video/x-matroska"
            "webm" -> "video/webm"
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "webp" -> "image/webp"
            else -> "application/octet-stream"
        }
    }

    private fun findProxiedHost(httpUrl: HttpUrl): ProxiedHost? {
        val defaultPort = HttpUrl.defaultPort(httpUrl.scheme)
        if ((httpUrl.scheme != "http" && httpUrl.scheme != "https") ||
            httpUrl.port != defaultPort ||
            httpUrl.username.isNotEmpty() ||
            httpUrl.password.isNotEmpty() ||
            httpUrl.query != null
        ) {
            return null
        }
        return PROXIED_HOSTS.firstOrNull { it.host.equals(httpUrl.host, ignoreCase = true) }
    }

    private fun areValidMediaSegments(segments: List<String>): Boolean {
        if (segments.isEmpty()) return false
        for (segment in segments) {
            if (segment.isBlank() || segment == "." || segment == "..") return false
            if (segment.any { it == '/' || it == '\\' || it == '?' || it == '#' || it.code < 0x20 }) {
                return false
            }
        }
        val last = segments.last()
        val ext = last.substringAfterLast('.', "").lowercase()
        return ext.isNotEmpty() && ext != last.lowercase() && ext in ALLOWED_EXTENSIONS
    }
}
