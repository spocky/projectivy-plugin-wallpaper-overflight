package tv.projectivy.plugin.wallpaperprovider.overflight

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.storage.StorageManager
import android.provider.OpenableColumns
import android.util.Log
import androidx.annotation.RequiresApi
import okhttp3.HttpUrl
import java.io.FileNotFoundException
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

class MediaProxyContentProvider : ContentProvider() {

    private val threadCounter = AtomicInteger(0)

    override fun onCreate(): Boolean {
        context?.let { NetClientManager.init(it) }
        return true
    }

    override fun getType(uri: Uri): String? {
        val upstreamUrl = MediaProxyUri.resolveUpstreamUrl(uri) ?: return null
        return MediaProxyUri.inferMimeType(upstreamUrl)
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? {
        val upstreamUrl = MediaProxyUri.resolveUpstreamUrl(uri) ?: return null
        val columns = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val cursor = MatrixCursor(columns, 1)
        val row = arrayOfNulls<Any>(columns.size)
        val cachedSize = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            MediaProxyCallback.getCachedSize(upstreamUrl)
        } else {
            null
        }

        columns.forEachIndexed { index, column ->
            when (column) {
                OpenableColumns.DISPLAY_NAME -> row[index] = upstreamUrl.pathSegments.lastOrNull()
                OpenableColumns.SIZE -> row[index] = cachedSize
            }
        }
        cursor.addRow(row)
        return cursor
    }

    @Throws(FileNotFoundException::class)
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") {
            throw SecurityException("MediaProxyContentProvider is read-only")
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            throw FileNotFoundException("Streaming proxy requires Android 8.0 (API 26) or higher")
        }

        val appContext = context?.applicationContext
            ?: throw FileNotFoundException("Provider context unavailable")
        NetClientManager.init(appContext)

        val upstreamUrl = MediaProxyUri.resolveUpstreamUrl(uri)
            ?: throw FileNotFoundException("Unsupported media URI: $uri")

        return openStreamingProxyDescriptor(appContext, upstreamUrl)
    }

    @RequiresApi(Build.VERSION_CODES.O)
    @Throws(FileNotFoundException::class)
    private fun openStreamingProxyDescriptor(
        context: Context,
        upstreamUrl: HttpUrl,
    ): ParcelFileDescriptor {
        val storageManager = context.getSystemService(StorageManager::class.java)
            ?: throw FileNotFoundException("StorageManager unavailable")

        val handlerThread = HandlerThread("MediaProxy-${threadCounter.incrementAndGet()}")
        handlerThread.start()
        val callback = MediaProxyCallback(
            upstreamUrl = upstreamUrl,
            httpClient = NetClientManager.mediaProxyHttpClient,
            handlerThread = handlerThread,
        )

        return try {
            storageManager.openProxyFileDescriptor(
                ParcelFileDescriptor.MODE_READ_ONLY,
                callback,
                Handler(handlerThread.looper),
            )
        } catch (e: IOException) {
            handlerThread.quitSafely()
            Log.e(TAG, "Failed to open ProxyFileDescriptor for $upstreamUrl", e)
            throw FileNotFoundException("Failed to open proxy descriptor: ${e.message}")
        }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? {
        throw UnsupportedOperationException("MediaProxyContentProvider is read-only")
    }

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
        throw UnsupportedOperationException("MediaProxyContentProvider is read-only")
    }

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int {
        throw UnsupportedOperationException("MediaProxyContentProvider is read-only")
    }

    companion object {
        private const val TAG = "MediaProxyProvider"
    }
}
