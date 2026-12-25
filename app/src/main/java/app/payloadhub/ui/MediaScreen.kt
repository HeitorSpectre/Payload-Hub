package app.payloadhub.ui

import android.content.Intent
import android.os.Environment
import android.view.ViewGroup
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.MediaItem as Media3Item
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.PlayerView
import app.payloadhub.Graph
import app.payloadhub.R
import app.payloadhub.core.Status
import app.payloadhub.media.*
import app.payloadhub.transfer.Kind
import app.payloadhub.transfer.Transfer
import java.io.File
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun saveToPhone(items: List<MediaItem>) {
    val c = Graph.link.console ?: return
    val e = Graph.transfers
    e.add(items.map { m ->
        val ext = if (m.needsConversion) "jpg" else m.best.substringAfterLast('.')
        Transfer(e.newId(), c.id, Kind.DOWNLOAD, "${m.name}.$ext", m.best, (if (m.video) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES) + "/Payload Hub", m.bestSize, convert = m.needsConversion)
    })
}

@Composable
private fun gameName(id: String, games: Map<String, Game>) = if (id.startsWith("NPXS")) stringResource(R.string.home_screen) else games[id]?.name ?: id

/** Fetches the captures, showing how far it is, and opens the phone's share sheet. */
@Composable
private fun Sharing(items: List<MediaItem>, snack: SnackbarHostState, onDone: () -> Unit) {
    val ctx = LocalContext.current
    val total = items.sumOf { it.bestSize }.coerceAtLeast(1)
    var got by remember { mutableLongStateOf(0) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(items) {
        val dir = File(ctx.cacheDir, "share").apply { withContext(Dispatchers.IO) { deleteRecursively(); mkdirs() } }
        var before = 0L
        val files = items.map { m ->
            val f = Graph.gallery.local(m) { got = before + it }
            before += m.bestSize
            withContext(Dispatchers.IO) {
                if (f == null) null
                else if (m.needsConversion) Jxr.bitmap(f.readBytes())?.let { b -> File(dir, m.name + ".jpg").also { o -> o.outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.JPEG, 95, it) } } }
                else File(dir, m.name + "." + m.best.substringAfterLast('.')).also { f.copyTo(it, true) }
            }
        }
        onDone()
        if (files.any { it == null }) { Graph.scope.launch { snack.showSnackbar(ctx.getString(R.string.share_failed)) }; return@LaunchedEffect }
        val uris = ArrayList(files.map { FileProvider.getUriForFile(ctx, ctx.packageName + ".share", it!!) })
        val type = if (items.all { it.video }) "video/*" else if (items.none { it.video }) "image/*" else "*/*"
        val i = (if (uris.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0]) else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris))
            .setType(type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        i.clipData = android.content.ClipData.newRawUri(null, uris[0]).apply { uris.drop(1).forEach { addItem(android.content.ClipData.Item(it)) } }
        ctx.startActivity(Intent.createChooser(i, null))
    }
    AlertDialog({}, { TextButton(onDone) { Text(stringResource(R.string.cancel)) } }, title = { Text(stringResource(R.string.getting, (got * 100 / total).toInt().coerceIn(0, 100))) },
        text = { LinearProgressIndicator({ (got.toFloat() / total).coerceIn(0f, 1f) }, Modifier.fillMaxWidth()) })
}

@kotlin.OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun MediaScreen(snack: SnackbarHostState, open: (String) -> Unit) {
    val g = Graph.gallery
    val s by g.state.collectAsStateWithLifecycle()
    val games by g.games.collectAsStateWithLifecycle()
    val link by Graph.link.state.collectAsStateWithLifecycle()
    var kind by rememberSaveable { mutableIntStateOf(0) }
    // null: the covers; empty: captures of every game; otherwise one game
    var game by rememberSaveable { mutableStateOf<String?>(null) }
    var picked by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var sharing by remember { mutableStateOf<List<MediaItem>?>(null) }
    var deleting by remember { mutableStateOf<List<MediaItem>?>(null) }
    val shelf = rememberLazyGridState()
    val grid = key(game) { rememberLazyGridState() }
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    LaunchedEffect(link.status) { if (link.status == Status.ONLINE) g.refresh() }
    val byKind = remember(s.items, kind) { if (kind == 0) s.items else s.items.filter { it.video == (kind == 2) } }
    val shown = remember(byKind, game) { if (game.isNullOrEmpty()) byKind else byKind.filter { it.title == game } }
    val chosen = shown.filter { it.path in picked }
    BackHandler(game != null) { if (chosen.isNotEmpty()) picked = emptyList() else game = null }
    sharing?.let { Sharing(it, snack) { sharing = null } }
    deleting?.let { d -> DeleteMedia(d, snack, { deleting = null }) { picked = emptyList() } }

    Column(Modifier.fillMaxSize()) {
        if (chosen.isNotEmpty()) Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.primaryContainer).heightIn(min = 56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconBtn(Icons.Outlined.Close, stringResource(R.string.clear)) { picked = emptyList() }
            Text(stringResource(R.string.selected, chosen.size), Modifier.weight(1f).padding(start = 4.dp), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            IconBtn(Icons.Outlined.SelectAll, stringResource(R.string.select_all)) { picked = shown.map { it.path } }
            IconBtn(Icons.Outlined.Download, stringResource(R.string.download)) { saveToPhone(chosen); val n = chosen.size; picked = emptyList(); scope.launch { snack.showSnackbar(ctx.getString(R.string.added_to_queue, n)) } }
            IconBtn(Icons.Outlined.Share, stringResource(R.string.share)) { sharing = chosen }
            IconBtn(Icons.Outlined.Delete, stringResource(R.string.delete)) { deleting = chosen }
        } else if (game != null) GameHeader(game!!, s.items, games) { game = null }
        if (game != null) LazyRow(Modifier.fillMaxWidth().heightIn(min = 56.dp), contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            items(listOf(R.string.all, R.string.photos, R.string.videos).withIndex().toList()) { (i, t) -> FilterChip(kind == i, { kind = i }, { Text(stringResource(t)) }) }
        }
        PullToRefreshBox(s.loading, { g.refresh() }, Modifier.weight(1f)) {
            when {
                shown.isEmpty() && (s.error || link.status == Status.OFFLINE) -> Empty(Icons.Outlined.LinkOff, stringResource(R.string.media_failed), stringResource(R.string.offline_hint), stringResource(R.string.retry)) { Graph.link.retry(); g.refresh() }
                shown.isEmpty() && s.loaded && !s.loading -> Empty(Icons.Outlined.PhotoLibrary, stringResource(R.string.no_media), stringResource(R.string.no_media_hint))
                game == null -> Shelf(s.items, games, shelf) { kind = 0; picked = emptyList(); game = it }
                else -> {
                    val days = remember(shown) { val f = DateFormat.getDateInstance(DateFormat.LONG); shown.groupBy { if (it.time > 0) f.format(Date(it.time)) else "" } }
                    LazyVerticalGrid(GridCells.Adaptive(listOf(108, 156, 260)[LocalSettings.current.thumbs.coerceIn(0, 2)].dp), Modifier.fillMaxSize(), grid, contentPadding = PaddingValues(12.dp, 0.dp, 12.dp, 24.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        days.forEach { (day, list) ->
                            item(day, { GridItemSpan(maxLineSpan) }, "day") { Text(day, Modifier.padding(8.dp, 14.dp, 8.dp, 4.dp), style = MaterialTheme.typography.titleMedium) }
                            items(list, { it.path }, contentType = { "item" }) { m ->
                                val on = m.path in picked
                                Thumb(m, on, gameName(m.title, games), Modifier.combinedClickable(onLongClick = { picked = if (on) picked - m.path else picked + m.path }) {
                                    if (chosen.isNotEmpty()) picked = if (on) picked - m.path else picked + m.path else { viewList = shown; open(m.path) }
                                })
                            }
                        }
                    }
                }
            }
        }
    }
}

/** The captures in the order they were on screen, so the viewer swipes through the same list. */
private var viewList: List<MediaItem> = emptyList()

@Composable
private fun DeleteMedia(items: List<MediaItem>, snack: SnackbarHostState, onDismiss: () -> Unit, onDeleted: () -> Unit) {
    val ctx = LocalContext.current
    Confirm(if (items.size == 1) stringResource(R.string.delete_media_one) else stringResource(R.string.delete_media, items.size), stringResource(R.string.delete_media_hint), stringResource(R.string.delete), onDismiss = onDismiss) {
        Graph.scope.launch { val n = Graph.gallery.delete(items) {}; onDeleted(); if (n > 0) snack.showSnackbar(ctx.getString(R.string.deleted_some, n)) }
    }
}

/** One cover per game, the one played most recently first. */
@Composable
private fun Shelf(items: List<MediaItem>, games: Map<String, Game>, state: LazyGridState, open: (String) -> Unit) {
    val groups = remember(items) { items.groupBy { it.title }.entries.sortedByDescending { e -> e.value.maxOf { it.time } } }
    LazyVerticalGrid(GridCells.Adaptive(listOf(108, 156, 260)[LocalSettings.current.thumbs.coerceIn(0, 2)].dp), Modifier.fillMaxSize(), state, contentPadding = PaddingValues(16.dp, 16.dp, 16.dp, 24.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
        items(groups, { it.key }) { (id, list) -> GameCard(gameName(id, games), list, { open(id) }) { Cover(id, list, games, Modifier.fillMaxSize()) } }
        if (groups.size > 1) item("all") {
            GameCard(stringResource(R.string.all_captures), items, { open("") }) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    items.take(4).chunked(2).forEach { two -> Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(2.dp)) { two.forEach { Still(it, Modifier.weight(1f).fillMaxHeight()) } } }
                }
            }
        }
    }
}

@Composable
private fun GameCard(name: String, list: List<MediaItem>, onClick: () -> Unit, cover: @Composable () -> Unit) {
    Column(Modifier.clip(MaterialTheme.shapes.medium).clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = onClick).padding(bottom = 6.dp)) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(MaterialTheme.shapes.medium).background(MaterialTheme.colorScheme.surfaceContainerHigh)) { cover() }
        Text(name, Modifier.padding(start = 4.dp, end = 4.dp, top = 8.dp), style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Counts(list, Modifier.padding(start = 4.dp, top = 4.dp))
    }
}

@Composable
private fun Counts(list: List<MediaItem>, modifier: Modifier = Modifier) {
    val videos = remember(list) { list.count { it.video } }
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        listOf(Triple(list.size - videos, Icons.Outlined.Image, R.string.photos), Triple(videos, Icons.Outlined.Movie, R.string.videos)).filter { it.first > 0 }.forEach { (n, icon, label) ->
            Icon(icon, stringResource(label), Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("$n", Modifier.padding(end = 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** The game's own cover, or its latest capture when the console has none. */
@Composable
private fun Cover(id: String, list: List<MediaItem>, games: Map<String, Game>, modifier: Modifier) {
    val path = games[id]?.icon
    val icon by produceState<android.graphics.Bitmap?>(null, path) { value = path?.let { Graph.gallery.icon(it) } }
    val b = icon
    if (b != null) Image(b.asImageBitmap(), null, modifier, contentScale = ContentScale.Crop) else if (id in games && path == null) list.firstOrNull()?.let { Still(it, modifier) }
}

@Composable
private fun Still(m: MediaItem, modifier: Modifier) {
    val link by Graph.link.state.collectAsStateWithLifecycle()
    val image by produceState(Graph.gallery.cached(m), m.path, link.status) { if (value == null) value = Graph.gallery.thumb(m) }
    Box(modifier) { image?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) } }
}

@Composable
private fun GameHeader(game: String, items: List<MediaItem>, games: Map<String, Game>, onBack: () -> Unit) {
    val list = remember(items, game) { if (game.isEmpty()) items else items.filter { it.title == game } }
    Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 20.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        IconBtn(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(R.string.back), onClick = onBack)
        if (game.isNotEmpty()) Box(Modifier.padding(end = 12.dp).size(48.dp).clip(MaterialTheme.shapes.small).background(MaterialTheme.colorScheme.surfaceContainerHigh)) { Cover(game, list, games, Modifier.fillMaxSize()) }
        Column(Modifier.weight(1f)) {
            Text(if (game.isEmpty()) stringResource(R.string.all_captures) else gameName(game, games), style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Counts(list)
        }
    }
}

@Composable
private fun Thumb(m: MediaItem, selected: Boolean, game: String, modifier: Modifier) {
    var tries by remember(m.path) { mutableIntStateOf(0) }
    val link by Graph.link.state.collectAsStateWithLifecycle()
    val image by produceState(Graph.gallery.cached(m), m.path, link.status) { if (value == null) value = Graph.gallery.thumb(m).also { if (it == null) tries++ } }
    val label = game + ", " + DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(m.time))
    Box(Modifier.aspectRatio(16 / 9f).clip(MaterialTheme.shapes.small).background(MaterialTheme.colorScheme.surfaceContainerHigh).then(modifier)) {
        image?.let { Image(it.asImageBitmap(), label, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
        if (image == null && tries > 0) Icon(if (m.video) Icons.Outlined.Movie else Icons.Outlined.Image, label, Modifier.align(Alignment.Center), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        if (m.video) Icon(Icons.Rounded.PlayArrow, stringResource(R.string.videos), Modifier.align(Alignment.BottomStart).padding(6.dp).clip(MaterialTheme.shapes.extraSmall).background(Color.Black.copy(alpha = .6f)).size(24.dp), tint = Color.White)
        if (selected) Box(Modifier.fillMaxSize().background(Hue.Blue.copy(alpha = .35f))) { Icon(Icons.Rounded.CheckCircle, null, Modifier.align(Alignment.TopEnd).padding(6.dp), tint = Color.White) }
    }
}

@Composable
fun Viewer(start: String, snack: SnackbarHostState, onClose: () -> Unit) {
    val s by Graph.gallery.state.collectAsStateWithLifecycle()
    val games by Graph.gallery.games.collectAsStateWithLifecycle()
    val alive = remember(s.items) { s.items.mapTo(HashSet()) { it.path } }
    val list = remember(alive) { viewList.ifEmpty { s.items }.filter { it.path in alive } }
    BackHandler(onBack = onClose)
    if (list.isEmpty()) { LaunchedEffect(s.loading) { if (s.loaded && !s.loading) onClose() }; Box(Modifier.fillMaxSize().background(Color.Black)); return }
    val pager = rememberPagerState(list.indexOfFirst { it.path == start }.coerceAtLeast(0)) { list.size }
    var chrome by rememberSaveable { mutableStateOf(true) }
    var zoomed by remember { mutableStateOf(false) }
    var sharing by remember { mutableStateOf<List<MediaItem>?>(null) }
    var deleting by remember { mutableStateOf<List<MediaItem>?>(null) }
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val item = list[pager.currentPage.coerceIn(list.indices)]
    val window = LocalActivity.current?.window
    val still = LocalSettings.current.reduceMotion
    DisposableEffect(chrome) {
        val c = window?.let { WindowCompat.getInsetsController(it, it.decorView) }
        val light = c?.isAppearanceLightStatusBars ?: false
        c?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        c?.isAppearanceLightStatusBars = false
        if (chrome) c?.show(WindowInsetsCompat.Type.systemBars()) else c?.hide(WindowInsetsCompat.Type.systemBars())
        onDispose { c?.show(WindowInsetsCompat.Type.systemBars()); c?.isAppearanceLightStatusBars = light }
    }
    LaunchedEffect(pager.currentPage) { zoomed = false }
    sharing?.let { Sharing(it, snack) { sharing = null } }
    deleting?.let { d -> DeleteMedia(d, snack, { deleting = null }) {} }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        HorizontalPager(pager, Modifier.fillMaxSize(), key = { list[it].path }, userScrollEnabled = !zoomed, pageSpacing = 16.dp) { i ->
            val m = list[i]
            if (m.video) VideoPage(m, pager.settledPage == i, { chrome = it }) else PhotoPage(m, { chrome = !chrome }) { if (pager.currentPage == i) zoomed = it }
        }
        AnimatedVisibility(chrome, Modifier.align(Alignment.TopCenter), enter = if (still) EnterTransition.None else fadeIn(), exit = if (still) ExitTransition.None else fadeOut()) {
            CompositionLocalProvider(LocalContentColor provides Color.White) {
                Row(Modifier.fillMaxWidth().background(Color.Black.copy(alpha = .6f)).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)).heightIn(min = 60.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconBtn(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(R.string.back), onClick = onClose)
                    Column(Modifier.weight(1f).padding(start = 4.dp)) {
                        Text(gameName(item.title, games), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(item.time)) + "  ·  " + size(item.bestSize), style = MaterialTheme.typography.bodySmall, color = Color(0xFFB9C0CF), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    IconBtn(Icons.Outlined.Download, stringResource(R.string.download)) { saveToPhone(listOf(item)); scope.launch { snack.showSnackbar(ctx.getString(R.string.added_to_queue, 1)) } }
                    IconBtn(Icons.Outlined.Share, stringResource(R.string.share)) { sharing = listOf(item) }
                    IconBtn(Icons.Outlined.Delete, stringResource(R.string.delete)) { deleting = listOf(item) }
                }
            }
        }
        SnackbarHost(snack, Modifier.align(Alignment.BottomCenter).navigationBarsPadding())
    }
}

@Composable
private fun PhotoPage(m: MediaItem, onTap: () -> Unit, onZoom: (Boolean) -> Unit) {
    var failed by remember { mutableStateOf(false) }
    val full by produceState<android.graphics.Bitmap?>(null, m.path) { value = Graph.gallery.full(m); failed = value == null }
    val quick by produceState(Graph.gallery.cached(m), m.path) { if (value == null) value = Graph.gallery.thumb(m) }
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    fun apply(z: Float, center: Offset, pan: Offset, w: Int, h: Int) {
        val next = (scale * z).coerceIn(1f, 8f)
        val mid = Offset(w / 2f, h / 2f)
        val o = (offset - (center - mid)) * (next / scale) + (center - mid) + pan
        // keep the picture's own edges on screen, not the edges of the black bars
        val ratio = (full ?: quick)?.let { it.width.toFloat() / it.height } ?: (16 / 9f)
        val iw = minOf(w.toFloat(), h * ratio); val ih = iw / ratio
        val mx = ((iw * next - w) / 2).coerceAtLeast(0f); val my = ((ih * next - h) / 2).coerceAtLeast(0f)
        scale = next
        offset = if (next == 1f) Offset.Zero else Offset(o.x.coerceIn(-mx, mx), o.y.coerceIn(-my, my))
        onZoom(next > 1.01f)
    }
    Box(Modifier.fillMaxSize().pointerInput(m.path) {
        detectTapGestures(onDoubleTap = { p -> apply(if (scale > 1.01f) 1f / scale else 3f, p, Offset.Zero, size.width, size.height) }, onTap = { onTap() })
    }.pointerInput(m.path) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false)
            do {
                val e = awaitPointerEvent()
                // one finger on an unzoomed picture belongs to the pager
                if (e.changes.count { it.pressed } > 1 || scale > 1.01f) {
                    val z = e.calculateZoom(); val pan = e.calculatePan()
                    if (z != 1f || pan != Offset.Zero) { apply(z, e.calculateCentroid(useCurrent = true).takeIf { it != Offset.Unspecified } ?: Offset.Zero, pan, size.width, size.height); e.changes.forEach { if (it.positionChanged()) it.consume() } }
                }
            } while (e.changes.any { it.pressed })
        }
    }, contentAlignment = Alignment.Center) {
        val b = full ?: quick
        if (b != null) Image(b.asImageBitmap(), m.name, Modifier.fillMaxSize().graphicsLayer { scaleX = scale; scaleY = scale; translationX = offset.x; translationY = offset.y }, contentScale = ContentScale.Fit)
        if (full == null && !failed) CircularProgressIndicator(Modifier.size(36.dp), color = Color.White, strokeWidth = 3.dp)
        if (failed) Text(stringResource(R.string.cannot_show), color = Color.White)
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun VideoPage(m: MediaItem, active: Boolean, onChrome: (Boolean) -> Unit) {
    val ctx = LocalContext.current
    val quick by produceState(Graph.gallery.cached(m), m.path) { if (value == null) value = Graph.gallery.thumb(m) }
    var at by rememberSaveable(m.path) { mutableLongStateOf(0) }
    var failed by remember(m.path) { mutableStateOf(false) }
    if (!active) { Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { quick?.let { Image(it.asImageBitmap(), m.name, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) } }; return }
    val c = Graph.link.console ?: return
    val window = LocalActivity.current?.window
    val player = remember(m.path) {
        val source = ProgressiveMediaSource.Factory(DataSource.Factory { FtpDataSource { Graph.link.client(c) } })
        ExoPlayer.Builder(ctx).setSeekBackIncrementMs(10_000).setSeekForwardIncrementMs(10_000).build().apply {
            setMediaSource(source.createMediaSource(Media3Item.fromUri(android.net.Uri.Builder().scheme("ftp").authority("console").path(m.path).build())), at)
            setHandleAudioBecomingNoisy(true)
            setAudioAttributes(androidx.media3.common.AudioAttributes.DEFAULT, true)
            playWhenReady = Graph.prefs.now.autoplay
            prepare()
        }
    }
    DisposableEffect(player) {
        val l = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) { failed = true }
            override fun onIsPlayingChanged(isPlaying: Boolean) { if (isPlaying) window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
        }
        player.addListener(l)
        onDispose { at = player.currentPosition; window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON); player.release() }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { player.pause() }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        AndroidView({ PlayerView(it).apply {
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            setShowNextButton(false); setShowPreviousButton(false); setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
            setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { v -> onChrome(v == android.view.View.VISIBLE) })
        } }, Modifier.fillMaxSize().navigationBarsPadding(), update = { it.player = player })
        if (failed) Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(stringResource(R.string.cannot_play), color = Color.White)
            TextButton({ failed = false; player.prepare(); player.play() }) { Text(stringResource(R.string.retry)) }
        }
    }
}
