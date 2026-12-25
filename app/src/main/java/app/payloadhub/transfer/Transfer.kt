package app.payloadhub.transfer

import kotlinx.serialization.Serializable

enum class Kind { UPLOAD, DOWNLOAD, COPY }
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
) {
    val active get() = state == State.QUEUED || state == State.RUNNING
}

object Queue {
    /** Highest priority first, then the order in which they were added. */
    fun next(all: List<Transfer>): Transfer? = all.filter { it.state == State.QUEUED }.minWithOrNull(compareBy({ it.priority }, { it.id }))
}
