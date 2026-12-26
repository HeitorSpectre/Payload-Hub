package app.payloadhub.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.payloadhub.Graph
import app.payloadhub.R
import app.payloadhub.core.HubJob
import app.payloadhub.payload.UnpackSheet

/** The last look at the compressed files before the console starts. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun UnpackDialog() {
    val m = Graph.unpacker
    val sheet by m.sheet.collectAsStateWithLifecycle()
    val s = sheet ?: return
    val saved by m.passwords.list.collectAsStateWithLifecycle()
    var clean by rememberSaveable { mutableStateOf(Graph.prefs.now.unpackClean) }
    var early by rememberSaveable { mutableStateOf(false) }
    var bank by rememberSaveable { mutableStateOf(false) }
    val soft = MaterialTheme.colorScheme.onSurfaceVariant
    if (bank) { PasswordsDialog { bank = false }; return }
    AlertDialog(
        onDismissRequest = m::dismiss,
        title = { Text(stringResource(R.string.unpack)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                if (s.reading) { Text(stringResource(R.string.unpack_checking)); LinearProgressIndicator(Modifier.fillMaxWidth()) }
                s.sets.forEach { a ->
                    Column {
                        Text(a.name, style = MaterialTheme.typography.titleMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        Text(pluralStringResource(R.plurals.parts, a.parts.size, a.parts.size) + "  ·  " + size(s.size(a)), style = MaterialTheme.typography.bodySmall, color = soft)
                        if (!a.complete) Text(stringResource(R.string.parts_missing, a.missing.take(4).joinToString(", ") + if (a.missing.size > 4) "…" else ""), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                }
                s.pkgs.forEach { p ->
                    Column {
                        Text(p.name, style = MaterialTheme.typography.titleMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        Text("PKG  ·  " + size(p.size), style = MaterialTheme.typography.bodySmall, color = soft)
                    }
                }
                if (s.rejected > 0) Warning(stringResource(R.string.unpack_rejected, s.rejected))
                if (!s.reading && (s.sets.isNotEmpty() || s.pkgs.isNotEmpty())) {
                    val by = s.installer
                    if (by == null) Warning(stringResource(R.string.unpack_no_installer))
                    else if (s.installers.size == 1) Text(stringResource(R.string.pkg_by, by.label), color = soft)
                    else Chips(stringResource(R.string.pkg_choose), s.installers, by, { it.label }) { m.choose(it) }
                    if (s.places.size > 1) Chips(stringResource(R.string.unpack_place), s.places, s.place, { if (it == UnpackSheet.HOME) "PS5" else it.split('/')[2] }) { m.place(it) }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.passwords))
                            Text(stringResource(R.string.passwords_n, saved.size), style = MaterialTheme.typography.bodySmall, color = soft)
                        }
                        TextButton({ bank = true }) { Text(stringResource(R.string.open)) }
                    }
                    if (by == null || by.frees) {
                        Switch(R.string.unpack_clean, R.string.unpack_clean_hint, clean) { clean = it }
                        if (clean) Switch(R.string.unpack_early, R.string.unpack_early_hint, early) { early = it }
                    } else Text(stringResource(R.string.unpack_stays, by.label), color = soft)
                }
            }
        },
        confirmButton = { TextButton({ m.confirm(clean, early) }, enabled = s.ready) { Text(stringResource(R.string.start)) } },
        dismissButton = { TextButton(m::dismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> Chips(title: String, all: List<T>, now: T, label: (T) -> String, pick: (T) -> Unit) = Column {
    Text(title)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { all.forEach { FilterChip(it == now, { pick(it) }, { Text(label(it)) }, leadingIcon = if (it == now) { { Icon(Icons.Outlined.Check, null, Modifier.size(18.dp)) } } else null) } }
}

@Composable
private fun Switch(title: Int, hint: Int, on: Boolean, set: (Boolean) -> Unit) = Row(Modifier.fillMaxWidth().toggleable(on, role = Role.Switch, onValueChange = set).padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
    Column(Modifier.weight(1f).padding(end = 12.dp)) {
        Text(stringResource(title))
        Text(stringResource(hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Switch(on, null)
}

@Composable
private fun PasswordField(value: String, label: Int, onDone: () -> Unit, change: (String) -> Unit) {
    var shown by rememberSaveable { mutableStateOf(false) }
    OutlinedTextField(value, change, Modifier.fillMaxWidth(), label = { Text(stringResource(label)) }, singleLine = true, visualTransformation = if (shown) VisualTransformation.None else PasswordVisualTransformation(),
        trailingIcon = { IconBtn(if (shown) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility, stringResource(if (shown) R.string.hide else R.string.show)) { shown = !shown } },
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password, imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { onDone() }))
}

/** The passwords that the console tries by itself. */
@Composable
fun PasswordsDialog(onDismiss: () -> Unit) {
    val m = Graph.unpacker.passwords
    val saved by m.list.collectAsStateWithLifecycle()
    // typed text stays only in memory: saved state would write it to the disk
    var new by remember { mutableStateOf("") }
    var label by remember { mutableStateOf("") }
    var shown by remember { mutableStateOf(emptySet<String>()) }
    var failed by remember { mutableStateOf(false) }
    val soft = MaterialTheme.colorScheme.onSurfaceVariant
    fun add() { if (new.isNotEmpty()) { failed = !m.put(new, label); if (!failed) { new = ""; label = "" } } }
    AlertDialog(onDismiss, { TextButton({ add(); if (!failed) onDismiss() }) { Text(stringResource(R.string.close)) } }, title = { Text(stringResource(R.string.passwords)) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.passwords_hint), color = soft)
            saved.forEach { p ->
                val see = p.password in shown
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(if (see) p.password else "••••••••", style = Mono, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (p.label.isNotEmpty()) Text(p.label, style = MaterialTheme.typography.bodySmall, color = soft, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    IconBtn(if (see) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility, stringResource(if (see) R.string.hide else R.string.show)) { shown = if (see) shown - p.password else shown + p.password }
                    IconBtn(Icons.Outlined.Delete, stringResource(R.string.remove)) { m.remove(p) }
                }
            }
            PasswordField(new, R.string.password_new, ::add) { new = it; failed = false }
            OutlinedTextField(label, { label = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.password_label)) }, singleLine = true, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { add() }))
            if (failed) Text(stringResource(R.string.password_not_saved), color = MaterialTheme.colorScheme.error)
            FilledTonalButton(::add, Modifier.align(Alignment.End), enabled = new.isNotEmpty()) { Text(stringResource(R.string.add)) }
        }
    })
}

/** One order that the console is working on, or has finished. */
@Composable
fun JobRow(j: HubJob, modifier: Modifier) {
    val m = Graph.unpacker
    var asking by remember { mutableStateOf(false) }
    var leaving by remember { mutableStateOf(false) }
    val soft = MaterialTheme.colorScheme.onSurfaceVariant
    val bad = j.state == "failed"
    if (asking) AskPassword(j) { asking = false }
    if (leaving) Confirm(stringResource(if (j.active || j.state == "password") R.string.unpack_cancel else R.string.unpack_remove), stringResource(if (j.active || j.state == "password") R.string.unpack_cancel_hint else R.string.unpack_remove_hint), stringResource(if (j.active || j.state == "password") R.string.stop else R.string.remove), onDismiss = { leaving = false }) { if (j.active || j.state == "password") m.cancel(j) else m.remove(j) }
    val percent = if (j.stage == "extracting" && j.total > 0) (j.done * 100 / j.total).toInt().coerceIn(0, 100) else if (j.stage == "installing") j.pkgs.firstOrNull { it.state == "installing" }?.percent?.takeIf { it > 0 } else null
    Column(modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).background(MaterialTheme.colorScheme.surfaceContainer).padding(start = 14.dp, top = 8.dp, bottom = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.FolderZip, stringResource(R.string.unpack), Modifier.size(20.dp), tint = soft)
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(j.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(status(j, percent), style = MaterialTheme.typography.bodySmall, color = if (bad) MaterialTheme.colorScheme.error else soft)
            }
            if (bad || j.state == "canceled") IconBtn(Icons.Outlined.Refresh, stringResource(R.string.retry)) { m.retry(j) }
            IconBtn(Icons.Outlined.Close, stringResource(if (j.active) R.string.cancel else R.string.remove)) { if (j.over) m.remove(j) else leaving = true }
        }
        if (j.state != "done" && (j.pkgs.size > 1 || j.pkgs.any { it.state == "failed" })) Column(Modifier.padding(start = 32.dp, top = 6.dp, end = 14.dp)) {
            j.pkgs.forEach { p ->
                val kind = stringResource(when (p.kind) { 0 -> R.string.pkg_game; 1 -> R.string.pkg_patch; else -> R.string.pkg_extra })
                val state = when (p.state) { "done" -> stringResource(R.string.pkg_done); "handed" -> stringResource(R.string.pkg_requested); "installing" -> stringResource(R.string.installing); "skipped" -> stringResource(R.string.pkg_skipped); "failed" -> pkgError(p.error); else -> stringResource(R.string.waiting) }
                Text(listOf(p.title, kind, p.version).filter { it.isNotEmpty() }.joinToString("  ·  ") + "\n" + state, Modifier.padding(vertical = 3.dp), style = MaterialTheme.typography.bodySmall, color = if (p.state == "failed") MaterialTheme.colorScheme.error else soft)
            }
        }
        if (j.state == "password") FilledTonalButton({ asking = true }, Modifier.padding(start = 32.dp, top = 8.dp)) { Text(stringResource(R.string.password_enter)) }
        if (bad && j.error == "space" && j.clean && !j.early) FilledTonalButton({ m.retry(j, early = true) }, Modifier.padding(start = 32.dp, top = 8.dp, end = 14.dp)) { Text(stringResource(R.string.unpack_early_retry)) }
        if (j.state == "running") {
            val bar = Modifier.fillMaxWidth().padding(top = 8.dp, end = 14.dp)
            if (percent != null) LinearProgressIndicator({ percent / 100f }, bar, color = Hue.Amber, trackColor = MaterialTheme.colorScheme.surfaceContainerHighest, drawStopIndicator = {})
            else if (!LocalSettings.current.reduceMotion) LinearProgressIndicator(bar, color = Hue.Amber, trackColor = MaterialTheme.colorScheme.surfaceContainerHighest)
        }
    }
}

@Composable
private fun pkgError(e: String) = when (e) { "no_installer", "no_answer" -> stringResource(R.string.err_no_installer); "lost", "interrupted" -> stringResource(R.string.err_unknown_install); else -> stringResource(R.string.console_said, e) }

@Composable
private fun status(j: HubJob, percent: Int?): String = when (j.state) {
    "queued" -> stringResource(R.string.waiting)
    "running" -> when (j.stage) {
        "checking" -> stringResource(R.string.unpack_opening)
        "extracting" -> if (percent != null) stringResource(R.string.extracting_n, percent) + "  ·  " + size(j.done) + " / " + size(j.total) else stringResource(R.string.extracting)
        "installing" -> listOf(if (percent != null) stringResource(R.string.installing_n, percent) else stringResource(R.string.installing), j.current).filter { it.isNotEmpty() }.joinToString("  ·  ")
        "cleaning" -> stringResource(R.string.unpack_cleaning)
        else -> stringResource(R.string.working)
    }
    "password" -> stringResource(R.string.password_needed, j.arg)
    "done" -> listOfNotNull(stringResource(if (j.kept) R.string.unpack_kept else R.string.done), j.results.takeIf { it.isNotEmpty() }?.joinToString("\n")).joinToString("\n")
    "canceled" -> stringResource(R.string.unpack_canceled)
    else -> when (j.error) {
        "missing_part" -> stringResource(R.string.unpack_err_part, j.arg)
        "damaged", "bad_pkg" -> stringResource(R.string.unpack_err_damaged, j.arg)
        "unsupported", "not_archive" -> stringResource(R.string.unpack_err_format, j.arg)
        "space" -> { val (need, free) = j.arg.split('/').map { it.toLongOrNull() ?: 0 }.let { it.first() to it.last() }; if (need > 0) stringResource(R.string.unpack_err_space, size(need), size(free)) else stringResource(R.string.err_console_full) }
        "install" -> stringResource(R.string.unpack_err_install)
        "no_installer" -> stringResource(R.string.err_no_installer)
        "interrupted" -> stringResource(R.string.unpack_err_interrupted)
        else -> stringResource(R.string.console_said, j.error + " " + j.arg)
    }
}

@Composable
private fun AskPassword(j: HubJob, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf("") }
    var keep by rememberSaveable { mutableStateOf(true) }
    fun done() { if (text.isNotEmpty()) { onDismiss(); Graph.unpacker.answer(j, text, keep) } }
    AlertDialog(onDismiss, { TextButton(::done, enabled = text.isNotEmpty()) { Text(stringResource(R.string.try_it)) } }, dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } }, title = { Text(stringResource(R.string.password_enter)) }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(j.arg)
            PasswordField(text, R.string.password, ::done) { text = it }
            Row(Modifier.fillMaxWidth().toggleable(keep, role = Role.Checkbox) { keep = it }.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) { Checkbox(keep, null, Modifier.padding(end = 12.dp)); Text(stringResource(R.string.password_keep)) }
        }
    })
}
