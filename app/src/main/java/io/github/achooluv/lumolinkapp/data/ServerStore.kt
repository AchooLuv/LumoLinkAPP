package io.github.achooluv.lumolinkapp.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class ServerStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("dav_servers", Context.MODE_PRIVATE)
    private val keyAlias = "LumoLinkAPP.webdav.credentials"

    fun all(): List<DavServer> = runCatching {
        records().mapNotNull { item -> runCatching {
            val encrypted = Base64.decode(item.getString("password"), Base64.NO_WRAP)
            DavServer(item.getString("id"), item.getString("name"), item.getString("url"),
                item.optString("username"), decrypt(encrypted).decodeToString())
        }.getOrNull() }
    }.getOrDefault(emptyList())

    @Synchronized
    fun save(server: DavServer) {
        val secret = encrypt(server.password.toByteArray(Charsets.UTF_8))
        val record = JSONObject().put("id", server.id).put("name", server.name).put("url", server.baseUrl)
            .put("username", server.username).put("password", Base64.encodeToString(secret, Base64.NO_WRAP))
        write(records().filterNot { it.optString("id") == server.id } + record)
    }

    fun lastUsedId(): String? = prefs.getString("last_used_server", null)
    fun setLastUsed(id: String?) { prefs.edit().putString("last_used_server", id).apply() }

    @Synchronized
    fun delete(id: String) {
        write(records().filterNot { it.optString("id") == id })
    }

    private fun records(): List<JSONObject> {
        val stored = JSONArray(prefs.getString("servers", "[]"))
        return (0 until stored.length()).mapNotNull { stored.optJSONObject(it) }
    }

    private fun write(records: List<JSONObject>) {
        check(prefs.edit().putString("servers", JSONArray(records).toString()).commit()) { "无法保存服务器信息" }
    }

    companion object { fun newId() = UUID.randomUUID().toString() }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(keyAlias, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(keyAlias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true).build())
        }.generateKey()
    }

    private fun encrypt(clear: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        return cipher.iv + cipher.doFinal(clear)
    }

    private fun decrypt(stored: ByteArray): ByteArray {
        require(stored.size > 12) { "加密的密码数据无效，请重新添加服务器" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, stored.copyOfRange(0, 12)))
        return cipher.doFinal(stored.copyOfRange(12, stored.size))
    }
}
