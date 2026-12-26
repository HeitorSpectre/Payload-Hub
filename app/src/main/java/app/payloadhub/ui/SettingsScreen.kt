package app.payloadhub.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.payloadhub.*
import app.payloadhub.R

val LocalSettings = staticCompositionLocalOf { Settings() }

private tailrec fun Context.activity(): Activity? = when (this) { is Activity -> this; is ContextWrapper -> baseContext.activity(); else -> null }

@Composable
fun SettingsScreen(onConsoles: () -> Unit) {
    val p = Graph.prefs
    val s by p.state.collectAsStateWithLifecycle()
    val parallel by Graph.transfers.parallel.collectAsStateWithLifecycle()
    val consoles by Graph.consoles.state.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    var folder by rememberSaveable { mutableStateOf(false) }
    var licenses by rememberSaveable { mutableStateOf(false) }
    var cleared by remember { mutableIntStateOf(0) }
    val cache by produceState(0L, cleared) { value = Graph.gallery.cacheSize() }
    // these change the configuration of the whole window, which is read when it is created
    fun redraw(change: (Settings) -> Settings) { p.set(change); ctx.activity()?.recreate() }

    if (folder) FolderDialog(s.startFolder, { folder = false }) { f -> p.set { it.copy(startFolder = f) }; Graph.files.open(f) }
    if (licenses) AlertDialog({ licenses = false }, { TextButton({ licenses = false }) { Text(stringResource(R.string.close)) } }, title = { Text(stringResource(R.string.licenses)) },
        text = { val t = remember { ctx.resources.openRawResource(R.raw.licenses).use { it.readBytes().decodeToString() } }; Text(t, Modifier.verticalScroll(rememberScrollState()), style = MaterialTheme.typography.bodySmall) })

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 32.dp)) {
        Group(R.string.appearance) {
            Choice(R.string.theme, null, s.theme, listOf(Theme.SYSTEM to stringResource(R.string.theme_system), Theme.LIGHT to stringResource(R.string.theme_light), Theme.DARK to stringResource(R.string.theme_dark))) { v -> redraw { it.copy(theme = v) } }
            // each language is written in itself, so it can be found from any other
            Choice(R.string.language, null, s.language, listOf("" to stringResource(R.string.language_system), "pt" to "Português", "en" to "English", "fr" to "Français", "es" to "Español")) { v -> p.setLanguage(v); if (android.os.Build.VERSION.SDK_INT < 33) ctx.activity()?.recreate() }
        }
        Group(R.string.accessibility) {
            Choice(R.string.text_size, R.string.text_size_hint, s.textSize, listOf(85, 100, 115, 130, 150, 175).map { it to "$it%" }) { v -> redraw { it.copy(textSize = v) } }
            Toggle(R.string.bold_text, null, s.bold) { v -> p.set { it.copy(bold = v) } }
            Toggle(R.string.high_contrast, R.string.high_contrast_hint, s.contrast) { v -> p.set { it.copy(contrast = v) } }
            Toggle(R.string.reduce_motion, null, s.reduceMotion) { v -> p.set { it.copy(reduceMotion = v) } }
            Toggle(R.string.large_rows, R.string.large_rows_hint, s.largeRows) { v -> p.set { it.copy(largeRows = v) } }
        }
        Group(R.string.console) { Line(stringResource(R.string.consoles), consoles.current?.let { "${it.name}, ${it.host}" }, Modifier.clickable(role = Role.Button, onClick = onConsoles)) }
        Group(R.string.payloads) { Toggle(R.string.confirm_send, null, s.confirmSend) { v -> p.set { it.copy(confirmSend = v) } } }
        Group(R.string.media) {
            Choice(R.string.thumb_size, null, s.thumbs, listOf(0 to stringResource(R.string.small), 1 to stringResource(R.string.medium), 2 to stringResource(R.string.large))) { v -> p.set { it.copy(thumbs = v) } }
            Toggle(R.string.autoplay, null, s.autoplay) { v -> p.set { it.copy(autoplay = v) } }
            Line(stringResource(R.string.cache), stringResource(R.string.cache_hint, size(cache))) { TextButton({ Graph.gallery.clearCache { cleared++ } }, enabled = cache > 0) { Text(stringResource(R.string.clear)) } }
        }
        Group(R.string.unpack) {
            val saved by Graph.unpacker.passwords.list.collectAsStateWithLifecycle()
            var bank by rememberSaveable { mutableStateOf(false) }
            Line(stringResource(R.string.passwords), stringResource(R.string.passwords_n, saved.size), Modifier.clickable(role = Role.Button) { bank = true })
            if (bank) PasswordsDialog { bank = false }
        }
        Group(R.string.files) {
            Line(stringResource(R.string.start_folder), s.startFolder, Modifier.clickable(role = Role.Button) { folder = true })
            Toggle(R.string.show_hidden, R.string.show_hidden_hint, s.hidden) { v -> p.set { it.copy(hidden = v) } }
        }
        Group(R.string.queue) {
            Choice(R.string.at_once, null, parallel, (1..3).map { it to "$it" }) { Graph.transfers.setParallel(it) }
            Toggle(R.string.notify_done, R.string.notify_done_hint, s.notifyDone) { v -> p.set { it.copy(notifyDone = v) } }
            // read again on return from the phone's own dialog
            var free by remember { mutableStateOf(false) }
            LifecycleResumeEffect(Unit) { free = ctx.getSystemService(android.os.PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName); onPauseOrDispose {} }
            Line(stringResource(R.string.background), stringResource(if (free) R.string.allowed else R.string.background_hint), Modifier.clickable(role = Role.Button) {
                val i = if (free) android.content.Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS) else @android.annotation.SuppressLint("BatteryLife") android.content.Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, android.net.Uri.parse("package:" + ctx.packageName))
                runCatching { ctx.startActivity(i) }
            })
            Toggle(R.string.keep_screen, null, s.keepScreen) { v -> p.set { it.copy(keepScreen = v) } }
            Toggle(R.string.auto_clear, null, s.autoClear) { v -> p.set { it.copy(autoClear = v) }; if (v) Graph.transfers.clearFinished() }
        }
        Group(R.string.about) {
            Line(stringResource(R.string.version), remember { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName })
            val u by Graph.updater.state.collectAsStateWithLifecycle()
            val busy = u is UpdateState.Checking || u is UpdateState.Downloading
            Line(stringResource(R.string.app_update), when (val x = u) {
                UpdateState.Idle -> null
                UpdateState.Checking -> stringResource(R.string.update_checking)
                UpdateState.Latest -> stringResource(R.string.update_latest)
                is UpdateState.Available -> stringResource(R.string.update_ready, x.update.version) + "  ·  " + size(x.update.size)
                is UpdateState.Downloading -> stringResource(R.string.getting, (x.progress * 100).toInt())
                is UpdateState.Ready -> stringResource(R.string.update_ready, x.update.version)
                is UpdateState.Failed -> x.code?.let { stringResource(R.string.update_refused, it) } ?: stringResource(R.string.update_failed)
            }) {
                FilledTonalButton({ Graph.updater.next() }, enabled = !busy) {
                    Text(stringResource(when (u) { is UpdateState.Available, is UpdateState.Downloading -> R.string.update; is UpdateState.Ready -> R.string.install; is UpdateState.Failed -> R.string.retry; else -> R.string.update_check }))
                }
            }
            (u as? UpdateState.Downloading)?.let { LinearProgressIndicator({ it.progress }, Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) }
            if (u is UpdateState.Failed) Line(stringResource(R.string.update_browser), null, Modifier.clickable(role = Role.Button) { runCatching { ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(Graph.updater.page))) } })
            Line(stringResource(R.string.licenses), null, Modifier.clickable(role = Role.Button) { licenses = true })
        }
    }
}

@Composable
internal fun Group(title: Int, content: @Composable ColumnScope.() -> Unit) {
    Text(stringResource(title), Modifier.padding(start = 4.dp, top = 24.dp, bottom = 8.dp).semantics { heading() }, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
    Column(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).background(MaterialTheme.colorScheme.surfaceContainer), content = content)
}

@Composable
internal fun Line(title: String, hint: String?, modifier: Modifier = Modifier, trailing: @Composable () -> Unit = {}) {
    val tall = LocalSettings.current.largeRows
    Row(modifier.fillMaxWidth().heightIn(min = if (tall) 72.dp else 56.dp).padding(horizontal = 16.dp, vertical = if (tall) 14.dp else 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title)
            if (hint != null) Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        trailing()
    }
}

@Composable
internal fun Toggle(title: Int, hint: Int?, on: Boolean, set: (Boolean) -> Unit) =
    Line(stringResource(title), hint?.let { stringResource(it) }, Modifier.toggleable(on, role = Role.Switch, onValueChange = set)) { Switch(on, null) }

@Composable
private fun <T> Choice(title: Int, hint: Int?, value: T, options: List<Pair<T, String>>, set: (T) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    Line(stringResource(title), options.find { it.first == value }?.second, Modifier.clickable(role = Role.Button) { open = true })
    if (open) AlertDialog({ open = false }, { TextButton({ open = false }) { Text(stringResource(R.string.cancel)) } }, title = { Text(stringResource(title)) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            if (hint != null) Text(stringResource(hint), Modifier.padding(bottom = 8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            options.forEach { (v, t) ->
                Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).selectable(v == value, role = Role.RadioButton) { open = false; if (v != value) set(v) }, verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(v == value, null, Modifier.padding(end = 14.dp)); Text(t, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
                }
            }
        }
    })
}

@Composable
private fun FolderDialog(old: String, onDismiss: () -> Unit, onOk: (String) -> Unit) {
    var v by rememberSaveable { mutableStateOf(old) }
    val ok = v.trim().startsWith("/") && v.none { it < ' ' }
    fun done() { if (ok) { onDismiss(); onOk("/" + v.trim().split('/').filter { it.isNotEmpty() }.joinToString("/")) } }
    AlertDialog(onDismiss, { TextButton(::done, enabled = ok) { Text(stringResource(R.string.save)) } }, dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } }, title = { Text(stringResource(R.string.start_folder)) }, text = {
        OutlinedTextField(v, { v = it }, Modifier.fillMaxWidth(), singleLine = true, isError = !ok, textStyle = Mono,
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { done() }))
    })
}
