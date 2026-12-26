package app.payloadhub

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.payloadhub.ui.*
import kotlinx.coroutines.flow.MutableStateFlow

class MainActivity : ComponentActivity() {
    override fun attachBaseContext(base: android.content.Context) {
        super.attachBaseContext(base)
        Graph.prefs.refreshLanguage()
        applyOverrideConfiguration(Graph.prefs.override(base.resources.configuration))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) route(intent)
        setContent { HubTheme { Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { Root() } } }
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); route(intent) }
    private fun route(i: Intent?) { if (i?.action == OPEN_QUEUE) goTo.value = Tab.QUEUE }
    override fun onStart() { super.onStart(); front = this; Graph.link.visible.value = true; app.payloadhub.transfer.TransferService.clearResult(this); Graph.transfers.wake() }
    // a closed window may stop after the new one has started, and must not speak for it
    override fun onStop() { if (!isChangingConfigurations && front === this) { front = null; Graph.link.visible.value = false }; super.onStop() }

    companion object {
        @android.annotation.SuppressLint("StaticFieldLeak") // cleared when it stops
        private var front: MainActivity? = null
        const val OPEN_QUEUE = "app.payloadhub.QUEUE"
        val goTo = MutableStateFlow<Tab?>(null)
    }
}

enum class Tab { PAYLOADS, GAMES, MEDIA, FILES, QUEUE, SETTINGS }

@Composable
private fun Root() {
    var tab by rememberSaveable { mutableStateOf(Tab.PAYLOADS) }
    var consoles by rememberSaveable { mutableStateOf(false) }
    var viewing by rememberSaveable { mutableStateOf<String?>(null) }
    val list by Graph.consoles.state.collectAsStateWithLifecycle()
    val transfers by Graph.transfers.items.collectAsStateWithLifecycle()
    val holder = rememberSaveableStateHolder()
    val snack = remember { SnackbarHostState() }
    val ctx = LocalContext.current
    val focus = LocalFocusManager.current

    LaunchedEffect(Unit) { MainActivity.goTo.collect { if (it != null) { tab = it; consoles = false; viewing = null; MainActivity.goTo.value = null } } }
    LaunchedEffect(Unit) { Graph.files.messages.collect { (id, args) -> snack.currentSnackbarData?.dismiss(); snack.showSnackbar(ctx.getString(id, *args.toTypedArray())) } }
    val work by Graph.unpacker.jobs.collectAsStateWithLifecycle()
    val active = transfers.count { it.active }
    val waiting = active + work.count { it.active || it.state == "password" }
    val view = androidx.compose.ui.platform.LocalView.current
    val stayOn = LocalSettings.current.keepScreen && active > 0
    DisposableEffect(stayOn) { view.keepScreenOn = stayOn; onDispose { view.keepScreenOn = false } }
    if (Build.VERSION.SDK_INT >= 33) {
        val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
        var asked by rememberSaveable { mutableStateOf(false) }
        LaunchedEffect(active > 0) { if (active > 0 && !asked && ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) { asked = true; ask.launch(Manifest.permission.POST_NOTIFICATIONS) } }
    }

    if (list.current == null || consoles) {
        BackHandler(consoles && list.current != null) { consoles = false }
        ConsoleScreen(canClose = list.current != null) { consoles = false }
        return
    }
    viewing?.let { key -> Viewer(key, snack) { viewing = null }; return }

    BackHandler(tab != Tab.PAYLOADS) { tab = Tab.PAYLOADS }
    InstallDialog()
    UnpackDialog()
    Scaffold(
        topBar = { LinkBar({ focus.clearFocus(); tab = Tab.SETTINGS }) { focus.clearFocus(); consoles = true } },
        snackbarHost = { SnackbarHost(snack) },
        bottomBar = {
            // the keyboard needs the room more than the tabs do
            if (!WindowInsets.isImeVisibleCompat()) NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
                listOf(
                    Triple(Tab.PAYLOADS, Icons.Outlined.RocketLaunch, R.string.payloads), Triple(Tab.GAMES, Icons.Outlined.SportsEsports, R.string.games), Triple(Tab.MEDIA, Icons.Outlined.PhotoLibrary, R.string.media),
                    Triple(Tab.FILES, Icons.Outlined.Folder, R.string.files), Triple(Tab.QUEUE, Icons.Outlined.SwapVert, R.string.queue_short),
                ).forEach { (t, icon, label) ->
                    NavigationBarItem(tab == t, { focus.clearFocus(); tab = t }, { BadgedBox({ if (t == Tab.QUEUE && waiting > 0) Badge { Text("$waiting") } }) { Icon(icon, null) } },
                        label = {
                            // five names have to fit side by side, so very large text stops growing here
                            val d = androidx.compose.ui.platform.LocalDensity.current
                            CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(d.density, d.fontScale.coerceAtMost(1.15f * (androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp / 360f).coerceAtMost(1f)))) { Text(stringResource(label), maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        })
                }
            }
        },
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { pad ->
        Box(Modifier.fillMaxSize().padding(pad).consumeWindowInsets(pad)) {
            holder.SaveableStateProvider(tab) {
                when (tab) {
                    Tab.PAYLOADS -> PayloadScreen(snack)
                    Tab.GAMES -> GamesScreen()
                    Tab.MEDIA -> MediaScreen(snack) { viewing = it }
                    Tab.FILES -> FilesScreen { tab = Tab.PAYLOADS }
                    Tab.QUEUE -> QueueScreen()
                    Tab.SETTINGS -> SettingsScreen { consoles = true }
                }
            }
        }
    }
}
