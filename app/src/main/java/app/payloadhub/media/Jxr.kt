package app.payloadhub.media

import android.graphics.Bitmap

object Jxr {
    init { System.loadLibrary("hubjxr") }
    @JvmStatic private external fun decode(data: ByteArray, step: Int): Bitmap?
    /** Null when the picture cannot be read. */
    fun bitmap(data: ByteArray, step: Int = 1): Bitmap? = try { decode(data, step) } catch (_: OutOfMemoryError) { null }
}
