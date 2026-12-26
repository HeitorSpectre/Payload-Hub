package app.payloadhub.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.payloadhub.Graph
import app.payloadhub.R
import app.payloadhub.core.*
import app.payloadhub.games.LibraryState

private enum class Pick(val label: Int, val rival: Int, val fits: (Title, LibraryState) -> Boolean) {
    DISC(R.string.disc, 0, { t, _ -> t.disc }), DIGITAL(R.string.digital, 0, { t, _ -> !t.disc }),
    PS4(R.string.ps4, 1, { t, _ -> !t.ps5 }), PS5(R.string.ps5, 1, { t, _ -> t.ps5 }),
    UPDATE(R.string.update_available, 2, { t, s -> s.missing(t) != null })
}

/** Every game installed on the console. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GamesScreen() {
    val m = Graph.library
    val s by m.state.collectAsStateWithLifecycle()
    val link by Graph.link.state.collectAsStateWithLifecycle()
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    var picks by rememberSaveable { mutableStateOf(emptyList<Pick>()) }
    var words by rememberSaveable { mutableStateOf("") }
    val list = rememberLazyListState()
    LaunchedEffect(link.status, link.console) { m.enter(link.status == Status.ONLINE) }
    BackHandler(open != null) { open = null }
    s.titles.find { it.id == open }?.let { GamePage(it, s) { open = null }; return }

    val shown = remember(s, picks, words) { s.titles.filter { t -> picks.all { it.fits(t, s) } && words.trim().let { w -> t.name.contains(w, true) || t.id.contains(w, true) } } }
    Column(Modifier.fillMaxSize()) {
        if (s.titles.isNotEmpty()) {
            OutlinedTextField(words, { words = it }, Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 12.dp), placeholder = { Text(stringResource(R.string.search)) }, singleLine = true,
                leadingIcon = { Icon(Icons.Outlined.Search, null) }, trailingIcon = if (words.isEmpty()) null else ({ IconBtn(Icons.Outlined.Close, stringResource(R.string.clear)) { words = "" } }))
            LazyRow(Modifier.fillMaxWidth().heightIn(min = 56.dp), contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                items(Pick.entries) { p -> FilterChip(p in picks, { picks = if (p in picks) picks - p else picks.filter { it.rival != p.rival } + p }, { Text(stringResource(p.label)) }) }
            }
        }
        PullToRefreshBox(s.loading, m::refresh, Modifier.weight(1f)) {
            when {
                s.titles.isEmpty() && (s.error || link.status == Status.OFFLINE) -> Empty(Icons.Outlined.LinkOff, stringResource(R.string.games_failed), if (link.status == Status.ONLINE) null else offlineHint(), stringResource(R.string.retry)) { Graph.link.retry(); m.refresh() }
                s.titles.isEmpty() && s.loaded && !s.loading -> Empty(Icons.Outlined.SportsEsports, stringResource(R.string.no_games))
                else -> LazyColumn(Modifier.fillMaxSize(), list, contentPadding = PaddingValues(bottom = 24.dp)) {
                    if (s.titles.isNotEmpty()) item("check") {
                        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.games_count, shown.size), Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                            CheckButton(s)
                        }
                    }
                    items(shown, { it.id }) { t -> GameRow(t, s) { open = t.id } }
                    if (s.titles.isNotEmpty() && shown.isEmpty()) item("none") { Text(stringResource(R.string.no_match), Modifier.fillMaxWidth().padding(40.dp), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
            }
        }
    }
}

/** Says once what leaves the phone, before anything does. */
@Composable
private fun CheckButton(s: LibraryState) {
    var ask by rememberSaveable { mutableStateOf(false) }
    if (ask) AlertDialog({ ask = false }, { TextButton({ ask = false; Graph.prefs.set { it.copy(askedSony = true) }; Graph.library.check() }) { Text(stringResource(R.string.look_for_updates)) } },
        dismissButton = { TextButton({ ask = false }) { Text(stringResource(R.string.cancel)) } }, title = { Text(stringResource(R.string.look_for_updates)) }, text = { Text(stringResource(R.string.look_for_updates_hint)) })
    TextButton({ if (Graph.prefs.now.askedSony) Graph.library.check() else ask = true }, enabled = !s.checking) {
        if (s.checking) CircularProgressIndicator(Modifier.padding(end = 8.dp).size(16.dp), strokeWidth = 2.dp)
        Text(stringResource(if (s.checking) R.string.looking_for_updates else R.string.look_for_updates))
    }
}

@Composable
private fun GameCover(t: Title, modifier: Modifier) {
    val link by Graph.link.state.collectAsStateWithLifecycle()
    val image by produceState(Graph.library.cached(t), t.id, t.icon, link.status) { if (value == null) value = Graph.library.cover(t) }
    Box(modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh), contentAlignment = Alignment.Center) {
        image?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) } ?: Icon(Icons.Outlined.SportsEsports, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun kind(t: Title) = stringResource(if (t.ps5) R.string.ps5 else R.string.ps4) + "  ·  " + stringResource(if (t.disc) R.string.disc else R.string.digital)

@Composable
private fun GameRow(t: Title, s: LibraryState, onClick: () -> Unit) = Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
    GameCover(t, Modifier.size(76.dp).clip(MaterialTheme.shapes.small))
    Column(Modifier.weight(1f).padding(start = 14.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        val soft = MaterialTheme.colorScheme.onSurfaceVariant
        Text(t.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        // two editions of a game often share the name
        Text(kind(t) + if (s.titles.count { it.name.equals(t.name, true) } > 1) "  ·  " + t.id else "", style = MaterialTheme.typography.bodySmall, color = soft)
        Text(listOfNotNull(Titles.show(t.version).ifEmpty { null }, size(t.size)).joinToString("  ·  "), style = MaterialTheme.typography.bodySmall, color = soft)
        s.missing(t)?.let { Text(stringResource(R.string.update_to, Titles.show(it.version)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GamePage(t: Title, s: LibraryState, onBack: () -> Unit) {
    val m = Graph.library
    val link by Graph.link.state.collectAsStateWithLifecycle()
    val removing by m.removing.collectAsStateWithLifecycle()
    var saving by rememberSaveable { mutableStateOf(false) }
    var asked by remember { mutableStateOf<Pair<Boolean, Extra?>?>(null) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { if (it.isNotEmpty()) Graph.packages.fromPhone(it) }
    val online = link.status == Status.ONLINE
    val soft = MaterialTheme.colorScheme.onSurfaceVariant
    asked?.let { (_, e) ->
        Confirm(stringResource(if (e == null) R.string.delete_update else R.string.delete_extra), if (e == null) t.name + "  ·  " + Titles.show(t.version) else e.name, stringResource(R.string.delete),
            warning = stringResource(if (e == null) R.string.delete_update_hint else R.string.delete_extra_hint), onDismiss = { asked = null }) { m.remove(t, e) }
    }
    if (saving) SaveDialog({ saving = false }) { m.saveUpdate(t, it) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 32.dp)) {
        Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 20.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconBtn(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(R.string.back), onClick = onBack)
            Text(t.id, style = Mono, color = soft)
        }
        Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                GameCover(t, Modifier.size(184.dp).clip(MaterialTheme.shapes.medium))
                Column(Modifier.widthIn(min = 120.dp).weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(t.name, style = MaterialTheme.typography.titleLarge)
                    Text(kind(t), color = soft)
                    if (t.disc) Text(stringResource(if (t.inserted) R.string.disc_in else R.string.disc_out), color = soft)
                    Text(size(t.size), color = soft)
                }
            }
            Part(R.string.game_update) {
                Text(stringResource(R.string.installed_version, Titles.show(t.version).ifEmpty { "–" }), style = MaterialTheme.typography.titleMedium)
                val new = s.missing(t); val check = s.checks[t.id]
                when {
                    new != null -> {
                        Text(listOfNotNull(stringResource(R.string.update_to, Titles.show(new.version)), new.size.takeIf { it > 0 }?.let { size(it) }).joinToString("  ·  "), color = MaterialTheme.colorScheme.primary)
                        // only the software of PS5 games can be compared with the console's
                        if (t.ps5 && new.system > 0 && t.system > 0) Text(stringResource(if (new.system > t.system) R.string.needs_system_newer else R.string.needs_system, Titles.system(new.system), Titles.system(t.system)), color = if (new.system > t.system) MaterialTheme.colorScheme.error else soft, style = MaterialTheme.typography.bodyMedium)
                    }
                    check?.newest != null -> Text(stringResource(R.string.up_to_date), color = soft)
                    check?.failed == true -> Text(stringResource(R.string.check_failed), color = soft)
                    check != null -> Text(stringResource(R.string.no_update_exists), color = soft)
                    else -> Text(stringResource(R.string.not_checked), color = soft)
                }
                if (t.patch.isEmpty()) Text(stringResource(R.string.no_separate_update), color = soft, style = MaterialTheme.typography.bodyMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    OutlinedButton({ pick.launch(arrayOf("*/*")) }, enabled = online) { Text(stringResource(R.string.install_pkg)) }
                    if (t.patch.isNotEmpty()) {
                        OutlinedButton({ saving = true }, enabled = online) { Text(stringResource(R.string.save_copy)) }
                        OutlinedButton({ asked = true to null }, enabled = online && removing == null, colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)) { Text(stringResource(R.string.delete_update)) }
                    }
                }
                if (removing == t.id to null) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            Part(R.string.pkg_extra) {
                if (t.extras.isEmpty()) Text(stringResource(R.string.no_extras), color = soft)
                t.extras.forEach { e ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(e.name)
                            Text(listOfNotNull(Titles.show(e.version).ifEmpty { null }, e.size.takeIf { it > 0 }?.let { size(it) }).joinToString("  ·  "), style = MaterialTheme.typography.bodySmall, color = soft)
                        }
                        if (removing == t.id to e.dir) CircularProgressIndicator(Modifier.padding(12.dp).size(20.dp), strokeWidth = 2.dp)
                        else IconBtn(Icons.Outlined.Delete, stringResource(R.string.delete_extra) + ": " + e.name, enabled = online && removing == null) { asked = false to e }
                    }
                }
            }
        }
    }
}

@Composable
private fun Part(title: Int, content: @Composable ColumnScope.() -> Unit) = Column(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).background(MaterialTheme.colorScheme.surfaceContainer).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Text(stringResource(title), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    content()
}

@Composable
private fun SaveDialog(onDismiss: () -> Unit, save: (String?) -> Unit) {
    val drives by produceState<List<String>?>(null) { value = Graph.library.drives() }
    AlertDialog(onDismiss, { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } }, title = { Text(stringResource(R.string.save_copy)) }, text = {
        Column {
            Text(stringResource(R.string.save_copy_hint), Modifier.padding(bottom = 8.dp))
            @Composable fun place(label: String, path: String?) = TextButton({ onDismiss(); save(path) }, Modifier.fillMaxWidth()) { Text(label, Modifier.fillMaxWidth()) }
            place(stringResource(R.string.copy_to_phone), null)
            drives?.forEach { place(stringResource(R.string.on_drive, Paths.name(it).uppercase()), it) }
            if (drives == null) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
        }
    })
}
