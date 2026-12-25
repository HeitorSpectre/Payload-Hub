package app.payloadhub.media

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import app.payloadhub.core.FtpClient
import java.io.IOException
import java.io.InputStream

/** Plays a video straight from the console, with seeking, without saving it first. */
@OptIn(UnstableApi::class)
class FtpDataSource(private val connect: () -> FtpClient) : BaseDataSource(true) {
    private var client: FtpClient? = null
    private var input: InputStream? = null
    private var uri: Uri? = null
    private var left = 0L
    private var opened = false

    override fun open(spec: DataSpec): Long {
        uri = spec.uri
        transferInitializing(spec)
        try {
            val c = connect().also { client = it }
            val path = spec.uri.path!!
            val size = c.size(path) ?: throw IOException("Missing")
            if (spec.position > size) throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
            left = if (spec.length != C.LENGTH_UNSET.toLong()) spec.length else size - spec.position
            if (left > 0) input = c.read(path, spec.position)
        } catch (e: DataSourceException) { throw e } catch (e: IOException) {
            throw DataSourceException(e, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)
        }
        opened = true
        transferStarted(spec)
        return left
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (left == 0L) return C.RESULT_END_OF_INPUT
        val n = try { input!!.read(buffer, offset, minOf(length.toLong(), left).toInt()) } catch (e: IOException) {
            throw DataSourceException(e, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)
        }
        if (n < 0) return C.RESULT_END_OF_INPUT
        left -= n
        bytesTransferred(n)
        return n
    }

    override fun getUri() = uri

    override fun close() {
        client?.close()
        client = null; input = null; uri = null
        if (opened) { opened = false; transferEnded() }
    }
}
