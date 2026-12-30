package io.github.achooluv.lumolinkapp

import android.content.Context
import androidx.core.content.FileProvider
import io.github.achooluv.lumolinkapp.data.awaitResponse
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit

internal const val REPO = "AchooLuv/LumoLink"
internal const val PROJECT_URL = "https://github.com/$REPO"

internal data class AppRelease(val version: String, val notes: String, val apk: UpdateApk?)
internal data class UpdateApk(val size: Long, val digest: String, val url: String)

internal fun newerVersion(current: String, tag: String): Boolean {
    fun version(s: String) = s.trimStart('v', 'V').split('.').map(String::toIntOrNull)
        .also { require(it.size == 3 && it.all { component -> component != null && component >= 0 }) { "GitHub 发布版本号无效" } }
    val installed = version(current)
    val available = version(tag)
    return compareValuesBy(available, installed, { it[0] }, { it[1] }, { it[2] }) > 0
}

private val SHA256 = Regex("[0-9a-fA-F]{64}")

internal fun updateApk(tag: String, name: String, size: Long, digest: String, url: String): UpdateApk? {
    val version = tag.trimStart('v', 'V')
    if (name != "LumoLink-v$version-arm64.apk" || size <= 0) return null
    val officialUrl = "$PROJECT_URL/releases/download/$tag/$name"
    if (url != officialUrl || !digest.startsWith("sha256:")) return null
    val checksum = digest.removePrefix("sha256:")
    if (!SHA256.matches(checksum)) return null
    return UpdateApk(size, checksum.lowercase(Locale.ROOT), url)
}

internal sealed interface AppUpdateState {
    data object Idle : AppUpdateState
    data object Checking : AppUpdateState
    data object Current : AppUpdateState
    data class CheckFailed(val message: String) : AppUpdateState
    sealed interface Available : AppUpdateState { val release: AppRelease }
    data class Offered(override val release: AppRelease) : Available
    data class Downloading(override val release: AppRelease, val received: Long, val total: Long) : Available
    data class Cancelling(override val release: AppRelease) : Available
    data class Ready(override val release: AppRelease) : Available
    data class Failed(override val release: AppRelease, val message: String) : Available
}

internal class AppUpdates private constructor(private val context: Context) {
    private val http = OkHttpClient.Builder().followSslRedirects(false)
        .connectTimeout(12, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()
    private val process = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutable = MutableStateFlow<AppUpdateState>(AppUpdateState.Idle)
    val state = mutable.asStateFlow()
    private var download: Job? = null
    private var downloadCall: Call? = null
    private val cache = File(context.cacheDir, "update")
    private val installer = File(cache, "LumoLink.apk")

    fun check() {
        when (mutable.value) {
            AppUpdateState.Checking, is AppUpdateState.Downloading, is AppUpdateState.Cancelling, is AppUpdateState.Ready -> return
            else -> Unit
        }
        mutable.value = AppUpdateState.Checking
        process.launch {
            try {
                val current = BuildConfig.VERSION_NAME
                val request = Request.Builder().url("https://api.github.com/repos/$REPO/releases/latest")
                    .header("Accept", "application/vnd.github+json").header("User-Agent", "LumoLink").build()
                val release = http.newBuilder().callTimeout(15, TimeUnit.SECONDS).build().newCall(request).awaitResponse { response, _ ->
                    if (response.code == 404) return@awaitResponse null
                    if (!response.isSuccessful) throw IOException("GitHub 返回 HTTP ${response.code}")
                    val json = JSONObject(response.body!!.string())
                    val tag = json.getString("tag_name")
                    if (!newerVersion(current, tag)) return@awaitResponse null
                    val assets = json.getJSONArray("assets")
                    val apk = (0 until assets.length()).firstNotNullOfOrNull { index ->
                        val asset = assets.getJSONObject(index)
                        updateApk(tag, asset.getString("name"), asset.getLong("size"), asset.optString("digest"),
                            asset.getString("browser_download_url"))
                    }
                    AppRelease(tag.trimStart('v', 'V'), json.optString("body", ""), apk)
                }
                mutable.value = if (release == null) AppUpdateState.Current else AppUpdateState.Offered(release)
            } catch (e: CancellationException) { throw e }
            catch (e: IOException) { mutable.value = AppUpdateState.CheckFailed("检查更新失败：${e.localizedMessage}") }
            catch (_: JSONException) { mutable.value = AppUpdateState.CheckFailed("无法读取 GitHub 版本信息") }
            catch (e: IllegalArgumentException) { mutable.value = AppUpdateState.CheckFailed(e.message.orEmpty()) }
        }
    }

    fun start() {
        val stage = mutable.value
        val release = when (stage) {
            is AppUpdateState.Offered -> stage.release
            is AppUpdateState.Failed -> stage.release
            else -> return
        }
        val apk = release.apk ?: return
        val request = Request.Builder().url(apk.url).header("User-Agent", "LumoLink").build()
        val call = http.newCall(request)
        downloadCall = call
        mutable.value = AppUpdateState.Downloading(release, 0, apk.size)
        download = process.launch {
            try {
                withContext(Dispatchers.IO) { fetch(call, apk, release) }
                mutable.value = AppUpdateState.Ready(release)
            } catch (e: CancellationException) {
                withContext(NonCancellable) {
                    withContext(Dispatchers.IO) { installer.delete() }
                    mutable.value = AppUpdateState.Offered(release)
                }
                throw e
            } catch (e: IOException) {
                mutable.value = AppUpdateState.Failed(release, "下载失败：${e.localizedMessage}")
            } finally {
                downloadCall = null
            }
        }
    }

    private suspend fun fetch(call: Call, apk: UpdateApk, release: AppRelease) {
        if (!cache.isDirectory && !cache.mkdirs()) throw IOException("无法创建更新目录")
        val partial = File(context.cacheDir, "lumolink-update-partial.apk")
        val coroutine = currentCoroutineContext()
        try {
            call.execute().use { response ->
                if (!response.isSuccessful) throw IOException("GitHub 返回 HTTP ${response.code}")
                partial.outputStream().buffered().use { output ->
                    val input = response.body!!.byteStream()
                    val digest = MessageDigest.getInstance("SHA-256")
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE * 4)
                    var size = 0L
                    var published = 0L
                    while (true) {
                        coroutine.ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        size += read
                        if (size > apk.size) throw IOException("安装包大小校验失败")
                        output.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                        if (size - published >= 128 * 1024 || size == apk.size) {
                            published = size
                            mutable.compareAndSetProgress(release, size, apk.size)
                        }
                    }
                    val checksum = digest.digest().joinToString("") { "%02x".format(it) }
                    if (size != apk.size || checksum != apk.digest) throw IOException("安装包校验失败")
                }
            }
            currentCoroutineContext().ensureActive()
            @Suppress("DEPRECATION")
            val archive = context.packageManager.getPackageArchiveInfo(partial.path, 0)
            if (archive?.packageName != context.packageName || archive.versionName != release.version ||
                archive.longVersionCode <= BuildConfig.VERSION_CODE) throw IOException("安装包版本或应用标识不匹配")
            if (!partial.renameTo(installer)) throw IOException("无法保存安装包")
        } catch (e: IOException) {
            coroutine.ensureActive()
            throw e
        } finally {
            partial.delete()
        }
    }

    fun cancel() {
        val current = mutable.value as? AppUpdateState.Downloading ?: return
        mutable.value = AppUpdateState.Cancelling(current.release)
        download?.cancel()
        downloadCall?.cancel()
    }

    fun install(activity: Context) {
        val ready = mutable.value as? AppUpdateState.Ready ?: return
        if (!installer.isFile) {
            mutable.value = AppUpdateState.Failed(ready.release, "安装包已被清理，请重新下载")
            return
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", installer)
        activity.startActivity(OpenFileActivity.intent(activity, uri, APK_MIME))
    }

    companion object {
        private var instance: AppUpdates? = null
        fun get(context: Context): AppUpdates = instance ?: AppUpdates(context.applicationContext).also { instance = it }
    }
}

private fun MutableStateFlow<AppUpdateState>.compareAndSetProgress(release: AppRelease, size: Long, total: Long) {
    val previous = value
    if (previous is AppUpdateState.Downloading) compareAndSet(previous, AppUpdateState.Downloading(release, size, total))
}
