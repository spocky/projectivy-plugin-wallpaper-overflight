package tv.projectivy.plugin.wallpaperprovider.overflight

import android.net.TrafficStats
import android.os.Build
import android.os.HandlerThread
import android.os.ProxyFileDescriptorCallback
import android.system.ErrnoException
import android.system.OsConstants
import android.util.Log
import android.util.LruCache
import androidx.annotation.RequiresApi
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import kotlin.math.min

@RequiresApi(Build.VERSION_CODES.O)
internal class MediaProxyCallback(
    private val upstreamUrl: HttpUrl,
    private val httpClient: OkHttpClient,
    private val handlerThread: HandlerThread,
) : ProxyFileDescriptorCallback() {

    private var fileSize: Long = sizeCache[upstreamUrl.toString()] ?: UNKNOWN_SIZE
    private var currentCall: Call? = null
    private var currentResponse: Response? = null
    private var currentStream: InputStream? = null
    private var currentStreamOffset: Long = 0L
    private var released = false

    @Throws(ErrnoException::class)
    override fun onGetSize(): Long {
        if (released) throw ErrnoException("onGetSize", OsConstants.EBADF)
        if (fileSize >= 0L) return fileSize

        TrafficStats.setThreadStatsTag(TRAFFIC_STATS_TAG)
        val size = fetchContentLength()
        if (size < 0L) {
            Log.e(TAG, "Unable to determine size for $upstreamUrl")
            throw ErrnoException("onGetSize", OsConstants.EIO)
        }
        fileSize = size
        sizeCache.put(upstreamUrl.toString(), size)
        return size
    }

    @Throws(ErrnoException::class)
    override fun onRead(offset: Long, size: Int, data: ByteArray): Int {
        if (released) throw ErrnoException("onRead", OsConstants.EBADF)
        if ((offset < 0L) || (size < 0) || (size > data.size)) {
            throw ErrnoException("onRead", OsConstants.EINVAL)
        }
        if (size == 0) return 0

        val totalSize = onGetSize()
        if (offset >= totalSize) return 0

        val bytesToRead = min(size.toLong(), totalSize - offset).toInt()
        TrafficStats.setThreadStatsTag(TRAFFIC_STATS_TAG)

        var lastError: IOException? = null
        for (attempt in 0 until MAX_READ_ATTEMPTS) {
            if (released) throw ErrnoException("onRead", OsConstants.EBADF)
            try {
                ensureStreamAt(offset)
                val stream = currentStream ?: throw IOException("Stream unexpectedly null")
                val bytesRead = readFully(stream, data, bytesToRead)
                currentStreamOffset += bytesRead
                return bytesRead
            } catch (e: IOException) {
                lastError = e
                Log.w(TAG, "Stream read failed at offset=$offset (attempt ${attempt + 1}/$MAX_READ_ATTEMPTS): ${e.message}")
                closeCurrentStream()
            }
        }

        Log.e(TAG, "Failed reading $bytesToRead bytes at offset=$offset from $upstreamUrl", lastError)
        throw ErrnoException("onRead", OsConstants.EIO)
    }

    override fun onRelease() {
        released = true
        closeCurrentStream()
        handlerThread.quitSafely()
    }

    @Throws(IOException::class)
    private fun ensureStreamAt(targetOffset: Long) {
        val existingStream = currentStream
        if (existingStream != null) {
            if (targetOffset == currentStreamOffset) {
                return
            }
            val forwardGap = targetOffset - currentStreamOffset
            if (forwardGap in 1..MAX_FORWARD_SKIP_BYTES) {
                skipExact(existingStream, forwardGap)
                currentStreamOffset = targetOffset
                return
            }
            closeCurrentStream()
        }
        openStreamAt(targetOffset)
    }

    @Throws(IOException::class)
    private fun openStreamAt(offset: Long) {
        val request = Request.Builder()
            .url(upstreamUrl)
            .header("Accept-Encoding", "identity")
            .header("Range", "bytes=$offset-")
            .build()

        val call = httpClient.newCall(request)
        currentCall = call
        val response = try {
            call.execute()
        } catch (e: IOException) {
            currentCall = null
            throw e
        }

        val validStatus = (response.code == 206) || (response.code == 200 && offset == 0L)
        if (!validStatus) {
            val code = response.code
            response.close()
            currentCall = null
            throw IOException("Unexpected HTTP status $code for range offset=$offset")
        }

        if (response.code == 206) {
            val contentRange = response.header("Content-Range")
            if (contentRange != null) {
                val rangeStart = parseContentRangeStart(contentRange)
                if (rangeStart != null && rangeStart != offset) {
                    response.close()
                    currentCall = null
                    throw IOException("Upstream Content-Range mismatch: expected $offset, got $contentRange")
                }
                if (fileSize < 0L) {
                    parseContentRangeTotal(contentRange)?.let { total ->
                        fileSize = total
                        sizeCache.put(upstreamUrl.toString(), total)
                    }
                }
            }
        } else if (fileSize < 0L) {
            val len = response.body.contentLength()
            if (len > 0L) {
                fileSize = len
                sizeCache.put(upstreamUrl.toString(), len)
            }
        }

        currentResponse = response
        currentStream = response.body.byteStream()
        currentStreamOffset = offset
    }

    private fun fetchContentLength(): Long {
        val headRequest = Request.Builder()
            .url(upstreamUrl)
            .head()
            .header("Accept-Encoding", "identity")
            .build()

        try {
            httpClient.newCall(headRequest).execute().use { response ->
                if (response.isSuccessful) {
                    val length = response.header("Content-Length")?.toLongOrNull() ?: -1L
                    if (length > 0L) return length
                }
            }
        } catch (e: IOException) {
            Log.w(TAG, "HEAD request failed for $upstreamUrl, falling back to 1-byte Range GET: ${e.message}")
        }

        val rangeRequest = Request.Builder()
            .url(upstreamUrl)
            .header("Accept-Encoding", "identity")
            .header("Range", "bytes=0-0")
            .build()

        return try {
            httpClient.newCall(rangeRequest).execute().use { response ->
                if (response.code == 206) {
                    parseContentRangeTotal(response.header("Content-Range")) ?: -1L
                } else if (response.isSuccessful) {
                    response.header("Content-Length")?.toLongOrNull() ?: -1L
                } else {
                    -1L
                }
            }
        } catch (e: IOException) {
            Log.e(TAG, "Range size probe failed for $upstreamUrl", e)
            -1L
        }
    }

    @Throws(IOException::class)
    private fun readFully(stream: InputStream, dest: ByteArray, length: Int): Int {
        var totalRead = 0
        while (totalRead < length) {
            val read = stream.read(dest, totalRead, length - totalRead)
            if (read == -1) {
                if (totalRead == 0) {
                    throw EOFException("Unexpected EOF from upstream at offset=$currentStreamOffset")
                }
                break
            }
            totalRead += read
        }
        return totalRead
    }

    @Throws(IOException::class)
    private fun skipExact(stream: InputStream, bytesToSkip: Long) {
        val discard = ByteArray(min(bytesToSkip, 16 * 1024L).toInt())
        var remaining = bytesToSkip
        while (remaining > 0L) {
            val read = stream.read(discard, 0, min(remaining, discard.size.toLong()).toInt())
            if (read == -1) {
                throw EOFException("Unexpected EOF while skipping $bytesToSkip bytes")
            }
            remaining -= read
        }
    }

    private fun closeCurrentStream() {
        val call = currentCall
        val response = currentResponse
        currentCall = null
        currentResponse = null
        currentStream = null
        try {
            call?.cancel()
        } catch (_: Exception) {
        }
        try {
            response?.close()
        } catch (_: Exception) {
        }
    }

    companion object {
        private const val TAG = "MediaProxy"
        private const val TRAFFIC_STATS_TAG = 1907
        private const val UNKNOWN_SIZE = -1L
        private const val MAX_READ_ATTEMPTS = 2
        private const val MAX_FORWARD_SKIP_BYTES = 128 * 1024L

        private val sizeCache = LruCache<String, Long>(256)

        fun getCachedSize(upstreamUrl: HttpUrl): Long? = sizeCache[upstreamUrl.toString()]

        internal fun parseContentRangeTotal(header: String?): Long? {
            if (header.isNullOrBlank()) return null
            val totalPart = header.substringAfter('/', "").trim()
            return totalPart.toLongOrNull()?.takeIf { it > 0L }
        }

        internal fun parseContentRangeStart(header: String?): Long? {
            if (header.isNullOrBlank()) return null
            val rangePart = header.removePrefix("bytes").trim().substringBefore('-', "")
            return rangePart.toLongOrNull()?.takeIf { it >= 0L }
        }
    }
}
