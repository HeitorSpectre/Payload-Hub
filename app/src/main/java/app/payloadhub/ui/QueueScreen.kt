package app.payloadhub.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.payloadhub.Graph
import app.payloadhub.R
import app.payloadhub.transfer.*
import app.payloadhub.transfer.State

@Composable
fun QueueScreen() {
    val e = Graph.transfers
    val items by e.items.collectAsStateWithLifecycle()
    val speeds by e.speeds.collectAsStateWithLifecycle()
    val parallel by e.parallel.collectAsStateWithLifecycle()
    var cancelling by remember { mutableStateOf<Transfer?>(null) }
    cancelling?.let { t -> Confirm(stringResource(R.string.cancel_transfer), stringResource(when { t.asked && t.state != State.FAILED && t.installer?.progress == false -> R.string.cancel_goes_on; t.kind == Kind.INSTALL -> R.string.cancel_keeps; else -> R.string.cancel_transfer_hint }), stringResource(R.string.cancel), dismiss = stringResource(R.string.keep_going), onDismiss = { cancelling = null }) { e.cancel(t.id) } }
    val jobs by Graph.unpacker.jobs.collectAsStateWithLifecycle()
    if (items.isEmpty() && jobs.isEmpty()) { Empty(Icons.Outlined.SwapVert, stringResource(R.string.no_transfers), stringResource(R.string.no_transfers_hint)); return }
    val sorted = remember(items) { items.sortedWith(compareBy({ when (it.state) { State.RUNNING -> 0; State.FAILED -> 1; State.QUEUED -> 2; State.PAUSED -> 3; State.DONE -> 4 } }, { if (it.state == State.DONE) -it.id else it.priority.ordinal.toLong() }, { it.id })) }
    val active = items.filter { it.active }
    val still = LocalSettings.current.reduceMotion
    // a new order goes on top: show it, it may be asking for a password
    val list = rememberLazyListState(); val newest = jobs.firstOrNull()?.id
    LaunchedEffect(newest) { if (newest != null) list.scrollToItem(0) }
    LazyColumn(Modifier.fillMaxSize(), list, contentPadding = PaddingValues(20.dp, 14.dp, 20.dp, 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(jobs, { "job" + it.id }) { JobRow(it, if (still) Modifier else Modifier.animateItem()) }
        if (items.isNotEmpty() || jobs.any { it.over }) item("head") {
            Column {
                if (active.isNotEmpty()) {
                    val left = active.sumOf { it.size - it.done }; val v = speeds.values.sum()
                    Text(if (v > 0) size(v) + "/s" else active.firstOrNull { it.state == State.RUNNING && it.installing }?.let { installing(it) } ?: stringResource(R.string.waiting), style = MaterialTheme.typography.headlineSmall)
                    Text(listOfNotNull(pluralStringResource(R.plurals.files_left, active.size, active.size), if (left > 0) size(left) else null, if (v > 0) stringResource(R.string.time_left, span(left / v)) else null).joinToString("  ·  "), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                }
                FlowRow(Modifier.padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (active.isNotEmpty()) AssistChip({ e.pauseAll() }, { Text(stringResource(R.string.pause_all)) })
                    if (items.any { it.state == State.PAUSED || it.state == State.FAILED }) AssistChip({ e.resumeAll() }, { Text(stringResource(R.string.resume_all)) })
                    if (items.any { it.state == State.DONE } || jobs.any { it.over }) AssistChip({ e.clearFinished(); Graph.unpacker.clearFinished() }, { Text(stringResource(R.string.clear_finished)) })
                    var menu by remember { mutableStateOf(false) }
                    Box {
                        AssistChip({ menu = true }, { Text(stringResource(R.string.at_once) + ": $parallel") }, trailingIcon = { Icon(Icons.Outlined.ExpandMore, null, Modifier.size(18.dp)) })
                        DropdownMenu(menu, { menu = false }) { for (n in 1..3) DropdownMenuItem({ Text("$n") }, { menu = false; e.setParallel(n) }) }
                    }
                }
            }
        }
        items(sorted, { it.id }) { t -> Row1(t, speeds[t.id], if (still) Modifier else Modifier.animateItem()) { if (t.state == State.DONE) e.cancel(t.id) else cancelling = t } }
    }
}

@Composable
private fun reason(e: String?) = reason(LocalContext.current, e)

fun reason(ctx: android.content.Context, e: String?): String = when (e) {
    null, Fail.NETWORK -> ctx.getString(R.string.err_network)
    Fail.MISSING -> ctx.getString(R.string.err_missing)
    Fail.GAME -> ctx.getString(R.string.pkg_skipped)
    Fail.CHANGED -> ctx.getString(R.string.err_changed)
    Fail.CONSOLE_FULL -> ctx.getString(R.string.err_console_full)
    Fail.PHONE_FULL -> ctx.getString(R.string.err_phone_full)
    Fail.NO_CONSOLE -> ctx.getString(R.string.err_no_console)
    Fail.PHONE_FILE -> ctx.getString(R.string.err_phone_file)
    Fail.IMAGE -> ctx.getString(R.string.err_image)
    Fail.NO_INSTALLER -> ctx.getString(R.string.err_no_installer)
    Fail.UNKNOWN_INSTALL -> ctx.getString(R.string.err_unknown_install)
    else -> ctx.getString(R.string.console_said, e)
}

@Composable
private fun Row1(t: Transfer, speed: Long?, modifier: Modifier, onCancel: () -> Unit) {
    val e = Graph.transfers
    var menu by remember { mutableStateOf(false) }
    val soft = MaterialTheme.colorScheme.onSurfaceVariant
    Column(modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).background(MaterialTheme.colorScheme.surfaceContainer).padding(start = 14.dp, top = 8.dp, bottom = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            val (icon, where) = when (t.kind) { Kind.UPLOAD -> Icons.Outlined.ArrowUpward to R.string.to_console; Kind.DOWNLOAD -> Icons.Outlined.ArrowDownward to R.string.to_phone; Kind.COPY -> Icons.Outlined.ContentCopy to R.string.in_console; Kind.INSTALL -> Icons.Outlined.InstallDesktop to R.string.install_pkg }
            Icon(icon, stringResource(where), Modifier.size(20.dp), tint = soft)
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(t.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val bits = buildList {
                    when (t.state) {
                        State.RUNNING -> if (t.installing) add(installing(t)) else { add("${size(t.done)} / ${size(t.size)}"); if (speed != null && speed > 0) { add(size(speed) + "/s"); add(stringResource(R.string.time_left, span((t.size - t.done) / speed))) } }
                        State.QUEUED -> { add(stringResource(R.string.waiting)); add(size(t.size)) }
                        State.PAUSED -> { add(stringResource(R.string.paused)); add("${size(t.done)} / ${size(t.size)}") }
                        State.DONE -> if (t.install) { add(stringResource(if (t.confirmed) R.string.pkg_done else R.string.pkg_requested)); add(size(t.size)) } else { add(stringResource(R.string.done)); add(size(t.size)); add(if (t.kind == Kind.DOWNLOAD) t.dst else t.dst.substringBeforeLast('/').ifEmpty { "/" }) }
                        State.FAILED -> add(reason(t.error))
                    }
                    if (t.priority != Priority.NORMAL && t.state != State.DONE) add(stringResource(R.string.priority) + ": " + stringResource(if (t.priority == Priority.HIGH) R.string.high else R.string.low))
                }
                Text(bits.joinToString("  ·  "), style = MaterialTheme.typography.bodySmall, color = if (t.state == State.FAILED) MaterialTheme.colorScheme.error else soft, maxLines = if (t.state == State.FAILED) 8 else 4, overflow = TextOverflow.Ellipsis)
            }
            when {
                t.installing && t.state == State.RUNNING -> {} // the console is the one working now
                t.active -> IconBtn(Icons.Outlined.Pause, stringResource(R.string.pause)) { e.pause(t.id) }
                t.state == State.PAUSED -> IconBtn(Icons.Outlined.PlayArrow, stringResource(R.string.resume)) { e.resume(t.id) }
                t.state == State.FAILED -> IconBtn(Icons.Outlined.Refresh, stringResource(R.string.retry)) { e.resume(t.id) }
            }
            if (t.state == State.DONE) IconBtn(Icons.Outlined.Close, stringResource(R.string.remove), onClick = onCancel) else Box {
                IconBtn(Icons.Outlined.MoreVert, stringResource(R.string.more)) { menu = true }
                DropdownMenu(menu, { menu = false }) {
                    Text(stringResource(R.string.priority), Modifier.padding(horizontal = 12.dp, vertical = 6.dp), style = MaterialTheme.typography.labelMedium, color = soft)
                    listOf(Priority.HIGH to R.string.high, Priority.NORMAL to R.string.normal, Priority.LOW to R.string.low).forEach { (p, s) ->
                        DropdownMenuItem({ Text(stringResource(s)) }, { menu = false; e.setPriority(t.id, p) }, trailingIcon = { if (t.priority == p) Icon(Icons.Outlined.Check, null) })
                    }
                    HorizontalDivider()
                    DropdownMenuItem({ Text(stringResource(R.string.cancel)) }, { menu = false; onCancel() }, leadingIcon = { Icon(Icons.Outlined.Close, null) })
                }
            }
        }
        if (t.state == State.RUNNING && t.installing && t.percent == null && !LocalSettings.current.reduceMotion) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp, end = 14.dp), color = Hue.Amber, trackColor = MaterialTheme.colorScheme.surfaceContainerHighest)
        else if (t.state == State.RUNNING || t.state == State.PAUSED) LinearProgressIndicator({ if (t.percent != null) t.percent / 100f else if (t.size > 0) t.done.toFloat() / t.size else 0f }, Modifier.fillMaxWidth().padding(top = 8.dp, end = 14.dp),
            color = if (t.state == State.RUNNING) Hue.Amber else MaterialTheme.colorScheme.outline, trackColor = MaterialTheme.colorScheme.surfaceContainerHighest, drawStopIndicator = {})
    }
}

@Composable
private fun installing(t: Transfer) = t.percent?.let { stringResource(R.string.installing_n, it) } ?: stringResource(R.string.installing)
