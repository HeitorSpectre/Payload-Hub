package app.payloadhub.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.layout.LocalPinnableContainer
import app.payloadhub.Graph
import app.payloadhub.R
import app.payloadhub.core.*
import app.payloadhub.payload.*

@Composable
private fun seconds(ms: Long): String {
    val l = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
    return java.text.NumberFormat.getInstance(l).apply { maximumFractionDigits = 3; isGroupingUsed = false }.format(ms / 1000.0)
}

/** Moves a line while the finger is down. The list itself changes as soon as the finger passes a neighbour. */
private class Dragger(val list: LazyListState, val move: (Int, Int) -> Unit) {
    var id by mutableStateOf<Int?>(null)
    var offset by mutableFloatStateOf(0f)
    /** Where the layout must show the line before the next move counts. */
    private var expected: Int? = null
    /** The last direction of the finger. */
    private var way = 0f

    fun start(step: Int) { id = step; offset = 0f; expected = null; way = 0f }
    fun stop() { id = null; offset = 0f; expected = null }

    private fun lines() = list.layoutInfo.visibleItemsInfo.filter { (it.key as? String)?.startsWith("s") == true }

    fun drag(dy: Float) { offset += dy; if (dy != 0f) way = dy; settle() }

    private fun settle() {
        val lines = lines()
        val cur = lines.find { it.key == "s$id" } ?: return
        if (expected != null && cur.index != expected) return
        expected = null
        val over = Reorder.target(Span(cur.index, cur.offset, cur.size), offset, lines.map { Span(it.index, it.offset, it.size) }) ?: return
        offset += if (over.index > cur.index) cur.offset - (over.start + over.size - cur.size) else cur.offset - over.start
        expected = over.index
        // keeps the screen still when the first visible line is one of the two
        list.requestScrollToItem(list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset)
        move(id!!, over.index - FIRST)
    }

    /** Called for every frame while a line is held: near an edge the list goes on by itself, even with the finger still. */
    fun edge(count: Int) {
        val info = list.layoutInfo
        val cur = lines().find { it.key == "s$id" }
        // a tall neighbour can push the place of the line off the screen: the list follows until it shows again
        if (cur == null) { offset += list.dispatchRawDelta(if (way < 0) -24f else 24f); settle(); return }
        val top = cur.offset + offset
        // half a line before the edge is close enough: the finger cannot go much further
        val near = cur.size / 2f
        val below = top + cur.size + near - info.viewportEndOffset; val above = info.viewportStartOffset + near - top
        val step = when {
            below > 0 && way > 0 && cur.index - FIRST < count - 1 -> (below / 6).coerceIn(3f, 24f)
            above > 0 && way < 0 && cur.index > FIRST -> -(above / 6).coerceIn(3f, 24f)
            else -> return
        }
        offset += list.dispatchRawDelta(step)
        settle()
    }

    /** The place of the first line in the list on screen: the title comes before it. */
    private companion object { const val FIRST = 1 }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ColumnScope.ManagerPane(snack: SnackbarHostState) {
    val m = Graph.manager
    val v by m.view.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    val consoles by Graph.consoles.state.collectAsStateWithLifecycle()
    val link by Graph.link.state.collectAsStateWithLifecycle()
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { if (it != null) m.upload(it) }
    var adding by rememberSaveable { mutableStateOf(false) }
    var catalog by rememberSaveable { mutableStateOf(false) }
    var newDelay by rememberSaveable { mutableStateOf(false) }
    var after by rememberSaveable { mutableStateOf<Int?>(null) }
    var changing by remember { mutableStateOf<Step?>(null) }
    var starting by remember { mutableStateOf<Slot?>(null) }
    var removing by remember { mutableStateOf<Slot?>(null) }
    var startDelay by rememberSaveable { mutableStateOf(false) }
    val confirm = LocalSettings.current.confirmSend

    LaunchedEffect(consoles.current, link.status == Status.ONLINE) { m.enter() }
    LaunchedEffect(Unit) { m.messages.collect { (id, args) -> snack.currentSnackbarData?.dismiss(); snack.showSnackbar(ctx.getString(id, *args.toTypedArray())) } }

    val s = v.state
    if (s == null) {
        if (v.error != null && !v.loading) Empty(Icons.Outlined.LinkOff, stringResource(v.error!!), stringResource(if (v.error == R.string.manager_off) R.string.manager_off_hint else R.string.manager_old_hint), stringResource(R.string.retry)) { m.refresh() }
        else Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
        return
    }
    LaunchedEffect(Unit) { m.offers(false) } // so that updates show without opening the catalogue
    val free = v.working == null
    val names = remember(s) { s.slots.associateBy { it.key } }

    if (newDelay) DelayDialog(null, { newDelay = false }) { m.addDelay(it, after) }
    changing?.let { c -> DelayDialog(c.delay, { changing = null }) { m.change(c.id, it) } }
    if (startDelay) StartDelayDialog(s.startDelay, { startDelay = false }) { m.option("AUTOLOAD_DELAY", it) }
    fun run(p: Slot) { if (confirm) starting = p else m.start(p) }
    starting?.let { p -> AlertDialog({ starting = null }, { TextButton({ starting = null; m.start(p) }) { Text(stringResource(R.string.start)) } }, dismissButton = { TextButton({ starting = null }) { Text(stringResource(R.string.cancel)) } }, title = { Text(stringResource(R.string.start_title, p.name)) }) }
    removing?.let { p -> Confirm(stringResource(R.string.uninstall_title, p.name), stringResource(R.string.uninstall_hint), stringResource(R.string.remove), if (p.key in s.list || v.steps.any { it.key == p.key }) stringResource(R.string.uninstall_listed) else null, onDismiss = { removing = null }) { m.remove(p) } }
    v.clash?.let { AlertDialog({ m.closeClash() }, title = { Text(stringResource(R.string.clash)) }, text = { Text(stringResource(R.string.clash_hint)) }, confirmButton = {
        FlowRow(horizontalArrangement = Arrangement.End) { TextButton({ m.takeTheirs() }) { Text(stringResource(R.string.take_theirs)) }; TextButton({ m.save(true) }) { Text(stringResource(R.string.keep_mine)) } }
    }) }
    v.twin?.let { t -> AlertDialog({ m.twin(null) }, title = { Text(stringResource(R.string.conflict, t.name)) }, confirmButton = {
        FlowRow(horizontalArrangement = Arrangement.End) { TextButton({ m.twin(null) }) { Text(stringResource(R.string.cancel)) }; TextButton({ m.twin("keep_both") }) { Text(stringResource(R.string.keep_both)) }; TextButton({ m.twin("replace") }) { Text(stringResource(R.string.replace)) } }
    }) }
    v.other?.let { (o, e) -> Confirm(stringResource(R.string.conflict, o.name), stringResource(R.string.other_source, listOf(e.source, e.version).filter { it.isNotEmpty() }.joinToString(" ")), stringResource(R.string.replace), onDismiss = { m.closeOther() }) { m.install(o, e.slot) } }
    if (adding) AddSheet(s.slots.filter { p -> v.steps.none { it.key == p.key } }, { adding = false }, { adding = false; after = null; newDelay = true }) { adding = false; m.add(it.key) }
    if (catalog) CatalogSheet(v, snack, { catalog = false }) { m.install(it) }

    v.working?.let { w ->
        Column(Modifier.padding(horizontal = 20.dp, vertical = 10.dp)) {
            Text(listOf(stringResource(w.what), w.name).filter { it.isNotEmpty() }.joinToString(" "), style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            // at 100 % the console is still storing the file
            if (w.progress != null && w.progress < 1f) LinearProgressIndicator({ w.progress }, Modifier.fillMaxWidth().padding(top = 6.dp)) else LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 6.dp))
        }
    }
    val list = rememberLazyListState()
    val dragger = remember(list) { Dragger(list, m::move) }
    val count by rememberUpdatedState(v.steps.size)
    LaunchedEffect(dragger.id != null) { while (dragger.id != null) { withFrameNanos {}; dragger.edge(count) } }
    PullToRefreshBox(v.loading, { m.refresh() }, Modifier.weight(1f).padding(top = 10.dp)) {
        LazyColumn(Modifier.fillMaxSize(), list, contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 24.dp)) {
            item("autoload") {
                Title(stringResource(R.string.autoload))
                Column(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).background(MaterialTheme.colorScheme.surfaceContainer)) {
                    Toggle(R.string.autoload_on, R.string.autoload_hint, s.enabled) { on -> if (free) m.option("AUTOLOAD_ENABLED", on) }
                    Line(stringResource(R.string.start_delay), "${s.startDelay} s", Modifier.clickable(free, role = Role.Button) { startDelay = true })
                }
                Text(stringResource(R.string.order), Modifier.padding(start = 4.dp, top = 16.dp, bottom = 2.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (v.steps.isEmpty()) Text(stringResource(R.string.list_empty), Modifier.padding(start = 4.dp, top = 10.dp, bottom = 6.dp))
            }
            itemsIndexed(v.steps, { _, x -> "s${x.id}" }) { i, step ->
                val held = dragger.id == step.id
                val pin = LocalPinnableContainer.current
                // while held, the line outlives being off the screen; otherwise the finger would lose it
                if (held) DisposableEffect(pin) { val p = pin?.pin(); onDispose { p?.release() } }
                Box(Modifier.zIndex(if (held) 1f else 0f).then(if (held || LocalSettings.current.reduceMotion) Modifier else Modifier.animateItem()).graphicsLayer { if (held) { translationY = dragger.offset; shadowElevation = 12f } }.padding(top = 8.dp)) {
                    StepRow(i, step, names[step.key], v.steps.size, held, Modifier.pointerInput(step.id) {
                        detectVerticalDragGestures({ dragger.start(step.id) }, { dragger.stop() }, { dragger.stop() }) { change, dy -> change.consume(); dragger.drag(dy) }
                    }, { changing = step }, { after = step.id; newDelay = true })
                }
            }
            item("add") {
                FlowRow(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton({ adding = true }) { Text(stringResource(R.string.add_step)) }
                    OutlinedButton({ after = null; newDelay = true }) { Text(stringResource(R.string.add_delay)) }
                }
                Title(stringResource(R.string.installed))
                if (s.slots.isEmpty()) Text(stringResource(R.string.none_installed), Modifier.padding(start = 4.dp, bottom = 8.dp))
            }
            items(s.slots, { "p" + it.key }) { p ->
                val offer = p.sourceUrl?.let { u -> v.offers?.find { it.id == p.id && it.sourceUrl == u && ManagerClient.newer(p, it) } }
                SlotRow(p, offer, free, v.steps.any { it.key == p.key }, { run(p) }, { m.add(p.key) }, { offer?.let { m.install(it) } }, { removing = p })
            }
            item("more") {
                FlowRow(Modifier.fillMaxWidth().padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton({ pick.launch(arrayOf("*/*")) }, enabled = free) { Text(stringResource(R.string.install_file)) }
                    OutlinedButton({ catalog = true; m.offers(false) }) { Text(stringResource(R.string.catalog)) }
                }
                Title(stringResource(R.string.manager_options))
                Column(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).background(MaterialTheme.colorScheme.surfaceContainer)) {
                    OPTIONS.forEach { (k, t, h) -> s.options[k]?.let { on -> Toggle(t, h, on) { x -> if (free) m.option(k, x) } } }
                    if (s.version.isNotEmpty()) Line("Payload Manager", stringResource(R.string.version) + " " + s.version)
                }
            }
        }
    }
    // it waits for the finger to let go: it takes room from the list, more in some languages than in others
    if (v.dirty && dragger.id == null) Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        FlowRow(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.unsaved), Modifier.weight(1f).widthIn(min = 120.dp))
            TextButton({ m.discard() }, enabled = free) { Text(stringResource(R.string.discard)) }
            Button({ m.save() }, enabled = free) { Text(stringResource(R.string.save)) }
        }
    }
}

private val OPTIONS = listOf(
    Triple("AUTO_BROWSER_OPEN", R.string.opt_browser, R.string.opt_browser_hint),
    Triple("AUTOLOAD_RETURN_TO_DASHBOARD", R.string.opt_return, R.string.opt_return_hint),
    Triple("AUTOLOAD_RETURN_HOME", R.string.opt_home, null),
    Triple("KILL_DISC_PLAYER_ON_STARTUP", R.string.opt_disc, null),
    Triple("SCAN_USB_PAYLOADS", R.string.opt_usb, R.string.opt_usb_hint),
    Triple("AUTO_INSTALL_APP", R.string.opt_app, null),
    Triple("SHOW_DASHBOARD_ICONS", R.string.opt_icons, null),
    Triple("MULTI_SOURCES_ENABLED", R.string.opt_sources, null),
    Triple("PAYLOAD_API_ENABLED", R.string.opt_api, R.string.opt_api_hint),
)

@Composable
private fun Title(text: String) = Text(text, Modifier.padding(start = 4.dp, top = 24.dp, bottom = 8.dp).semantics { heading() }, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)

@Composable
private fun StepRow(index: Int, step: Step, slot: Slot?, count: Int, held: Boolean, handle: Modifier, onChange: () -> Unit, onDelayAfter: () -> Unit) {
    val m = Graph.manager
    var menu by remember { mutableStateOf(false) }
    val delay = step.delay
    Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).background(if (held) MaterialTheme.colorScheme.surfaceContainerHighest else MaterialTheme.colorScheme.surfaceContainer)
        .then(if (delay != null) Modifier.clickable(role = Role.Button, onClickLabel = stringResource(R.string.change_delay), onClick = onChange) else Modifier)
        .heightIn(min = if (LocalSettings.current.largeRows) 72.dp else 56.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(handle.size(48.dp), Alignment.Center) { Icon(Icons.Outlined.DragHandle, stringResource(R.string.drag), tint = MaterialTheme.colorScheme.onSurfaceVariant) }
        Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
            if (delay != null) Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Schedule, null, Modifier.padding(end = 8.dp).size(18.dp), tint = MaterialTheme.colorScheme.primary)
                Text(stringResource(R.string.wait_seconds, seconds(delay)))
            } else {
                Text(slot?.name ?: step.key.substringAfterLast('/').substringBefore('@'), style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (slot == null) Text(stringResource(R.string.not_installed), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                else if (slot.version.isNotEmpty()) Text(slot.version, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Box {
            IconBtn(Icons.Outlined.MoreVert, stringResource(R.string.more)) { menu = true }
            DropdownMenu(menu, { menu = false }) {
                if (delay != null) DropdownMenuItem({ Text(stringResource(R.string.change_delay)) }, { menu = false; onChange() }, leadingIcon = { Icon(Icons.Outlined.Edit, null) })
                else DropdownMenuItem({ Text(stringResource(R.string.delay_after)) }, { menu = false; onDelayAfter() }, leadingIcon = { Icon(Icons.Outlined.Schedule, null) })
                DropdownMenuItem({ Text(stringResource(R.string.move_up)) }, { menu = false; m.move(step.id, index - 1) }, enabled = index > 0, leadingIcon = { Icon(Icons.Outlined.ArrowUpward, null) })
                DropdownMenuItem({ Text(stringResource(R.string.move_down)) }, { menu = false; m.move(step.id, index + 1) }, enabled = index < count - 1, leadingIcon = { Icon(Icons.Outlined.ArrowDownward, null) })
                DropdownMenuItem({ Text(stringResource(R.string.take_out)) }, { menu = false; m.drop(step.id) }, leadingIcon = { Icon(Icons.Outlined.Close, null) })
            }
        }
    }
}

@Composable
private fun SlotRow(p: Slot, offer: Offer?, free: Boolean, listed: Boolean, onStart: () -> Unit, onList: () -> Unit, onUpdate: () -> Unit, onRemove: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.padding(bottom = 8.dp).fillMaxWidth().clip(MaterialTheme.shapes.medium).background(MaterialTheme.colorScheme.surfaceContainer).padding(start = 16.dp).padding(vertical = if (LocalSettings.current.largeRows) 16.dp else 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(p.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val sub = listOfNotNull(p.version.ifEmpty { null }, p.source ?: p.filename.takeIf { it.substringBeforeLast('.') != p.name }).joinToString("  ·  ")
            if (sub.isNotEmpty()) Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (offer != null) Text(stringResource(R.string.update_ready, offer.version), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        }
        FilledTonalButton(onStart, Modifier.padding(start = 8.dp), enabled = free) { Text(stringResource(R.string.start)) }
        Box {
            IconBtn(Icons.Outlined.MoreVert, stringResource(R.string.more)) { menu = true }
            DropdownMenu(menu, { menu = false }) {
                if (offer != null) DropdownMenuItem({ Text(stringResource(R.string.update)) }, { menu = false; onUpdate() }, enabled = free, leadingIcon = { Icon(Icons.Outlined.Download, null) })
                DropdownMenuItem({ Text(stringResource(R.string.add_step)) }, { menu = false; onList() }, enabled = !listed, leadingIcon = { Icon(Icons.Outlined.Add, null) })
                DropdownMenuItem({ Text(stringResource(R.string.remove)) }, { menu = false; onRemove() }, enabled = free, leadingIcon = { Icon(Icons.Outlined.Delete, null) })
            }
        }
    }
}

/** The old value starts selected, so typing takes its place. */
private fun all(t: String) = TextFieldValue(t, TextRange(0, t.length))
private fun only(x: TextFieldValue, max: Int, ok: (Char) -> Boolean): TextFieldValue = x.text.filter(ok).take(max).let { if (it == x.text) x else TextFieldValue(it, TextRange(x.selection.end.coerceAtMost(it.length))) }

@Composable
private fun DelayDialog(old: Long?, onDismiss: () -> Unit, onOk: (Long) -> Unit) {
    val first = old?.let { seconds(it) }.orEmpty()
    var f by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(all(first)) }
    val t = f.text
    val ms = ManagerClient.seconds(t)
    val focus = remember { FocusRequester() }
    fun done() { if (ms != null) { onDismiss(); onOk(ms) } }
    LaunchedEffect(Unit) { focus.requestFocus() }
    AlertDialog(onDismiss, { TextButton(::done, enabled = ms != null) { Text(stringResource(if (old == null) R.string.add else R.string.save)) } }, dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
        title = { Text(stringResource(if (old == null) R.string.add_delay else R.string.change_delay)) }, text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(f, { x -> f = only(x, 8) { it.isDigit() || it == ',' || it == '.' } }, Modifier.fillMaxWidth().focusRequester(focus), label = { Text(stringResource(R.string.seconds)) }, singleLine = true, isError = t.isNotEmpty() && ms == null,
                    supportingText = { if (t.isNotEmpty() && ms == null) Text(stringResource(R.string.bad_delay)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { done() }))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { listOf(1, 2, 5, 10, 15).forEach { n -> SuggestionChip({ f = TextFieldValue("$n", TextRange("$n".length)) }, { Text("$n s") }) } }
            }
        })
}

@Composable
private fun StartDelayDialog(old: Int, onDismiss: () -> Unit, onOk: (Int) -> Unit) {
    var f by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(all("$old")) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val n = f.text.toIntOrNull()?.takeIf { it in 0..3600 }
    fun done() { if (n != null) { onDismiss(); if (n != old) onOk(n) } }
    AlertDialog(onDismiss, { TextButton(::done, enabled = n != null) { Text(stringResource(R.string.save)) } }, dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
        title = { Text(stringResource(R.string.start_delay)) }, text = {
            OutlinedTextField(f, { x -> f = only(x, 4, Char::isDigit) }, Modifier.fillMaxWidth().focusRequester(focus), label = { Text(stringResource(R.string.seconds)) }, singleLine = true, isError = n == null,
                supportingText = { if (n == null) Text(stringResource(R.string.bad_start_delay)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { done() }))
        })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AddSheet(slots: List<Slot>, onDismiss: () -> Unit, onDelay: () -> Unit, onPick: (Slot) -> Unit) = ModalBottomSheet(onDismiss) {
    LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
        item { Text(stringResource(R.string.add_step), Modifier.padding(horizontal = 24.dp, vertical = 8.dp), style = MaterialTheme.typography.titleLarge) }
        items(slots, { it.key }) { p -> ListItem({ Text(p.name) }, Modifier.clickable(role = Role.Button) { onPick(p) }, supportingContent = p.version.ifEmpty { null }?.let { { Text(it) } }, leadingContent = { Icon(Icons.Outlined.RocketLaunch, null) }, colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent)) }
        item { ListItem({ Text(stringResource(R.string.delay)) }, Modifier.clickable(role = Role.Button, onClick = onDelay), leadingContent = { Icon(Icons.Outlined.Schedule, null) }, colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent)) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CatalogSheet(v: ManagerView, snack: SnackbarHostState, onDismiss: () -> Unit, onInstall: (Offer) -> Unit) = ModalBottomSheet(onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
    var q by rememberSaveable { mutableStateOf("") }
    val m = Graph.manager
    Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.catalog), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
        IconBtn(Icons.Outlined.Refresh, stringResource(R.string.refresh), enabled = !v.offersLoading) { m.offers(true) }
    }
    OutlinedTextField(q, { q = it }, Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), placeholder = { Text(stringResource(R.string.search)) }, singleLine = true, leadingIcon = { Icon(Icons.Outlined.Search, null) },
        trailingIcon = if (q.isEmpty()) null else ({ IconBtn(Icons.Outlined.Close, stringResource(R.string.clear)) { q = "" } }), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search))
    val w = v.working
    if (v.offersLoading || w != null) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 20.dp))
    if (w != null) Text(stringResource(w.what) + " " + w.name, Modifier.padding(horizontal = 24.dp, vertical = 6.dp), style = MaterialTheme.typography.bodyMedium)
    if (v.offersError) Text(stringResource(R.string.catalog_failed), Modifier.padding(horizontal = 24.dp, vertical = 8.dp), color = MaterialTheme.colorScheme.error)
    val shown = remember(v.offers, q) { v.offers.orEmpty().filter { it.name.contains(q.trim(), true) || it.about.contains(q.trim(), true) } }
    LazyColumn(Modifier.fillMaxWidth().weight(1f), contentPadding = PaddingValues(20.dp, 6.dp, 20.dp, 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        itemsIndexed(shown) { _, o ->
            val have = v.state?.slots?.find { it.id == o.id && it.sourceUrl == o.sourceUrl }
            val newer = have != null && ManagerClient.newer(have, o)
            Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).background(MaterialTheme.colorScheme.surfaceContainer).padding(16.dp, 10.dp, 10.dp, 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(o.name, style = MaterialTheme.typography.titleMedium)
                    Text(o.version, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (o.about.isNotEmpty()) Text(o.about, style = MaterialTheme.typography.bodySmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
                }
                if (have != null && !newer) Text(stringResource(R.string.is_installed), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                else FilledTonalButton({ onInstall(o) }, enabled = w == null) { Text(stringResource(if (newer) R.string.update else R.string.install)) }
            }
        }
    }
    SnackbarHost(snack) // the one behind the sheet cannot be seen
}
