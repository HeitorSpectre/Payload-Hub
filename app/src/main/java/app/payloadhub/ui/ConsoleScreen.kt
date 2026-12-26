package app.payloadhub.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.payloadhub.Graph
import app.payloadhub.R
import app.payloadhub.core.*

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WindowInsets.Companion.isImeVisibleCompat() = isImeVisible

/** The console's light bar: off, blue while it looks for the PS5, white when connected, amber while files move. */
@Composable
fun LinkBar(onSettings: () -> Unit, onClick: () -> Unit) {
    val link by Graph.link.state.collectAsStateWithLifecycle()
    val list by Graph.consoles.state.collectAsStateWithLifecycle()
    val speeds by Graph.transfers.speeds.collectAsStateWithLifecycle()
    val c = list.current ?: return
    val dark = androidx.compose.foundation.isSystemInDarkTheme()
    val color by animateColorAsState(when {
        speeds.isNotEmpty() -> Hue.Amber
        link.status == Status.ONLINE -> if (dark) Color.White else Hue.Ink
        link.status == Status.CONNECTING -> Hue.Blue
        link.status == Status.OFFLINE -> if (link.elf == true) Hue.Amber else Hue.Red
        else -> MaterialTheme.colorScheme.outlineVariant
    }, tween(400), label = "light")
    val moving = link.status == Status.CONNECTING || speeds.isNotEmpty()
    val pulse = if (moving && !LocalSettings.current.reduceMotion) rememberInfiniteTransition(label = "pulse").animateFloat(1f, .35f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "a").value else 1f
    Column(Modifier.background(MaterialTheme.colorScheme.surfaceContainerLow).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))) {
        Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(start = 20.dp, end = 8.dp).heightIn(min = 60.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(c.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val state = when (link.status) {
                    Status.ONLINE -> if (speeds.values.sum() > 0) size(speeds.values.sum()) + "/s" else stringResource(R.string.connected)
                    Status.OFFLINE -> stringResource(if (link.elf == true) R.string.only_loader else R.string.offline)
                    else -> stringResource(R.string.connecting)
                }
                Text("${c.host}  ·  $state", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (link.status == Status.OFFLINE) IconBtn(Icons.Outlined.Refresh, stringResource(R.string.retry)) { Graph.link.retry() }
            IconBtn(Icons.Outlined.UnfoldMore, stringResource(R.string.consoles), onClick = onClick)
            IconBtn(Icons.Outlined.Settings, stringResource(R.string.settings), onClick = onSettings)
        }
        Box(Modifier.fillMaxWidth().height(3.dp).alpha(pulse).background(color))
    }
}

/** Says what is wrong when it can be known: no Wi-Fi, or the phone and the PS5 on different networks. */
@Composable
fun offlineHint(): String {
    val network by Graph.wifi.network.collectAsStateWithLifecycle()
    val own = remember(network) { Graph.wifi.address() }
    val ps5 = Graph.consoles.current?.host
    return when {
        network == null -> stringResource(R.string.no_wifi)
        own != null && ps5 != null && own.substringBeforeLast('.') != ps5.substringBeforeLast('.') -> stringResource(R.string.other_network, own, ps5)
        else -> stringResource(R.string.offline_hint)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConsoleScreen(canClose: Boolean, onClose: () -> Unit) {
    val list by Graph.consoles.state.collectAsStateWithLifecycle()
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var typedHost by rememberSaveable { mutableStateOf("") }
    if (editing != null) {
        ConsoleForm(list.all.find { it.id == editing }, typedHost, onBack = { editing = null }) { Graph.consoles.save(it); editing = null; onClose() }
        return
    }
    val network by Graph.wifi.network.collectAsStateWithLifecycle()
    var scan by remember { mutableIntStateOf(0) }
    var progress by remember { mutableFloatStateOf(0f) }
    var running by remember { mutableStateOf(false) }
    val found = remember { mutableStateListOf<Wifi.Found>() }
    LaunchedEffect(scan) {
        if (scan == 0) return@LaunchedEffect
        found.clear(); progress = 0f; running = true
        try { Graph.wifi.scan(2121, 9021, { progress = it }) { found += it } } finally { running = false }
    }
    Scaffold(topBar = {
        TopAppBar({ Text(stringResource(if (list.all.isEmpty()) R.string.app_name else R.string.consoles)) },
            navigationIcon = { if (canClose) IconBtn(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(R.string.back), onClick = onClose) })
    }) { pad ->
        Column(Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (list.all.isEmpty()) Column(Modifier.padding(vertical = 24.dp)) {
                Text(stringResource(R.string.no_console), style = MaterialTheme.typography.headlineSmall)
                Text(stringResource(R.string.no_console_hint), Modifier.padding(top = 6.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            list.all.forEach { c ->
                Item(c.name, c.host, selected = c.id == list.current?.id, onClick = { Graph.consoles.select(c.id); onClose() }) {
                    IconBtn(Icons.Outlined.Edit, stringResource(R.string.edit_console)) { editing = c.id }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Button({ scan++ }, Modifier.weight(1f).heightIn(min = 48.dp), enabled = !running && network != null) { Text(stringResource(R.string.find_console)) }
                OutlinedButton({ typedHost = ""; editing = "" }, Modifier.weight(1f).heightIn(min = 48.dp)) { Text(stringResource(R.string.add_console)) }
            }
            val own = remember(network) { Graph.wifi.address() }
            Text(if (network == null) stringResource(R.string.no_wifi) else stringResource(R.string.phone_address, own ?: "–"), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
            if (running) {
                LinearProgressIndicator({ progress }, Modifier.fillMaxWidth())
                Text(stringResource(R.string.finding), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
            }
            val fresh = found.filter { f -> list.all.none { it.host == f.host } }
            fresh.forEach { f ->
                Item("PS5", f.host + if (f.elf) "  ·  " + stringResource(R.string.elf_ready) else "", onClick = { typedHost = f.host; editing = "" }) { Icon(Icons.Outlined.Add, stringResource(R.string.add_console), Modifier.padding(end = 12.dp)) }
            }
            if (!running && scan > 0 && found.isEmpty()) Text(stringResource(R.string.found_none), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun Item(title: String, sub: String, selected: Boolean = false, onClick: () -> Unit, trailing: @Composable () -> Unit) =
    Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).background(MaterialTheme.colorScheme.surfaceContainer).clickable(onClick = onClick).padding(start = 16.dp, end = 4.dp).heightIn(min = 68.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(if (selected) Hue.Blue else MaterialTheme.colorScheme.outlineVariant))
        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(sub, style = Mono, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        trailing()
    }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ConsoleForm(old: Console?, host0: String, onBack: () -> Unit, onSave: (Console) -> Unit) {
    var name by rememberSaveable { mutableStateOf(old?.name ?: "PS5") }
    var host by rememberSaveable { mutableStateOf(old?.host ?: host0) }
    var ftp by rememberSaveable { mutableStateOf("${old?.ftpPort ?: 2121}") }
    var elf by rememberSaveable { mutableStateOf("${old?.elfPort ?: 9021}") }
    var tried by rememberSaveable { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val ok = Address.valid(host) && Address.port(ftp) != null && Address.port(elf) != null
    fun save() {
        tried = true
        if (ok) { focus.clearFocus(); onSave(Console(old?.id ?: Graph.consoles.newId(), name.trim().ifEmpty { "PS5" }, host, Address.port(ftp)!!, Address.port(elf)!!)) }
    }
    BackHandler(onBack = onBack)
    if (removing) Confirm(stringResource(R.string.remove_console), old!!.name, stringResource(R.string.remove), onDismiss = { removing = false }) { Graph.consoles.remove(old.id); onBack() }
    Scaffold(
        topBar = {
            TopAppBar({ Text(stringResource(if (old == null) R.string.add_console else R.string.edit_console)) },
                navigationIcon = { IconBtn(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(R.string.back), onClick = onBack) },
                actions = { if (old != null) IconBtn(Icons.Outlined.Delete, stringResource(R.string.remove)) { removing = true } })
        },
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { pad ->
        Column(Modifier.fillMaxSize().padding(pad).consumeWindowInsets(pad).verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            val next = KeyboardActions(onNext = { focus.moveFocus(FocusDirection.Next) }, onDone = { save() })
            val badHost = (tried || host.count { it == '.' } == 3 && !host.endsWith('.')) && !Address.valid(host)
            OutlinedTextField(host, { host = Address.clean(it) }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.ip_address)) }, placeholder = { Text("192.168.0.10") },
                isError = badHost, supportingText = if (badHost) ({ Text(stringResource(R.string.bad_ip)) }) else null, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Next), keyboardActions = next)
            OutlinedTextField(name, { name = it.take(40) }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.name)) }, singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Next), keyboardActions = next)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                PortField(ftp, { ftp = it }, R.string.ftp_port, ImeAction.Next, next)
                PortField(elf, { elf = it }, R.string.elf_port, ImeAction.Done, next)
            }
            Button({ save() }, Modifier.fillMaxWidth().heightIn(min = 50.dp)) { Text(stringResource(R.string.save)) }
        }
    }
}

@Composable
private fun RowScope.PortField(value: String, set: (String) -> Unit, label: Int, action: ImeAction, actions: KeyboardActions) {
    val bad = Address.port(value) == null
    OutlinedTextField(value, { t -> set(t.filter(Char::isDigit).take(5)) }, Modifier.weight(1f), label = { Text(stringResource(label), maxLines = 1) }, isError = bad,
        supportingText = if (bad) ({ Text(stringResource(R.string.bad_port)) }) else null, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = action), keyboardActions = actions)
}
