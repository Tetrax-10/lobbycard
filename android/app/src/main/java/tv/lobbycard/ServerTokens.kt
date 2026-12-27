package tv.lobbycard

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Per-server TV tokens, encrypted with an Android Keystore key and excluded from backups. */
internal object ServerTokens {
    private const val alias = "lobbycard.server.v1"
    private const val provider = "AndroidKeyStore"
    private val store get() = KeyStore.getInstance(provider).apply { load(null) }
    private fun file(c: Context) = AtomicFile(File(c.noBackupFilesDir, "servers.enc"))

    private fun key(): SecretKey =
        store.getKey(alias, null) as? SecretKey ?: KeyGenerator.getInstance("AES", provider).run {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }

    @Synchronized
    private fun read(c: Context): MutableMap<String, String> {
        val data = runCatching { file(c).readFully() }.getOrNull() ?: return mutableMapOf()
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, store.getKey(alias, null), GCMParameterSpec(128, data, 0, 12))
            val bytes = cipher.doFinal(data, 12, data.size - 12)
            try {
                val obj = JSONObject(bytes.decodeToString())
                val map = mutableMapOf<String, String>()
                obj.keys().forEach { name ->
                    val token = obj.optString(name)
                    if (serverOriginKey(name) == name && token.matches(Regex("[A-Za-z0-9_-]{32,128}"))) {
                        map[name] = token
                    }
                }
                map
            } finally {
                bytes.fill(0)
            }
        } catch (_: Exception) {
            mutableMapOf()
        }
    }

    @Synchronized
    private fun write(c: Context, rows: Map<String, String>) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val bytes = JSONObject().apply {
            rows.forEach { (name, token) -> put(name, token) }
        }.toString().encodeToByteArray()
        val encrypted = try { cipher.doFinal(bytes) } finally { bytes.fill(0) }
        val out = file(c)
        val stream = out.startWrite()
        try {
            stream.write(cipher.iv)
            stream.write(encrypted)
            out.finishWrite(stream)
        } catch (ex: Exception) {
            out.failWrite(stream)
            throw ex
        }
    }

    @Synchronized
    fun get(c: Context, address: String): String? {
        val name = serverOriginKey(address) ?: return null
        return read(c)[name]
    }

    @Synchronized
    fun save(c: Context, address: String, token: String) {
        val name = serverOriginKey(address) ?: throw IllegalArgumentException("Invalid server address")
        require(token.matches(Regex("[A-Za-z0-9_-]{32,128}"))) { "Invalid server token" }
        val rows = read(c)
        rows[name] = token
        write(c, rows)
    }

    @Synchronized
    fun clear(c: Context, address: String) {
        val name = serverOriginKey(address) ?: return
        val rows = read(c)
        if (rows.remove(name) != null) write(c, rows)
    }

    @Synchronized
    fun clearAll(c: Context) {
        file(c).delete()
        runCatching { store.deleteEntry(alias) }
    }
}
