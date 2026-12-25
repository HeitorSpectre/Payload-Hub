package app.payloadhub

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import app.payloadhub.core.Update
import app.payloadhub.core.Updates
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object Latest : UpdateState
    data class Available(val update: Update) : UpdateState
    data class Downloading(val update: Update, val progress: Float) : UpdateState
    data class Ready(val update: Update) : UpdateState
    data class Failed(val update: Update?) : UpdateState
}

/** The app's own update: look, download and hand the APK to Android's installer. */
class Updater(private val ctx: Context, private val scope: CoroutineScope, address: String) {
    private val updates = Updates(address)
    private val apk = File(ctx.cacheDir, "share/update.apk")
    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state.asStateFlow()
    val version: String get() = ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName.orEmpty()

    /** One tap does whatever comes next. */
    fun next() {
        when (val s = _state.value) {
            is UpdateState.Available -> download(s.update)
            is UpdateState.Ready -> install()
            is UpdateState.Failed -> if (s.update != null) download(s.update) else check()
            UpdateState.Idle, UpdateState.Latest -> check()
            UpdateState.Checking, is UpdateState.Downloading -> {}
        }
    }

    private fun check() {
        _state.value = UpdateState.Checking
        scope.launch {
            _state.value = try {
                withContext(Dispatchers.IO) { updates.check(version) }?.let { UpdateState.Available(it) } ?: UpdateState.Latest
            } catch (_: IOException) { UpdateState.Failed(null) } catch (_: IllegalArgumentException) { UpdateState.Failed(null) }
        }
    }

    private fun download(u: Update) {
        _state.value = UpdateState.Downloading(u, 0f)
        scope.launch {
            _state.value = try {
                withContext(Dispatchers.IO) { updates.download(u, apk) { _state.value = UpdateState.Downloading(u, it) } }
                UpdateState.Ready(u)
            } catch (_: IOException) { UpdateState.Failed(u) }
            if (_state.value is UpdateState.Ready) install()
        }
    }

    private fun install() {
        if (!apk.exists()) { _state.value = UpdateState.Idle; return }
        val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".share", apk)
        runCatching {
            ctx.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION))
        }
    }
}
