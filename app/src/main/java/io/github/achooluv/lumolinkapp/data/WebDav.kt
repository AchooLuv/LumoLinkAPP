package io.github.achooluv.lumolinkapp.data

import android.content.ContentResolver
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.util.Size
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.IOException
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.TimeUnit
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import kotlin.coroutines.resumeWithException
import kotlin.coroutines.resume

data class DavServer(val id: String, val name: String, val baseUrl: String, val username: String, val password: String)

internal class DavStatusError(val status: Int, message: String) : Exception(message)

object CredentialsHelper {
    fun basic(username: String, password: String): String = Credentials.basic(username, password, Charsets.UTF_8)
}

data class LoadedImage(val bitmap: Bitmap, val width: Int, val height: Int)
internal data class DavListing(val entries: List<DavEntry>, val library: LibrarySettings? = null,
                               val supportsRegistration: Boolean = false)

data class DavEntry(val name: String, val url: String, val directory: Boolean, val size: Long, val contentType: String,
                    val library: LibrarySettings? = null, val revision: String = "", val modifiedAt: Long? = null) {
    private val extension = if (directory) "" else name.substringAfterLast('.', "").lowercase()
    val isImage = !directory && (contentType.startsWith("image/") || extension in imageExtensions)
    val isVideo = !directory && (contentType.startsWith("video/") || extension in videoExtensions)
    val isAudio = !directory && (contentType.startsWith("audio/") || extension in audioExtensions)
    val isMedia get() = isVideo || isAudio

    private companion object {
        val imageExtensions = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "avif", "tif", "tiff",
            "nef", "nrw", "cr2", "cr3", "arw", "raf", "dng", "orf", "rw2")
        val videoExtensions = setOf("mp4", "mkv", "mov", "webm", "m4v", "avi", "ts", "m2ts", "wmv", "flv", "mts", "3gp", "mpg", "mpeg")
        val audioExtensions = setOf("mp3", "m4a", "aac", "ogg", "opus", "flac", "wav", "weba")
    }
}

class WebDav(private val http: OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(12, TimeUnit.SECONDS).readTimeout(35, TimeUnit.SECONDS).build()) {
    private val propfindBody = """<?xml version="1.0" encoding="utf-8"?><d:propfind xmlns:d="DAV:"><d:prop><d:displayname/><d:resourcetype/><d:getcontentlength/><d:getcontenttype/><d:getetag/><d:getlastmodified/></d:prop></d:propfind>"""
        .toRequestBody("application/xml; charset=utf-8".toMediaType())
    private val deletes = http.newBuilder().followRedirects(false).build()

    private fun fileRequest(server: DavServer, entry: DavEntry) = Request.Builder().url(entry.url)
        .header("Authorization", CredentialsHelper.basic(server.username, server.password))

    suspend fun list(server: DavServer, folder: String): List<DavEntry> = listing(server, folder).entries

    internal suspend fun listing(server: DavServer, folder: String): DavListing {
        val target = folder.toHttpUrl()
        val request = Request.Builder().url(target).method("PROPFIND", propfindBody)
            .header("Depth", "1")
            .header("X-LumoLink-Library", "1")
            .header("X-LumoLink-Library-View", "1")
            .header("Authorization", CredentialsHelper.basic(server.username, server.password))
            .build()
        return http.newCall(request).awaitResponse { response, checkActive ->
            when (response.code) {
                401, 403 -> throw DavStatusError(response.code, "账号或密码错误，或此目录没有访问权限")
                404, 410 -> throw DavStatusError(response.code, "服务器上找不到此目录，请检查 WebDAV 地址")
            }
            if (!response.isSuccessful) throw DavStatusError(response.code, "WebDAV 返回 HTTP ${response.code}")
            val body = response.body ?: error("服务器没有返回目录内容")
            parseMultistatus(body.byteStream(), response.request.url, response.header("X-LumoLink-Library-View") == "1", checkActive)
                .copy(supportsRegistration = response.header("X-LumoLink-Transfer-Registration") == "1" &&
                    response.request.url.scheme == target.scheme && response.request.url.host == target.host && response.request.url.port == target.port)
        }
    }

    suspend fun readImage(server: DavServer, entry: DavEntry, cacheDir: File): LoadedImage =
        http.newCall(fileRequest(server, entry).build()).awaitResponse { response, checkActive ->
            if (!response.isSuccessful) error("读取图片失败，HTTP ${response.code}")
            val body = response.body ?: error("图片内容为空")
            // ImageDecoder needs a seekable source. Stream the encoded image into private cache.
            val file = File.createTempFile("preview-", ".tmp", cacheDir)
            try {
                file.outputStream().use { output ->
                    body.byteStream().copyTo(output, checkActive)
                }
                checkActive()
                lateinit var dimensions: Size
                val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
                    checkActive()
                    dimensions = info.size
                    val (width, height) = fitPreview(dimensions.width, dimensions.height)
                    if (width != dimensions.width || height != dimensions.height) decoder.setTargetSize(width, height)
                }
                LoadedImage(bitmap, dimensions.width, dimensions.height)
            } finally {
                file.delete()
            }
        }

    suspend fun downloadImage(server: DavServer, entry: DavEntry, resolver: ContentResolver) {
        require(entry.isImage)
        http.newCall(fileRequest(server, entry).build()).awaitResponse { response, checkActive ->
            if (!response.isSuccessful) error("下载失败，HTTP ${response.code}")
            val body = response.body ?: error("图片内容为空")
            val mime = listOfNotNull(body.contentType()?.toString(), entry.contentType)
                .firstOrNull { it.startsWith("image/") }?.substringBefore(';') ?: "application/octet-stream"
            val name = entry.url.toHttpUrl().pathSegments.lastOrNull().orEmpty().ifBlank { entry.name }
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, mime)
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/LumoLink")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            checkActive()
            val file = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: error("无法创建下载文件")
            try {
                val output = resolver.openOutputStream(file) ?: error("无法写入下载文件")
                output.use { body.byteStream().copyTo(it, checkActive) }
                checkActive()
                val complete = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
                check(resolver.update(file, complete, null, null) == 1) { "无法保存下载文件" }
            } catch (e: Exception) {
                runCatching { resolver.delete(file, null, null) }
                throw e
            }
        }
    }

    suspend fun deleteImage(server: DavServer, entry: DavEntry) {
        require(entry.isImage)
        deletes.newCall(fileRequest(server, entry).delete().build()).awaitResponse { response, _ ->
            when (response.code) {
                200, 204 -> Unit
                401, 403 -> error("此账号没有删除权限")
                404 -> error("服务器上已找不到这张图片")
                405, 501 -> error("此服务器不支持删除")
                else -> error("服务器未确认删除，HTTP ${response.code}")
            }
        }
    }

    private fun parseMultistatus(xml: InputStream, current: HttpUrl, filtered: Boolean, checkActive: () -> Unit): DavListing {
        val parser = XmlPullParserFactory.newInstance().apply { isNamespaceAware = true }.newPullParser()
        parser.setInput(xml, null)
        var multistatus = false
        val results = mutableListOf<DavEntry>()
        var href = ""
        var displayName = ""
        var isDirectory = false
        var size = 0L
        var contentType = ""
        var etag = ""
        var modified = ""
        var library: LibrarySettings? = null
        var currentLibrary: LibrarySettings? = null
        var capture = ""
        val currentPath = current.encodedPath.trimEnd('/')
        val childPrefix = "$currentPath/"
        while (parser.next() != XmlPullParser.END_DOCUMENT) {
            when (parser.eventType) {
                XmlPullParser.START_TAG -> when (parser.name.substringAfter(':')) {
                    "multistatus" -> multistatus = parser.depth == 1
                    "response" -> { library = null; href = ""; displayName = ""; isDirectory = false; size = 0L; contentType = ""; etag = ""; modified = "" }
                    "href", "displayname", "getcontentlength", "getcontenttype", "getetag", "getlastmodified" -> capture = parser.name.substringAfter(':')
                    "collection" -> isDirectory = true
                    "library" -> if (parser.namespace == "urn:lumolink") {
                        val scope = parser.getAttributeValue(null, "scope")
                        val depth = parser.getAttributeValue(null, "max-depth")?.toIntOrNull()
                        if (scope == "image" || scope == "video") {
                            library = LibrarySettings(scope, depth?.coerceIn(0, 10), filtered)
                        }
                    }
                }
                XmlPullParser.TEXT -> when (capture) {
                    "href" -> href += parser.text
                    "displayname" -> displayName += parser.text
                    "getcontentlength" -> size = parser.text.toLongOrNull() ?: size
                    "getcontenttype" -> contentType += parser.text
                    "getetag" -> etag += parser.text
                    "getlastmodified" -> modified += parser.text
                }
                XmlPullParser.END_TAG -> {
                    val name = parser.name.substringAfter(':')
                    if (name == capture) capture = ""
                    if (name == "response") {
                        checkActive()
                        val resolved = current.resolve(href.trim())
                        if (resolved != null && resolved.scheme == current.scheme &&
                            resolved.host == current.host && resolved.port == current.port &&
                            resolved.username.isEmpty() && resolved.password.isEmpty() &&
                            (resolved.encodedPath.trimEnd('/') == currentPath || resolved.encodedPath.startsWith(childPrefix))) {
                            if (resolved.encodedPath.trimEnd('/') == currentPath) {
                                currentLibrary = library
                                continue
                            }
                            val entryName = displayName.trim().ifEmpty {
                                resolved.pathSegments.lastOrNull { it.isNotEmpty() }.orEmpty().ifEmpty { "未命名" }
                            }
                            val url = if (isDirectory && !resolved.encodedPath.endsWith('/'))
                                resolved.newBuilder().addPathSegment("").build() else resolved
                            results += DavEntry(entryName, url.toString(), isDirectory, size, contentType.trim().lowercase(),
                                library, etag.trim().ifEmpty { modified.trim() }, parseModifiedAt(modified))
                        }
                    }
                }
            }
        }
        check(multistatus) { "此地址未返回 WebDAV 目录，请检查服务器地址" }
        return DavListing(results.distinctBy { it.url }
            .sortedWith(compareBy<DavEntry> { !it.directory }.thenBy { it.name.lowercase() }), currentLibrary)
    }
}

internal fun parseModifiedAt(value: String): Long? = try {
    if (value.isBlank()) null else ZonedDateTime.parse(value.trim(), DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
} catch (_: DateTimeParseException) { null }

internal fun fitPreview(width: Int, height: Int, maxEdge: Int = 2048): Pair<Int, Int> {
    val longest = maxOf(width, height)
    if (longest <= maxEdge) return width to height
    return (width.toLong() * maxEdge / longest).toInt().coerceAtLeast(1) to
        (height.toLong() * maxEdge / longest).toInt().coerceAtLeast(1)
}

private fun InputStream.copyTo(output: OutputStream, checkActive: () -> Unit) {
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    while (true) {
        checkActive()
        val count = read(buffer)
        if (count < 0) return
        output.write(buffer, 0, count)
    }
}

internal suspend fun <T> Call.awaitResponse(read: (Response, () -> Unit) -> T): T =
    suspendCancellableCoroutine { result ->
        result.invokeOnCancellation { cancel() }
        fun checkActive() {
            if (!result.isActive) throw CancellationException()
        }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (result.isActive) result.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    val value = response.use {
                        checkActive()
                        read(it, ::checkActive)
                    }
                    result.resume(value)
                } catch (e: Exception) {
                    if (result.isActive) result.resumeWithException(e)
                }
            }
        })
    }
