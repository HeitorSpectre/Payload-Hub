package app.payloadhub.core

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import app.payloadhub.Store
import java.io.File
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.URL
import java.net.URLConnection
import java.util.UUID
import javax.net.SocketFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable

@Serializable
data class Console(val id: String, val name: String, val host: String, val ftpPort: Int = 2121, val elfPort: Int = 9021) {
    /** Changes when the app starts talking to another machine. */
    val key get() = "$id $host $ftpPort"
}

@Serializable
data class ConsoleList(val all: List<Console> = emptyList(), val selected: String? = null) {
    val current get() = all.find { it.id == selected } ?: all.firstOrNull()
}

class Consoles(ctx: Context) {
    private val store = Store(File(ctx.filesDir, "consoles.json"), ConsoleList.serializer(), ConsoleList())
    private val _state = MutableStateFlow(store.read())
    val state: StateFlow<ConsoleList> = _state.asStateFlow()
    val current get() = _state.value.current
    fun find(id: String) = _state.value.all.find { it.id == id }

    fun save(c: Console) = set { l -> l.copy(all = if (l.all.any { it.id == c.id }) l.all.map { if (it.id == c.id) c else it } else l.all + c, selected = c.id) }
    fun select(id: String) = set { it.copy(selected = id) }
    fun remove(id: String) = set { l -> l.copy(all = l.all.filter { it.id != id }, selected = l.selected.takeIf { it != id }) }
    fun newId() = UUID.randomUUID().toString()

    private fun set(change: (ConsoleList) -> ConsoleList) { _state.value = change(_state.value); store.write(_state.value) }
}

/** Keeps sockets on the Wi-Fi even when it has no internet and the phone would rather use mobile data. */
class Wifi(ctx: Context) {
    private val cm = ctx.getSystemService(ConnectivityManager::class.java)
    private val _network = MutableStateFlow<Network?>(null)
    val network: StateFlow<Network?> = _network.asStateFlow()
    val sockets: SocketFactory get() = _network.value?.let(::WifiSockets) ?: SocketFactory.getDefault()

    /** Some VPN apps forbid choosing the network; then the phone's own route is the only one left. */
    private class WifiSockets(private val n: Network) : SocketFactory() {
        override fun createSocket(): Socket = Socket().also { s -> try { n.bindSocket(s) } catch (_: IOException) { } }
        override fun createSocket(host: String, port: Int): Socket = createSocket().apply { connect(InetSocketAddress(host, port)) }
        override fun createSocket(host: String, port: Int, from: InetAddress, fromPort: Int): Socket = createSocket().apply { bind(InetSocketAddress(from, fromPort)); connect(InetSocketAddress(host, port)) }
        override fun createSocket(host: InetAddress, port: Int): Socket = createSocket().apply { connect(InetSocketAddress(host, port)) }
        override fun createSocket(host: InetAddress, port: Int, from: InetAddress, fromPort: Int): Socket = createSocket().apply { bind(InetSocketAddress(from, fromPort)); connect(InetSocketAddress(host, port)) }
    }

    /** The same for web requests: behind such a VPN they would all fail, even though plain sockets reach the console. */
    fun open(url: URL): URLConnection {
        val n = _network.value ?: return url.openConnection(Proxy.NO_PROXY)
        val allowed = try { Socket().use { n.bindSocket(it) }; true } catch (_: IOException) { false }
        return if (allowed) n.openConnection(url, Proxy.NO_PROXY) else url.openConnection(Proxy.NO_PROXY)
    }

    init {
        val request = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build()
        cm.registerNetworkCallback(request, object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { _network.value = network }
            override fun onLost(network: Network) { if (_network.value == network) _network.value = null }
        })
    }

    fun address(): String? = _network.value?.let { cm.getLinkProperties(it) }?.linkAddresses?.map { it.address }?.filterIsInstance<Inet4Address>()?.firstOrNull()?.hostAddress

    data class Found(val host: String, val elf: Boolean)

    /**
     * Looks at every address next to the phone's for a PS5: its FTP or its payload loader. The first round is quick;
     * the second waits longer, because on a weak Wi-Fi the first packets to a device are often lost.
     */
    suspend fun scan(ftpPort: Int, elfPort: Int, progress: (Float) -> Unit, found: (Found) -> Unit) = coroutineScope {
        val own = address() ?: return@coroutineScope
        val base = own.substringBeforeLast('.')
        val left = (1..254).map { "$base.$it" }.filterTo(LinkedHashSet()) { it != own }
        var done = 0
        val total = left.size * 2f
        for ((timeout, together) in listOf(1_200 to 40, 4_000 to 64)) {
            val gate = Semaphore(together)
            coroutineScope {
                left.toList().forEach { host ->
                    launch {
                        val hit = gate.withPermit { withContext(Dispatchers.IO) { look(host, ftpPort, elfPort, timeout) } }
                        progress(++done / total)
                        if (hit != null) { left -= host; found(hit) }
                    }
                }
            }
            done = (total / 2).toInt()
        }
    }

    private suspend fun look(host: String, ftpPort: Int, elfPort: Int, timeout: Int): Found? = coroutineScope {
        val elf = async { open(host, elfPort, timeout) }
        val ftp = open(host, ftpPort, timeout) && (1..2).any { runCatching { FtpClient(host, ftpPort, sockets, 6_000).connect(6_000).close() }.isSuccess }
        if (ftp || elf.await()) Found(host, elf.await()) else null
    }

    private fun open(host: String, port: Int, timeout: Int) = runCatching { sockets.createSocket().use { it.connect(InetSocketAddress(host, port), timeout) } }.isSuccess

    /** elfldr answers an empty payload with an error line and runs nothing, so this is a safe question. */
    fun elfAlive(host: String, port: Int): Boolean = runCatching {
        sockets.createSocket().use { s ->
            s.connect(InetSocketAddress(host, port), 5_000)
            s.soTimeout = 2_500
            s.shutdownOutput()
            runCatching { s.getInputStream().read() }
        }
    }.isSuccess
}

/** A few FTP connections kept open and shared by the screens. */
class FtpPool(private val max: Int, private val make: () -> FtpClient) {
    private class Idle(val c: FtpClient, val since: Long)
    private val idle = ArrayDeque<Idle>()
    private val gate = Semaphore(max)
    /** Goes up when the console changes, so a connection still in use then is never given to the next one. */
    @Volatile private var era = 0

    /** Cancelling the caller closes the connection, so a stuck read never holds the screen. */
    suspend fun <T> use(block: (FtpClient) -> T): T = gate.withPermit { run(block) }

    /** For small reads: gives up while waiting in line, but finishes what it began and keeps the connection. */
    suspend fun <T> finish(block: (FtpClient) -> T): T = gate.withPermit { withContext(NonCancellable) { run(block) } }

    private suspend fun <T> run(block: (FtpClient) -> T): T = coroutineScope {
        var client: FtpClient? = null
        var finished = false
        val born = era
        val guard = launch(Dispatchers.Unconfined, CoroutineStart.UNDISPATCHED) {
            try { awaitCancellation() } finally { if (!finished) client?.close() }
        }
        try {
            withContext(Dispatchers.IO) {
                val c = take().also { client = it }
                block(c).also { finished = true; give(c, born) }
            }
        } catch (e: FtpError) {
            finished = true
            client?.let { give(it, born) }
            throw e
        } finally {
            if (!finished) client?.close()
            finished = true
            guard.cancelAndJoin()
        }
    }

    private fun take(): FtpClient {
        while (true) {
            val i = synchronized(idle) { idle.removeLastOrNull() } ?: return make()
            if (i.c.broken) continue
            if (System.currentTimeMillis() - i.since < 4_000 || runCatching { i.c.noop() }.isSuccess) return i.c
            i.c.close()
        }
    }

    private fun give(c: FtpClient, born: Int) { if (!c.broken && !synchronized(idle) { (born == era).also { if (it) idle.addLast(Idle(c, System.currentTimeMillis())) } }) c.close() }
    fun clear() = synchronized(idle) { era++; idle.forEach { it.c.close() }; idle.clear() }
}

enum class Status { NONE, CONNECTING, ONLINE, OFFLINE }
/** [console] is the key of the console this is about: two consoles can both be online. */
data class LinkState(val status: Status = Status.NONE, val elf: Boolean? = null, val console: String? = null)

/** Watches the selected console while the app is on screen. */
class Link(scope: CoroutineScope, private val wifi: Wifi, private val consoles: Consoles) {
    private val _state = MutableStateFlow(LinkState())
    val state: StateFlow<LinkState> = _state.asStateFlow()
    val visible = MutableStateFlow(false)
    private val poke = Channel<Unit>(Channel.CONFLATED)
    private fun pool(max: Int) = FtpPool(max) { client(consoles.current ?: throw IOException("No console")) }
    val files = pool(2)
    val media = pool(4)

    fun client(c: Console): FtpClient = FtpClient(c.host, c.ftpPort, wifi.sockets).connect()

    init {
        scope.launch {
            combine(consoles.state.map { it.current }.distinctUntilChanged(), wifi.network, visible) { c, _, v -> c to v }.collectLatest { (c, v) ->
                files.clear(); media.clear()
                if (c == null) { _state.value = LinkState(); return@collectLatest }
                if (!v) return@collectLatest
                if (_state.value.status != Status.ONLINE || _state.value.console != c.key) _state.value = LinkState(Status.CONNECTING, console = c.key)
                var fails = 0
                while (true) {
                    val ok = try { files.use { it.noop() }; true } catch (_: IOException) { false }
                    if (ok) {
                        fails = 0
                        val was = _state.value
                        _state.value = LinkState(Status.ONLINE, was.elf, c.key)
                        if (was.elf != true) _state.value = LinkState(Status.ONLINE, elf(c), c.key)
                    } else if (++fails >= 2 || _state.value.status != Status.ONLINE) {
                        _state.value = LinkState(Status.OFFLINE, elf(c), c.key) // payloads can still be sent without the FTP
                    }
                    withTimeoutOrNull(if (ok) 10_000 else 4_000) { poke.receive() }
                }
            }
        }
    }

    private suspend fun elf(c: Console) = withContext(Dispatchers.IO) { wifi.elfAlive(c.host, c.elfPort) }

    fun retry() { if (_state.value.status == Status.OFFLINE) _state.value = LinkState(Status.CONNECTING, console = _state.value.console); poke.trySend(Unit) }
    fun elfAnswered(ok: Boolean) { _state.value = _state.value.copy(elf = ok) }
    val sockets get() = wifi.sockets
    val console get() = consoles.current
}
