package tv.projectivy.plugin.wallpaperprovider.overflight

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.TrafficStats
import android.util.Log
import okhttp3.Cache
import okhttp3.CacheControl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds

object NetClientManager {

    private const val TAG = "NetClientManager"
    private const val CALL_TIMEOUT_IN_S = 5L
    private const val MEDIA_CONNECT_TIMEOUT_IN_S = 15L
    private const val MEDIA_READ_TIMEOUT_IN_S = 30L
    private const val CACHE_SIZE = 10 * 1024 * 1024L

    private val NO_OVERRIDE_CACHE_CONTROL_HEADERS = listOf("no-store", "no-cache", "must-revalidate", "max-age=")

    private val cacheControl: CacheControl
        get() = CacheControl.Builder()
            .maxAge(PreferencesManager.cacheDurationHours.hours)
            .build()

    @Volatile
    private var initialized = false

    lateinit var httpClient: OkHttpClient
        private set

    lateinit var mediaProxyHttpClient: OkHttpClient
        private set

    @Synchronized
    fun init(context: Context) {
        if (initialized) return
        val appContext = context.applicationContext
        TrafficStats.setThreadStatsTag(1906)

        httpClient = OkHttpClient.Builder()
            .cache(Cache(appContext.cacheDir, CACHE_SIZE))
            .callTimeout(CALL_TIMEOUT_IN_S.seconds)
            .addNetworkInterceptor(CacheInterceptor())
            .build()

        mediaProxyHttpClient = buildMediaProxyHttpClient()
        initialized = true
    }

    private fun buildMediaProxyHttpClient(): OkHttpClient {
        return OkHttpClient.Builder()
            .connectTimeout(MEDIA_CONNECT_TIMEOUT_IN_S.seconds)
            .readTimeout(MEDIA_READ_TIMEOUT_IN_S.seconds)
            .followRedirects(false)
            .followSslRedirects(false)
            .addInterceptor { chain ->
                val url = chain.request().url
                if ((url.scheme != "https") || !MediaProxyUri.isAllowedHost(url.host)) {
                    throw IOException("Refusing non-allowlisted media request: ${url.scheme}://${url.host}")
                }
                chain.proceed(chain.request())
            }
            .build()
    }

    fun request(url: String): String? {
        val trimmedUrl = url.trim()
        if (trimmedUrl.isBlank()) return null
        return try {
            val httpUrl = trimmedUrl.toHttpUrlOrNull() ?: run {
                Log.w(TAG, "Invalid URL: $url")
                return null
            }
            val request: Request = Request.Builder()
                .url(httpUrl)
                .build()
            newCall(request)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to perform request for $url", e)
            null
        }
    }

    fun newCall(request: Request): String? {
        try {
            httpClient.newCall(request).execute().use { response ->
                if (response.isSuccessful) {
                    return response.body.string()
                }
                Log.d(TAG, "Request unsuccessful. Response code:" + response.code)
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        return null
    }

    fun requestBitmap(url: String, maxSizePx: Int = 512): Bitmap? {
        val trimmedUrl = url.trim()
        if (trimmedUrl.isBlank()) return null
        try {
            val httpUrl = trimmedUrl.toHttpUrlOrNull() ?: run {
                Log.w(TAG, "Invalid URL for bitmap: $url")
                return null
            }
            val request: Request = Request.Builder()
                .url(httpUrl)
                .build()
            httpClient.newCall(request).execute().use { response ->
                if (response.isSuccessful) {
                    val bytes = response.body.bytes()
                    return decodeSampledBitmap(bytes, maxSizePx)
                }
                Log.d(TAG, "Bitmap request unsuccessful. Response code:" + response.code)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to load bitmap from $url", e)
        }
        return null
    }

    private fun decodeSampledBitmap(bytes: ByteArray, maxSizePx: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sampleSize = 1
        while (bounds.outWidth / sampleSize > maxSizePx || bounds.outHeight / sampleSize > maxSizePx) {
            sampleSize *= 2
        }

        val decodeOptions = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOptions)
    }

    class CacheInterceptor : Interceptor {
        @Throws(IOException::class)
        override fun intercept(chain: Interceptor.Chain): Response {
            val request: Request = chain.request()
            val response: Response = chain.proceed(request)

            // Don't add custom Cache-Control header when not needed
            val existingCacheControl = response.header("Cache-Control")
            existingCacheControl
                ?.takeIf { header ->
                    NO_OVERRIDE_CACHE_CONTROL_HEADERS
                        .any { header.contains(it) }
                }
                ?.let { return response }

            return response.newBuilder()
                .removeHeader("Cache-Control")
                .addHeader("Cache-Control", cacheControl.toString())
                .build()
        }
    }
}
