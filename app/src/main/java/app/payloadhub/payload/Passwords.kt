package app.payloadhub.payload

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/** [label] only helps the owner to recognise it, and may be empty. */
@Serializable
data class SavedPassword(val password: String, val label: String = "")

/** The owner's passwords for compressed files. On the phone they are locked with a key that never leaves it. */
class Passwords(file: File) {
    private val file = AtomicFile(file)
    private val shape = ListSerializer(SavedPassword.serializer())
    private val _list = MutableStateFlow(runCatching { read() }.getOrDefault(emptyList()))
    val list: StateFlow<List<SavedPassword>> = _list.asStateFlow()

    /** False when the phone could not keep it. A password already there only changes its label. */
    @Synchronized fun put(password: String, label: String = ""): Boolean {
        if (password.isEmpty()) return false
        val old = _list.value.firstOrNull { it.password == password }
        val new = SavedPassword(password, label.trim().ifEmpty { old?.label.orEmpty() })
        return save(if (old != null) _list.value.map { if (it == old) new else it } else _list.value + new)
    }

    @Synchronized fun remove(p: SavedPassword) = save(_list.value - p)

    private fun save(new: List<SavedPassword>): Boolean = runCatching {
        val c = Cipher.getInstance(MODE).apply { init(Cipher.ENCRYPT_MODE, key()) }
        val data = c.iv + c.doFinal(Json.encodeToString(shape, new).toByteArray())
        val out = file.startWrite()
        try { out.write(data); file.finishWrite(out) } catch (e: Exception) { file.failWrite(out); throw e }
        _list.value = new
    }.isSuccess

    private fun read(): List<SavedPassword> {
        val b = file.readFully()
        val c = Cipher.getInstance(MODE).apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, b, 0, IV)) }
        return Json.decodeFromString(shape, c.doFinal(b, IV, b.size - IV).decodeToString())
    }

    private fun key(): SecretKey {
        (KeyStore.getInstance(STORE).apply { load(null) }.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, STORE).apply {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
        }.generateKey()
    }

    private companion object { const val STORE = "AndroidKeyStore"; const val ALIAS = "archive-passwords"; const val MODE = "AES/GCM/NoPadding"; const val IV = 12 }
}
