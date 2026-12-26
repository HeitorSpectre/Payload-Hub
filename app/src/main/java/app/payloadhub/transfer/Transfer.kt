package app.payloadhub.transfer

import app.payloadhub.core.Installer
import kotlinx.serialization.Serializable

enum class Kind { UPLOAD, DOWNLOAD, COPY, INSTALL }
enum class State { QUEUED, RUNNING, PAUSED, DONE, FAILED }
enum class Priority { HIGH, NORMAL, LOW }

@Serializable
data class Transfer(
    val id: Long,
    val consoleId: String,
    val kind: Kind,
    val name: String,
    /** A path on the console, or a content URI on the phone. */
    val src: String,
    /** A path on the console; for downloads, the folder on the phone. */
    val dst: String,
    val size: Long,
    val done: Long = 0,
    val state: State = State.QUEUED,
    val priority: Priority = Priority.NORMAL,
    val error: String? = null,
    /** Cut and paste between disks: the original goes away after the copy is confirmed. */
    val deleteSource: Boolean = false,
    /** Folders to remove, deepest first, once every transfer of this batch is done. */
    val batch: Long = id,
    /** The file created on the phone by a download. */
    val localUri: String? = null,
    /** Gallery photo that only exists as JPEG XR and becomes a JPEG on the phone. */
    val convert: Boolean = false,
    /** A package that the console installs after it arrives. */
    val install: Boolean = false,
    /** The package is already whole on the console. */
    val sent: Boolean = false,
    /** The installer accepted it, so asking again would install it twice. */
    val asked: Boolean = false,
    /** Who installs it; null means whoever answers. */
    val installer: Installer? = null,
    /** What OnionHEN and HyperHEN call this installation. */
    val installId: String = "",
    /** The console is working on it, with or without a [percent]. */
    val installing: Boolean = false,
    /** How far the installation is; null before it starts and with installers that do not say. */
    val percent: Int? = null,
    /** The console itself said that the installation ended. */
    val confirmed: Boolean = false,
    /** Frees the space of the package once the console confirms it is installed. */
    val deleteAfter: Boolean = false,
    /** The game that a package belongs to (CUSA00000), and whether it is the game itself. */
    val game: String = "",
    val base: Boolean = false,
) {
    val active get() = state == State.QUEUED || state == State.RUNNING
}

object Queue {
    /** Highest priority first, then the order in which they were added. A game goes before its own update, so packages chosen together wait for each other. */
    fun next(all: List<Transfer>): Transfer? = all.filter { t -> t.state == State.QUEUED && (!t.install || all.none { it.install && it.batch == t.batch && it.id < t.id && it.active }) }.minWithOrNull(compareBy({ it.priority }, { it.id }))

    private fun needs(t: Transfer, game: Transfer) = game.base && !t.base && t.install && t.game.isNotEmpty() && t.game == game.game && t.batch == game.batch
    /** The game stopped before it was installed: its update and extras cannot go in, so they wait. */
    fun hold(all: List<Transfer>, game: Transfer) = all.map { if (needs(it, game) && it.state == State.QUEUED) it.copy(state = State.FAILED, error = Fail.GAME) else it }
    /** The game is there now. */
    fun release(all: List<Transfer>, game: Transfer) = all.map { if (needs(it, game) && it.state == State.FAILED && it.error == Fail.GAME) it.copy(state = State.QUEUED, error = null) else it }
}
