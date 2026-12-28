package io.github.achooluv.lumolinkapp.data

import android.content.ContentResolver
import android.net.Uri
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.TimeUnit

internal const val MAX_TRANSFER_TEXT = 1024 * 1024
internal const val MAX_TRANSFER_BATCH = 1000

internal data class TransferItem(
    val id: String, val profile: String, val batch: String, val kind: String, val name: String,
    val size: Long, val count: Int, val incoming: Boolean, val created: Long,
    val saved: String? = null, val acknowledged: Boolean = false, val historyHidden: Boolean = false,
) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("profile", profile).put("batch", batch)
        .put("kind", kind).put("name", name).put("size", size).put("count", count)
        .put("incoming", incoming).put("created", created).put("saved", saved).put("acknowledged", acknowledged)
        .put("historyHidden", historyHidden)

    companion object {
        fun fromJson(json: JSONObject, profile: String? = null): TransferItem = with(json) {
            val id = getString("id")
            val batch = getString("batch")
            require(UUID.fromString(id).toString() == id && UUID.fromString(batch).toString() == batch)
            val kind = getString("kind")
            val count = getInt(if (profile == null) "count" else "batchCount")
            val size = getLong("size")
            require(kind == "file" || (kind == "text" && size in 1L..MAX_TRANSFER_TEXT.toLong()))
            require(count in 1..MAX_TRANSFER_BATCH && size >= 0)
            TransferItem(id, profile ?: getString("profile"), batch, kind, getString("name"), size, count,
                profile != null || getBoolean("incoming"), getLong("created"),
                optString("saved").ifEmpty { null }, optBoolean("acknowledged"), optBoolean("historyHidden"))
        }
    }
}

internal class TransferHttpError(val status: Int) : IOException("传输服务返回 HTTP $status")

internal class TransferApi {
    private val http = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .connectTimeout(5, TimeUnit.SECONDS).readTimeout(32, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS).build()
    private val binary = "application/octet-stream".toMediaType()

    private fun request(server: DavServer, path: String, token: String? = null): Request.Builder {
        val base = server.baseUrl.toHttpUrl()
        val url = base.resolve("/.lumolink-transfer/v1/$path") ?: error("无效的传输地址")
        return Request.Builder().url(url).apply {
            if (token != null) header("Authorization", "Bearer $token")
        }
    }

    suspend fun pair(server: DavServer, code: String, name: String): String = http.newCall(
        request(server, "pair").post(JSONObject().put("name", name).put("code", code).toString()
            .toRequestBody("application/json".toMediaType())).build()
    ).awaitResponse { response, _ ->
        if (!response.isSuccessful) throw TransferHttpError(response.code)
        val token = JSONObject(response.body!!.string()).getString("token")
        require(token.matches(Regex("[a-f0-9]{64}"))) { "配对响应无效" }
        token
    }

    suspend fun register(server: DavServer, token: String, name: String) = http.newCall(
        request(server, "register").header("Authorization", CredentialsHelper.basic(server.username, server.password))
            .post(JSONObject().put("name", name).put("token", token).toString()
                .toRequestBody("application/json".toMediaType())).build()
    ).awaitResponse { response, _ ->
        if (response.code != 204) throw TransferHttpError(response.code)
    }

    suspend fun pending(server: DavServer, token: String, immediate: Boolean = false): List<TransferItem> = http.newCall(
        request(server, if (immediate) "pending?immediate=true" else "pending", token).build()
    ).awaitResponse { response, _ ->
        if (!response.isSuccessful) throw TransferHttpError(response.code)
        val list = JSONArray(response.body!!.string())
        (0 until list.length()).map { TransferItem.fromJson(list.getJSONObject(it), server.id) }
    }

    suspend fun unpair(server: DavServer, token: String) = http.newCall(
        request(server, "device", token).delete().build()
    ).awaitResponse { response, _ ->
        if (!response.isSuccessful && response.code != 401) throw TransferHttpError(response.code)
    }

    suspend fun receive(server: DavServer, token: String, item: TransferItem,
                        output: OutputStream, progress: (Long) -> Unit) = http.newCall(
        request(server, "files/${item.id}", token).build()
    ).awaitResponse { response, active ->
        if (!response.isSuccessful) throw TransferHttpError(response.code)
        val data = response.body ?: throw IOException("传输内容为空")
        check(data.contentLength() == item.size) { "文件大小与传输记录不符" }
        val input = data.byteStream()
        val buffer = ByteArray(128 * 1024)
        var bytes = 0L
        while (true) {
            active()
            val count = input.read(buffer)
            if (count < 0) break
            bytes += count
            if (bytes > item.size) throw IOException("文件大小与传输记录不符")
            output.write(buffer, 0, count)
            progress(bytes)
        }
        if (bytes != item.size) throw IOException("文件尚未接收完整")
    }

    suspend fun ack(server: DavServer, token: String, id: String) = http.newCall(
        request(server, "files/$id/ack", token).put(ByteArray(0).toRequestBody()).build()
    ).awaitResponse { response, _ ->
        if (!response.isSuccessful) throw TransferHttpError(response.code)
    }

    suspend fun send(server: DavServer, token: String, item: TransferItem, file: File,
                     progress: (Long) -> Unit) = http.newCall(
        request(server, "files/${item.id}", token)
            .header("X-Transfer-Batch", item.batch).header("X-Transfer-Count", item.count.toString())
            .header("X-Transfer-Kind", item.kind).header("X-Transfer-Name", Uri.encode(item.name))
            .put(object : RequestBody() {
                override fun contentType() = binary
                override fun contentLength() = item.size
                override fun writeTo(sink: BufferedSink) {
                    file.inputStream().use { input ->
                        val buffer = ByteArray(128 * 1024)
                        var bytes = 0L
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            sink.write(buffer, 0, count)
                            bytes += count
                            progress(bytes)
                        }
                    }
                }
            }).build()
    ).awaitResponse { response, _ ->
        if (!response.isSuccessful) throw TransferHttpError(response.code)
    }
}

internal fun transferName(resolver: ContentResolver, uri: Uri): String {
    val name = resolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
        ?.use { if (it.moveToFirst()) it.getString(0) else null }
    return (name ?: uri.lastPathSegment ?: "文件").take(240)
}
