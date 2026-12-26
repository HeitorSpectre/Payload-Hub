package app.payloadhub.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.payloadhub.Graph
import app.payloadhub.R
import app.payloadhub.core.Status
import app.payloadhub.payload.*
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PayloadScreen(snack: SnackbarHostState) {
    val m = Graph.payloads
    val items by m.items.collectAsStateWithLifecycle()
    val remote by m.remote.collectAsStateWithLifecycle()
    val searching by m.searching.collectAsStateWithLifecycle()
    val session by m.session.collectAsStateWithLifecycle()
    val link by Graph.link.state.collectAsStateWithLifecycle()
    var place by rememberSaveable { mutableIntStateOf(0) } // on the phone, on the console, in the manager
    val onConsole = place == 1
    var doubtful by remember { mutableStateOf<Payload?>(null) }
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    val console = Graph.link.console
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) scope.launch { val n = m.import(uris); if (n > 0) snack.showSnackbar(ctx.getString(R.string.not_added, n)) }
    }
    val packages = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { if (it.isNotEmpty()) Graph.packages.fromPhone(it) }
    val archives = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { if (it.isNotEmpty()) Graph.unpacker.fromPhone(it) }
    var adding by remember { mutableStateOf(false) }
    var asking by remember { mutableStateOf<Payload?>(null) }
    val confirm = LocalSettings.current.confirmSend
    fun check(p: Payload) { scope.launch { if (m.isElf(p) == false) doubtful = p else m.send(p) } }
    fun send(p: Payload) { if (confirm) asking = p else check(p) }
    asking?.let { p -> AlertDialog({ asking = null }, { TextButton({ asking = null; check(p) }) { Text(stringResource(R.string.send)) } }, dismissButton = { TextButton({ asking = null }) { Text(stringResource(R.string.cancel)) } }, title = { Text(stringResource(R.string.confirm_send_title, p.name)) }) }
    LaunchedEffect(console?.id) { m.forget() }
    LaunchedEffect(onConsole, link.status, remote == null) { if (onConsole && remote == null && link.status == Status.ONLINE) m.search() }

    doubtful?.let { p -> Confirm(stringResource(R.string.not_elf), stringResource(R.string.not_elf_hint, console?.elfPort ?: 9021), stringResource(R.string.send_anyway), onDismiss = { doubtful = null }) { m.send(p) } }

    Column(Modifier.fillMaxSize()) {
        BoxWithConstraints(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 12.dp)) {
            // the three names share the width evenly, so they shrink together until the longest one fits, whatever the language or text size
            val names = listOf(R.string.on_phone, R.string.on_console, R.string.manager).map { stringResource(it) }
            val style = MaterialTheme.typography.labelLarge
            val measurer = rememberTextMeasurer()
            val widest = names.maxOf { measurer.measure(it, style, softWrap = false, maxLines = 1).size.width }
            val fit = (with(LocalDensity.current) { (maxWidth / 3 - 28.dp).toPx() } / widest).coerceIn(.4f, 1f)
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                names.forEachIndexed { i, t ->
                    SegmentedButton(place == i, { place = i }, SegmentedButtonDefaults.itemShape(i, 3), icon = {}) { Text(t, fontSize = style.fontSize * fit, letterSpacing = style.letterSpacing * fit, maxLines = 1, softWrap = false) }
                }
            }
        }
        if (place == 2) { ManagerPane(snack); return@Column }
        if ((link.status == Status.ONLINE && link.elf != null || link.elf == true)) Text(stringResource(if (link.elf == true) R.string.elf_ready else R.string.elf_off) + "  ·  ${console?.elfPort}",
            Modifier.padding(horizontal = 20.dp, vertical = 6.dp), style = MaterialTheme.typography.bodySmall, color = if (link.elf == true) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error)
        session?.let { SessionCard(it) }
        val shown = (if (onConsole) remote.orEmpty().map { r -> items.find { it.id == r.id } ?: r } else items.filter { it.remote == null || it.favorite })
            .sortedWith(compareByDescending<Payload> { it.favorite }.thenByDescending { if (onConsole) 0 else it.lastSent })
        val body: @Composable () -> Unit = {
            if (shown.isEmpty()) when {
                !onConsole -> Empty(Icons.Outlined.RocketLaunch, stringResource(R.string.no_payloads), stringResource(R.string.no_payloads_hint), stringResource(R.string.add_payload)) { pick.launch(arrayOf("*/*")) }
                link.status == Status.OFFLINE -> Empty(Icons.Outlined.LinkOff, stringResource(R.string.offline), offlineHint(), stringResource(R.string.retry)) { Graph.link.retry() }
                !searching && remote != null -> Empty(Icons.Outlined.RocketLaunch, stringResource(R.string.no_remote))
                else -> Box(Modifier.fillMaxSize())
            } else LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp, 10.dp, 20.dp, 96.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(shown, { it.remote ?: it.id }) { p -> PayloadRow(p, session?.phase in setOf(Phase.PREPARING, Phase.SENDING), { send(p) }) }
            }
        }
        Box(Modifier.weight(1f)) {
            if (onConsole) PullToRefreshBox(searching, { m.search() }, Modifier.fillMaxSize()) { body() } else body()
            Box(Modifier.align(Alignment.BottomEnd).padding(20.dp)) {
                FloatingActionButton({ adding = true }, containerColor = MaterialTheme.colorScheme.primary) { Icon(Icons.Outlined.Add, stringResource(R.string.add)) }
                DropdownMenu(adding, { adding = false }) {
                    DropdownMenuItem({ Text(stringResource(R.string.add_payload)) }, { adding = false; place = 0; pick.launch(arrayOf("*/*")) }, leadingIcon = { Icon(Icons.Outlined.RocketLaunch, null) })
                    DropdownMenuItem({ Text(stringResource(R.string.install_pkg)) }, { adding = false; packages.launch(arrayOf("*/*")) }, leadingIcon = { Icon(Icons.Outlined.InstallDesktop, null) })
                    DropdownMenuItem({ Text(stringResource(R.string.unpack)) }, { adding = false; archives.launch(arrayOf("*/*")) }, leadingIcon = { Icon(Icons.Outlined.FolderZip, null) })
                }
            }
        }
    }
}

@Composable
private fun PayloadRow(p: Payload, busy: Boolean, onSend: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val ctx = LocalContext.current
    Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).background(MaterialTheme.colorScheme.surfaceContainer).padding(start = 16.dp).padding(vertical = if (LocalSettings.current.largeRows) 20.dp else 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (p.favorite) Icon(Icons.Rounded.Star, stringResource(R.string.favorite), Modifier.padding(end = 4.dp).size(16.dp), tint = Hue.Amber)
                Text(p.name, style = MaterialTheme.typography.titleMedium, maxLines = 4, overflow = TextOverflow.Ellipsis)
            }
            Text(listOfNotNull(size(p.size), if (p.lastSent > 0) stringResource(R.string.last_sent, ago(ctx, p.lastSent)) else null).joinToString("  ·  "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            p.remote?.let { Text(it.substringBeforeLast('/'), style = Mono.copy(fontSize = MaterialTheme.typography.labelSmall.fontSize), color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.StartEllipsis) }
        }
        FilledTonalButton(onSend, Modifier.padding(start = 8.dp), enabled = !busy) { Text(stringResource(R.string.send)) }
        Box {
            IconBtn(Icons.Outlined.MoreVert, stringResource(R.string.more)) { menu = true }
            DropdownMenu(menu, { menu = false }) {
                DropdownMenuItem({ Text(stringResource(R.string.favorite)) }, { menu = false; Graph.payloads.favorite(p) }, leadingIcon = { Icon(if (p.favorite) Icons.Rounded.Star else Icons.Outlined.StarOutline, null) })
                if (p.remote == null) DropdownMenuItem({ Text(stringResource(R.string.remove)) }, { menu = false; Graph.payloads.remove(p) }, leadingIcon = { Icon(Icons.Outlined.Delete, null) })
            }
        }
    }
}

@Composable
private fun SessionCard(s: Session) {
    val bad = s.phase == Phase.FAILED || s.phase == Phase.REFUSED
    // the console's core: ink in both themes, because it is a terminal
    Column(Modifier.padding(20.dp, 10.dp, 20.dp, 0.dp).fillMaxWidth().clip(MaterialTheme.shapes.medium).background(Color(0xFF07090D)).padding(start = 16.dp, bottom = 14.dp)) {
        CompositionLocalProvider(LocalContentColor provides Color(0xFFECEEF3)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(top = 10.dp)) {
                    Text(s.payload.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(when (s.phase) {
                        Phase.PREPARING -> stringResource(R.string.preparing)
                        Phase.SENDING -> stringResource(R.string.sending, if (s.payload.size > 0) (s.sent * 100 / s.payload.size).toInt() else 0)
                        Phase.LISTENING -> stringResource(R.string.listening)
                        Phase.FINISHED -> stringResource(R.string.finished)
                        Phase.REFUSED -> stringResource(R.string.refused)
                        Phase.FAILED -> stringResource(R.string.send_failed)
                    }, style = MaterialTheme.typography.bodySmall, color = if (bad) Color(0xFFFF8A8D) else Color(0xFF9BA3B4))
                }
                IconBtn(Icons.Outlined.Close, stringResource(R.string.close)) { Graph.payloads.dismiss() }
            }
            if (s.phase == Phase.SENDING) LinearProgressIndicator({ if (s.payload.size > 0) s.sent.toFloat() / s.payload.size else 0f }, Modifier.fillMaxWidth().padding(top = 10.dp, end = 16.dp), color = Hue.Blue, trackColor = Color(0xFF252B37))
            if (s.log.isNotBlank()) {
                val scroll = rememberScrollState()
                LaunchedEffect(s.log) { scroll.scrollTo(scroll.maxValue) }
                SelectionContainer(Modifier.padding(top = 10.dp, end = 16.dp).heightIn(max = 180.dp).verticalScroll(scroll)) { Text(s.log.trimEnd(), style = Mono, color = Color(0xFFC9D0DE)) }
            }
        }
    }
}
