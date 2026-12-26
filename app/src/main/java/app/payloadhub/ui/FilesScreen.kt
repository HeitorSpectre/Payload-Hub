package app.payloadhub.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.*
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.payloadhub.Graph
import app.payloadhub.R
import app.payloadhub.core.*
import app.payloadhub.files.*
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun FilesScreen(toPayloads: () -> Unit) {
    val m = Graph.files
    val s by m.state.collectAsStateWithLifecycle()
    val clip by m.clip.collectAsStateWithLifecycle()
    val busy by m.busy.collectAsStateWithLifecycle()
    val conflict by m.conflict.collectAsStateWithLifecycle()
    val link by Graph.link.state.collectAsStateWithLifecycle()
    var query by rememberSaveable { mutableStateOf<String?>(null) }
    var naming by rememberSaveable { mutableStateOf<String?>(null) } // "" creates a folder, anything else is renamed
    var deleting by rememberSaveable { mutableStateOf(false) }
    var addMenu by remember { mutableStateOf(false) }
    val scrolls = remember { mutableMapOf<String, LazyListState>() }
    val upload = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { if (it.isNotEmpty()) m.upload(it) }
    val packages = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { if (it.isNotEmpty()) Graph.packages.fromPhone(it) }
    val archives = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { if (it.isNotEmpty()) Graph.unpacker.fromPhone(it) }
    val folder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { if (it != null) m.uploadFolder(it) }
    val selecting = s.selected.isNotEmpty()
    fun go(path: String) { query = null; m.open(path) }

    BackHandler(s.path != "/") { go(Paths.parent(s.path)) }
    BackHandler(query != null) { query = null }
    BackHandler(selecting) { m.select(emptySet()) }

    naming?.let { old -> NameDialog(old, s.entries.mapTo(HashSet()) { it.name }, { naming = null }) { n -> if (old.isEmpty()) m.mkdir(n) else m.rename(old, n); m.select(emptySet()) } }
    if (deleting) Confirm(if (s.selected.size == 1) stringResource(R.string.delete_one, s.selected.first()) else stringResource(R.string.delete_files, s.selected.size), stringResource(R.string.delete_files_hint), stringResource(R.string.delete),
        warning = if (s.selected.any { !Paths.isSafe(Paths.join(s.path, it)) }) stringResource(R.string.delete_system) else null, onDismiss = { deleting = false }) { m.delete() }
    conflict?.let { ConflictDialog(it) { m.stopWork() } }

    val hidden = LocalSettings.current.hidden
    val shown = remember(s.entries, query, hidden) { val q = query?.trim().orEmpty(); s.entries.filter { (hidden || !it.name.startsWith('.')) && it.name.contains(q, true) } }

    Column(Modifier.fillMaxSize()) {
        if (selecting) SelectionBar(s, { m.select(shown.mapTo(HashSet()) { it.name }) }, { naming = s.selected.first() }, { deleting = true }) {
            val e = s.entries.find { it.name == s.selected.first() }
            if (e != null) { Graph.payloads.send(Graph.payloads.fromConsole(Paths.join(s.path, e.name), e.size)); m.select(emptySet()); toPayloads() }
        }
        else if (query != null) {
            val focus = remember { FocusRequester() }
            LaunchedEffect(Unit) { focus.requestFocus() }
            OutlinedTextField(query.orEmpty(), { query = it }, Modifier.fillMaxWidth().padding(12.dp, 8.dp).focusRequester(focus), placeholder = { Text(stringResource(R.string.search)) }, singleLine = true,
                leadingIcon = { Icon(Icons.Outlined.Search, null) }, trailingIcon = { IconBtn(Icons.Outlined.Close, stringResource(R.string.close)) { query = null } }, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search))
        } else Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Crumbs(s.path, Modifier.weight(1f), ::go)
            Shortcuts(::go)
            IconBtn(Icons.Outlined.Search, stringResource(R.string.search)) { query = "" }
            SortMenu(s)
        }
        Box(Modifier.weight(1f)) {
            PullToRefreshBox(s.loading && s.entries.isEmpty(), { m.refresh() }, Modifier.fillMaxSize()) {
                when {
                    link.status == Status.OFFLINE && s.entries.isEmpty() || s.error == FilesModel.NETWORK && s.entries.isEmpty() ->
                        Empty(Icons.Outlined.LinkOff, stringResource(R.string.offline), offlineHint(), stringResource(R.string.retry)) { Graph.link.retry(); m.refresh() }
                    s.error == FilesModel.MISSING -> Empty(Icons.Outlined.FolderOff, stringResource(R.string.folder_missing), s.path)
                    s.error != null && s.entries.isEmpty() -> Empty(Icons.Outlined.ErrorOutline, stringResource(R.string.console_said, s.error!!), s.path, stringResource(R.string.retry)) { m.refresh() }
                    shown.isEmpty() && !s.loading -> Empty(Icons.Outlined.FolderOpen, stringResource(if (query.isNullOrBlank()) R.string.empty_folder else R.string.nothing_found))
                    else -> LazyColumn(Modifier.fillMaxSize(), scrolls.getOrPut(s.path) { LazyListState() }, contentPadding = PaddingValues(bottom = 96.dp)) {
                        items(shown, { it.name }) { e ->
                            FileRow(e, e.name in s.selected, Modifier.combinedClickable(onLongClick = { m.toggle(e.name) }) {
                                if (selecting) m.toggle(e.name) else if (e.isDir) go(Paths.join(s.path, e.name)) else m.toggle(e.name)
                            })
                        }
                    }
                }
            }
            if (!selecting && busy == null && link.status == Status.ONLINE) Box(Modifier.align(Alignment.BottomEnd).padding(20.dp)) {
                FloatingActionButton({ addMenu = true }, containerColor = MaterialTheme.colorScheme.primary) { Icon(Icons.Outlined.Add, stringResource(R.string.upload_files)) }
                DropdownMenu(addMenu, { addMenu = false }) {
                    DropdownMenuItem({ Text(stringResource(R.string.upload_files)) }, { addMenu = false; upload.launch(arrayOf("*/*")) }, leadingIcon = { Icon(Icons.Outlined.UploadFile, null) })
                    DropdownMenuItem({ Text(stringResource(R.string.upload_folder)) }, { addMenu = false; folder.launch(null) }, leadingIcon = { Icon(Icons.Outlined.DriveFolderUpload, null) })
                    DropdownMenuItem({ Text(stringResource(R.string.install_pkg)) }, { addMenu = false; packages.launch(arrayOf("*/*")) }, leadingIcon = { Icon(Icons.Outlined.InstallDesktop, null) })
                    DropdownMenuItem({ Text(stringResource(R.string.unpack)) }, { addMenu = false; archives.launch(arrayOf("*/*")) }, leadingIcon = { Icon(Icons.Outlined.FolderZip, null) })
                    DropdownMenuItem({ Text(stringResource(R.string.new_folder)) }, { addMenu = false; naming = "" }, leadingIcon = { Icon(Icons.Outlined.CreateNewFolder, null) })
                }
            }
        }
        busy?.let { b ->
            Strip(if (b.count > 0 && b.what != R.string.working) stringResource(if (b.what == R.string.preparing) R.string.preparing_n else b.what, b.count) else stringResource(R.string.working)) { TextButton({ m.stopWork() }) { Text(stringResource(R.string.stop)) } }
        } ?: clip?.takeIf { it.consoleId == Graph.link.console?.id && !selecting }?.let { c ->
            Strip(stringResource(if (c.cut) R.string.clip_cut else R.string.clip_copy, c.entries.size)) {
                IconBtn(Icons.Outlined.Close, stringResource(R.string.cancel)) { m.clip.value = null }
                Button({ m.paste() }, Modifier.padding(start = 4.dp), enabled = link.status == Status.ONLINE) { Text(stringResource(R.string.paste)) }
            }
        }
    }
}

@Composable
private fun Strip(text: String, actions: @Composable RowScope.() -> Unit) = Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(start = 20.dp, end = 12.dp).heightIn(min = 60.dp), verticalAlignment = Alignment.CenterVertically) {
    Text(text, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
    actions()
}

@Composable
private fun Crumbs(path: String, modifier: Modifier, go: (String) -> Unit) {
    val scroll = rememberScrollState()
    val still = LocalSettings.current.reduceMotion
    LaunchedEffect(path, scroll.maxValue) { if (still) scroll.scrollTo(scroll.maxValue) else scroll.animateScrollTo(scroll.maxValue) }
    val parts = path.split('/').filter { it.isNotEmpty() }
    val root = stringResource(R.string.root_folder)
    Row(modifier.horizontalScroll(scroll).padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        (0..parts.size).forEach { i ->
            val here = i == parts.size
            if (i > 0) Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.outline)
            val back = if (here) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh
            val ink = if (here) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.primary
            // the touch area is taller than the button drawn inside it
            Box(Modifier.heightIn(min = 48.dp).clip(MaterialTheme.shapes.small).clickable(!here, role = Role.Button) { go("/" + parts.take(i).joinToString("/")) }, contentAlignment = Alignment.Center) {
                Row(Modifier.heightIn(min = 36.dp).clip(MaterialTheme.shapes.small).background(back).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (i == 0) Icon(Icons.Outlined.Home, root, Modifier.size(20.dp), tint = ink)
                    else Text(parts[i - 1], style = Mono, color = ink, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun Shortcuts(go: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconBtn(Icons.Outlined.BookmarkBorder, stringResource(R.string.shortcuts)) { open = true }
        DropdownMenu(open, { open = false }) { listOf("/", "/data", "/user/data", "/user/app", "/user/av_contents", "/mnt/usb0", "/mnt/usb1", "/mnt/ext1").forEach { p -> DropdownMenuItem({ Text(p, style = Mono) }, { open = false; go(p) }) } }
    }
}

@Composable
private fun SortMenu(s: FilesState) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconBtn(Icons.AutoMirrored.Outlined.Sort, stringResource(R.string.sort)) { open = true }
        DropdownMenu(open, { open = false }) {
            listOf(Sort.NAME to R.string.sort_name, Sort.DATE to R.string.sort_date, Sort.SIZE to R.string.sort_size).forEach { (k, t) ->
                DropdownMenuItem({ Text(stringResource(t)) }, { open = false; Graph.files.sort(k) }, trailingIcon = { if (s.sort == k) Icon(if (s.descending) Icons.Outlined.ArrowDownward else Icons.Outlined.ArrowUpward, null) })
            }
        }
    }
}

@Composable
private fun SelectionBar(s: FilesState, all: () -> Unit, rename: () -> Unit, delete: () -> Unit, send: () -> Unit) {
    val m = Graph.files
    var menu by remember { mutableStateOf(false) }
    val one = s.selected.singleOrNull()?.let { n -> s.entries.find { it.name == n } }
    Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.primaryContainer).heightIn(min = 56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconBtn(Icons.Outlined.Close, stringResource(R.string.clear)) { m.select(emptySet()) }
        Text("${s.selected.size}", Modifier.weight(1f).padding(start = 4.dp), style = MaterialTheme.typography.titleMedium)
        IconBtn(Icons.Outlined.ContentCopy, stringResource(R.string.copy)) { m.toClipboard(false) }
        IconBtn(Icons.Outlined.ContentCut, stringResource(R.string.cut)) { m.toClipboard(true) }
        IconBtn(Icons.Outlined.Download, stringResource(R.string.download)) { m.download() }
        IconBtn(Icons.Outlined.Delete, stringResource(R.string.delete), onClick = delete)
        Box {
            IconBtn(Icons.Outlined.MoreVert, stringResource(R.string.more)) { menu = true }
            DropdownMenu(menu, { menu = false }) {
                if (one != null) DropdownMenuItem({ Text(stringResource(R.string.rename)) }, { menu = false; rename() }, leadingIcon = { Icon(Icons.Outlined.DriveFileRenameOutline, null) })
                if (one != null && !one.isDir && one.name.substringAfterLast('.').lowercase() in setOf("elf", "bin")) DropdownMenuItem({ Text(stringResource(R.string.send_payload)) }, { menu = false; send() }, leadingIcon = { Icon(Icons.Outlined.RocketLaunch, null) })
                val chosen = s.entries.filter { it.name in s.selected }
                if (chosen.isNotEmpty() && chosen.all { !it.isDir && it.name.endsWith(".pkg", true) }) DropdownMenuItem({ Text(stringResource(R.string.install_pkg)) }, { menu = false; Graph.packages.fromConsole(s.path, chosen); m.select(emptySet()) }, leadingIcon = { Icon(Icons.Outlined.InstallDesktop, null) })
                if (chosen.any { !it.isDir && Archives.isArchive(it.name) } && chosen.all { !it.isDir && (Archives.isArchive(it.name) || it.name.endsWith(".pkg", true)) }) DropdownMenuItem({ Text(stringResource(R.string.unpack)) }, { menu = false; Graph.unpacker.fromConsole(s.path, chosen, s.entries); m.select(emptySet()) }, leadingIcon = { Icon(Icons.Outlined.FolderZip, null) })
                DropdownMenuItem({ Text(stringResource(R.string.select_all)) }, { menu = false; all() }, leadingIcon = { Icon(Icons.Outlined.SelectAll, null) })
            }
        }
    }
}

@Composable
private fun FileRow(e: Entry, selected: Boolean, modifier: Modifier) = Row(
    Modifier.fillMaxWidth().background(if (selected) MaterialTheme.colorScheme.primaryContainer else androidx.compose.ui.graphics.Color.Transparent).then(modifier).padding(horizontal = 20.dp, vertical = if (LocalSettings.current.largeRows) 20.dp else 10.dp).heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically,
) {
    val icon = if (selected) Icons.Outlined.CheckCircle else if (e.isDir) Icons.Outlined.Folder else when (e.name.substringAfterLast('.', "").lowercase()) {
        "elf", "bin" -> Icons.Outlined.RocketLaunch
        "pkg", "ffpkg", "exfat", "ffpfs" -> Icons.Outlined.Inventory2
        "png", "jpg", "jpeg", "jxr", "dds" -> Icons.Outlined.Image
        "webm", "mp4" -> Icons.Outlined.Movie
        "zip", "rar", "7z" -> Icons.Outlined.FolderZip
        else -> Icons.AutoMirrored.Outlined.InsertDriveFile
    }
    Icon(icon, null, tint = if (e.isDir || selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
    Column(Modifier.weight(1f).padding(start = 16.dp)) {
        Text(e.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
        val date = if (e.modified > 0) remember(e.modified) { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(e.modified)) } else null
        Text(listOfNotNull(if (e.isDir) null else size(e.size), date).joinToString("  ·  "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun NameDialog(old: String, taken: Set<String>, onDismiss: () -> Unit, onOk: (String) -> Unit) {
    // the extension stays out of the selection, so typing replaces only the name
    var v by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue(old, TextRange(0, old.lastIndexOf('.').takeIf { it > 0 } ?: old.length))) }
    val name = v.text.trim()
    val error = when { name.isEmpty() -> null; !Paths.validName(name) -> R.string.bad_name; name != old && name in taken -> R.string.name_taken; else -> null }
    val ok = name.isNotEmpty() && error == null && name != old
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    fun done() { if (ok) { onDismiss(); onOk(name) } }
    AlertDialog(onDismiss, { TextButton(::done, enabled = ok) { Text(stringResource(R.string.save)) } }, dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
        title = { Text(stringResource(if (old.isEmpty()) R.string.new_folder else R.string.rename)) },
        text = {
            OutlinedTextField(v, { v = it }, Modifier.fillMaxWidth().focusRequester(focus), label = { Text(stringResource(R.string.name)) }, isError = error != null, supportingText = error?.let { { Text(stringResource(it)) } }, singleLine = true,
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { done() }))
        })
}

@Composable
private fun ConflictDialog(c: Conflict, onStop: () -> Unit) {
    var every by remember(c) { mutableStateOf(false) }
    fun say(a: Answer) { c.answer.complete(a to every) }
    AlertDialog(onStop, title = { Text(stringResource(R.string.conflict, c.name)) }, text = {
        Column {
            Text(stringResource(R.string.conflict_hint))
            if (c.more) Row(Modifier.fillMaxWidth().padding(top = 8.dp).clickable(role = Role.Checkbox) { every = !every }, verticalAlignment = Alignment.CenterVertically) { Checkbox(every, null, Modifier.padding(12.dp)); Text(stringResource(R.string.apply_all)) }
        }
    }, confirmButton = {
        FlowRow(horizontalArrangement = Arrangement.End) {
            TextButton({ say(Answer.SKIP) }) { Text(stringResource(R.string.skip)) }
            TextButton({ say(Answer.KEEP_BOTH) }) { Text(stringResource(R.string.keep_both)) }
            TextButton({ say(Answer.REPLACE) }) { Text(stringResource(R.string.replace)) }
        }
    })
}
