package app.payloadhub.payload

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import app.payloadhub.R
import app.payloadhub.core.*
import java.io.File
import java.io.IOException
import java.net.URL
import java.net.URLConnection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One line of the startup list. The id only tells equal lines apart on the screen. */
data class Step(val id: Int, val key: String) { val delay get() = ManagerClient.delay(key) }

/** What is being done right now, and how far it is when that is known. */
data class Working(val what: Int, val name: String = "", val progress: Float? = null)

/** An upload whose name the manager already has. */
class Twin(val name: String, val file: File)

data class ManagerView(
    val state: ManagerState? = null,
    val loading: Boolean = false,
    /** Null, or why nothing can be shown: a string resource. */
    val error: Int? = null,
    val steps: List<Step> = emptyList(),
    val working: Working? = null,
    val offers: List<Offer>? = null,
    val offersLoading: Boolean = false,
    val offersError: Boolean = false,
    /** The console's own list, when somebody changed it during the edit. */
    val clash: List<String>? = null,
    val twin: Twin? = null,
    val other: Pair<Offer, OtherSource>? = null,
) {
    val dirty get() = state != null && steps.map { it.key } != state.list
}

class Manager(private val ctx: Context, private val scope: CoroutineScope, private val link: Link, private val open: (URL) -> URLConnection) {
    private val _view = MutableStateFlow(ManagerView())
    val view: StateFlow<ManagerView> = _view.asStateFlow()
    val messages = MutableSharedFlow<Pair<Int, List<Any>>>(extraBufferCapacity = 8)
    private val ids = java.util.concurrent.atomic.AtomicInteger()
    private var owner: String? = null
    private var reading: Job? = null
    private var work: Job? = null

    private fun client() = ManagerClient((link.console ?: throw IOException("No console")).host, open = open)
    private fun steps(list: List<String>) = list.map { Step(ids.getAndIncrement(), it) }

    /** Forgets everything that belongs to another console. */
    fun enter() {
        val key = link.console?.let { it.id + it.host }
        if (key != owner) { owner = key; reading?.cancel(); work?.cancel(); _view.value = ManagerView() }
        refresh()
    }

    fun refresh() {
        reading?.cancel()
        _view.update { it.copy(loading = true) }
        reading = scope.launch {
            try { show(withContext(Dispatchers.IO) { client().state() }) }
            catch (_: ManagerError) { _view.update { it.copy(loading = false, error = R.string.manager_old) } }
            catch (_: IOException) { _view.update { it.copy(loading = false, error = R.string.manager_off) } }
        }
    }

    /** Fresh facts from the console; an unsaved edit of the list stays as it is. */
    private fun show(s: ManagerState) = _view.update { v -> v.copy(state = s, loading = false, error = null, steps = if (v.dirty || v.steps.map { it.key } == s.list) v.steps else steps(s.list)) }

    // The list: edited on the phone, sent when saved.
    private fun edit(f: (List<Step>) -> List<Step>) = _view.update { it.copy(steps = f(it.steps)) }
    fun add(key: String) {
        if (KSTUFF in key.lowercase() && _view.value.steps.any { KSTUFF in it.key.lowercase() }) { messages.tryEmit(R.string.kstuff_twice to emptyList()); return }
        edit { it + Step(ids.getAndIncrement(), key) }
    }
    fun addDelay(ms: Long, after: Int? = null) = edit { l -> val i = l.indexOfFirst { it.id == after }; if (i < 0) l + Step(ids.getAndIncrement(), "!$ms") else l.toMutableList().apply { add(i + 1, Step(ids.getAndIncrement(), "!$ms")) } }
    fun change(id: Int, ms: Long) = edit { l -> l.map { if (it.id == id) it.copy(key = "!$ms") else it } }
    fun drop(id: Int) = edit { l -> l.filter { it.id != id } }
    fun move(id: Int, to: Int) = edit { l ->
        val from = l.indexOfFirst { it.id == id }
        if (from < 0 || to !in l.indices) l else l.toMutableList().apply { add(to, removeAt(from)) }
    }
    fun discard() = _view.update { v -> v.copy(steps = steps(v.state?.list.orEmpty()), clash = null) }

    fun save(anyway: Boolean = false) = work(R.string.saving) { c ->
        val v = _view.value
        val mine = v.steps.map { it.key }
        val now = c.state()
        _view.update { it.copy(clash = null) }
        if (!anyway && now.list != v.state?.list && now.list != mine) { _view.update { it.copy(clash = now.list) }; return@work }
        c.setList(mine)
        val after = c.state()
        // the screen says "saved" only for what the console really has
        if (after.list != mine) throw ManagerError(0, ctx.getString(R.string.not_kept))
        show(after)
        messages.emit(R.string.list_saved to emptyList())
    }

    fun takeTheirs() { val l = _view.value.clash ?: return; _view.update { v -> v.copy(state = v.state?.copy(list = l), steps = steps(l), clash = null) }; refresh() }
    fun closeClash() = _view.update { it.copy(clash = null) }

    fun option(key: String, value: Any) = work(R.string.saving) { c -> c.set(key to value); show(c.state()) }

    fun start(s: Slot) = work(R.string.starting, s.name) { c -> c.start(s.key); messages.emit(R.string.started to listOf(s.name)) }

    fun remove(s: Slot) = work(R.string.removing, s.name) { c ->
        c.delete(s.key)
        val now = c.state()
        // a line without its payload would only fail at the next start
        if (s.key in now.list) c.setList(now.list.filter { it != s.key })
        _view.update { v -> v.copy(steps = v.steps.filter { it.key != s.key }, state = v.state?.let { it.copy(list = it.list.filter { k -> k != s.key }) }) }
        show(c.state())
    }

    fun upload(uri: Uri) = work(R.string.installing) { c ->
        val name = ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } ?: uri.lastPathSegment.orEmpty().substringAfterLast('/')
        if (name.substringAfterLast('.', "").lowercase() !in setOf("elf", "bin")) { messages.emit(R.string.only_elf to emptyList()); return@work }
        val f = File(ctx.cacheDir, "manager-upload")
        try { (ctx.contentResolver.openInputStream(uri) ?: throw IOException()).use { i -> f.outputStream().use { i.copyTo(it) } } }
        catch (e: IOException) { throw unreadable(e) } catch (e: SecurityException) { throw unreadable(e) }
        if (f.length() == 0L) throw unreadable(null)
        if (c.exists(name)) _view.update { it.copy(twin = Twin(name, f)) } else push(c, name, f, "new")
    }
    private fun unreadable(e: Exception?) = ManagerError(0, ctx.getString(R.string.unreadable)).apply { initCause(e) }

    /** The answer to [Twin]; null gives up. */
    fun twin(mode: String?) {
        val t = _view.value.twin ?: return
        _view.update { it.copy(twin = null) }
        if (mode == null) t.file.delete() else work(R.string.installing, t.name) { push(it, t.name, t.file, mode) }
    }

    private suspend fun push(c: ManagerClient, name: String, f: File, mode: String) {
        try {
            f.inputStream().use { i -> c.upload(name, mode, i, f.length()) { n -> _view.update { it.copy(working = Working(R.string.installing, name, n.toFloat() / f.length())) } } }
            messages.emit(R.string.installed_ok to listOf(name))
            show(c.state())
        } finally { f.delete() }
    }

    private var offering: Job? = null
    fun offers(refresh: Boolean) {
        if (offering?.isActive == true || !refresh && _view.value.offers != null) return
        val who = owner
        _view.update { it.copy(offersLoading = true, offersError = false) }
        offering = scope.launch {
            val l = try { withContext(Dispatchers.IO) { client().offers(refresh) } } catch (_: IOException) { null }
            if (who == owner) _view.update { it.copy(offers = l ?: it.offers, offersLoading = false, offersError = l == null) }
        }
    }

    fun install(o: Offer, replace: String? = null) {
        _view.update { it.copy(other = null) }
        work(R.string.installing, o.name) { c ->
            try { c.install(o, replace) } catch (e: OtherSource) { _view.update { it.copy(other = o to e) }; return@work }
            messages.emit(R.string.installed_ok to listOf(o.name))
            show(c.state())
        }
    }
    fun closeOther() = _view.update { it.copy(other = null) }

    /** One change at a time, always off the main thread. */
    private fun work(what: Int, name: String = "", block: suspend (ManagerClient) -> Unit) {
        if (work?.isActive == true) return
        _view.update { it.copy(working = Working(what, name)) }
        work = scope.launch {
            try { withContext(Dispatchers.IO) { block(client()) } }
            catch (e: CancellationException) { throw e }
            catch (e: ManagerError) { messages.emit(R.string.manager_refused to listOf(e.text)) }
            // the order may have arrived even though the answer did not
            catch (_: IOException) { messages.emit(R.string.manager_lost to emptyList()); refresh() }
            finally { _view.update { it.copy(working = null) } }
        }
    }

    private companion object { const val KSTUFF = "kstuff" }
}
