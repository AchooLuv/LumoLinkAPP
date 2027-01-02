package io.github.achooluv.lumolinkapp

import android.app.Application
import android.widget.Toast
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.achooluv.lumolinkapp.data.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.IOException

private fun Exception.description() = when (this) {
    is IOException -> "无法连接服务器，请检查地址、网络和共享状态"
    is org.xmlpull.v1.XmlPullParserException -> "此地址未返回有效的 WebDAV 目录"
    else -> message ?: "操作失败，请重试"
}

data class AppState(
    val servers: List<DavServer> = emptyList(),
    val active: DavServer? = null,
    val light: Boolean = false,
    val connecting: Boolean = false,
    val transferRegistration: Boolean? = null,
    val formError: String? = null,
    val formOpen: Boolean = false,
    val editing: DavServer? = null,
    val scanning: Boolean = false,
    val message: String? = null,
    val images: MediaLibrary = MediaLibrary(),
    val videos: MediaLibrary = MediaLibrary(),
    val imageRoot: String? = null,
    val videoRoot: String? = null,
    val folders: List<DavEntry> = emptyList(),
    val entries: List<DavEntry> = emptyList(),
    val browsing: Boolean = false,
    val browseScope: String? = null,
    val loading: Boolean = false,
    val media: DavEntry? = null,
    val imagePreviews: Map<String, LoadedImage> = emptyMap(),
    val imageSequence: ImageSequence? = null,
    val imageError: String? = null,
    val downloadingImage: Boolean = false,
    val deletingImage: Boolean = false,
    val autoPictureInPicture: Boolean = false,
) {
    val image: LoadedImage? get() = imagePreviews[imageSequence?.selected?.url]
}

class AppViewModel(app: Application) : AndroidViewModel(app) {
    private val store = ServerStore(app)
    private val dav = WebDav()
    private val prefs = app.getSharedPreferences("app_preferences", Application.MODE_PRIVATE)
    private val mutable = MutableStateFlow(AppState(connecting = true, light = prefs.getString("theme", "dark") == "light"))
    val state = mutable.asStateFlow()
    internal val playback = PlaybackConnection(app)
    internal val previews = PreviewCache(app)
    private var current: AppState
        get() = mutable.value
        set(value) { mutable.value = value }
    private var connection: Job? = null
    private var scanner: Job? = null
    private var reader: Job? = null
    private var download: Job? = null
    private var imageDeletion: Job? = null
    private val imageLoads = mutableMapOf<String, Job>()
    private val deletedImages = mutableSetOf<String>()

    init {
        viewModelScope.launch {
            current = withContext(Dispatchers.IO) {
                val servers = store.all()
                AppState(
                    servers = servers,
                    active = servers.find { it.id == store.lastUsedId() },
                    light = prefs.getString("theme", "dark") == "light",
                    autoPictureInPicture = prefs.getBoolean("auto_picture_in_picture", prefs.getBoolean("background_playback", false)),
                )
            }
            current.active?.let { connect(it) }
        }
    }

    fun showForm(server: DavServer? = null) {
        current = current.copy(editing = server, formOpen = true, formError = null)
    }

    fun cancelForm() {
        connection?.cancel()
        current = current.copy(editing = null, formOpen = false, connecting = false, formError = null)
    }

    fun login(name: String, address: String, username: String, password: String) {
        val url = normalizeAddress(address)
        val error = when {
            name.isBlank() -> "请填写连接名称"
            url == null -> "请输入有效的 HTTP 或 HTTPS 服务器地址"
            ':' in username -> "账号不能含有冒号"
            else -> null
        }
        if (error != null || url == null) {
            current = current.copy(formError = error)
            return
        }
        val account = username.trim()
        val existing = profileForLogin(current.servers, current.editing, url, account)
        connect(DavServer(existing?.id ?: ServerStore.newId(), name.trim(), url, account, password), save = true)
    }

    fun connect(server: DavServer, save: Boolean = false) {
        if (current.connecting) return
        current = current.copy(connecting = true, formError = null, message = null)
        connection = viewModelScope.launch {
            try {
                val root = dav.listing(server, server.baseUrl)
                val mountKey = withContext(Dispatchers.Default) { root.mountKey() }
                val cached = previews.cache.read(server, mountKey)
                if (save) withContext(Dispatchers.IO) { store.save(server) }
                store.setLastUsed(server.id)
                scanner?.cancel()
                reader?.cancel()
                cancelImageLoads()
                download?.cancel()
                imageDeletion?.cancel()
                playback.close()
                val sameServer = current.active == server
                if (!sameServer) previews.clear()
                deletedImages.clear()
                val profiles = current.servers.filterNot { it.id == server.id } + server
                current = AppState(profiles, server, current.light, transferRegistration = root.supportsRegistration,
                    images = cached?.first ?: MediaLibrary(), videos = cached?.second ?: MediaLibrary(),
                    scanning = true, autoPictureInPicture = current.autoPictureInPicture,
                    imageRoot = current.imageRoot.takeIf { sameServer }, videoRoot = current.videoRoot.takeIf { sameServer })
                scanner = viewModelScope.launch { scan(server, root, mountKey, cached) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ensureActive()
                val form = current.active == null || current.formOpen
                current = if (form) current.copy(connecting = false, formError = e.description())
                          else current.copy(connecting = false, message = e.description())
            }
        }
    }

    private suspend fun scan(server: DavServer, root: DavListing, mountKey: String, cached: Pair<MediaLibrary, MediaLibrary>?) {
        val mount = root.library?.let { DavEntry(server.name, server.baseUrl, true, 0, "", it) }
        val skipped = withContext(Dispatchers.Default) {
            scanLibrary(root.entries, { dav.list(server, it) }, mount, incremental = cached == null, cached = cached) { images, videos ->
                withContext(Dispatchers.Main.immediate) {
                    current = current.copy(images = images.excluding(deletedImages), videos = videos)
                }
            }
        }
        val warning = if (skipped > 0) "有 $skipped 个目录无法读取" else current.message
        current = current.copy(scanning = false, message = warning,
            imageRoot = current.images.folder(current.imageRoot)?.url,
            videoRoot = current.videos.folder(current.videoRoot)?.url)
        if (skipped == 0 || cached != null) previews.cache.write(server, mountKey, current.images, current.videos)
    }

    fun filterRoot(pictures: Boolean, root: String?) {
        current = if (pictures) current.copy(imageRoot = root) else current.copy(videoRoot = root)
    }

    fun logout() {
        connection?.cancel()
        scanner?.cancel()
        reader?.cancel()
        cancelImageLoads()
        download?.cancel()
        imageDeletion?.cancel()
        playback.close()
        previews.clear()
        deletedImages.clear()
        store.setLastUsed(null)
        current = AppState(servers = current.servers, light = current.light, autoPictureInPicture = current.autoPictureInPicture)
    }

    fun delete(server: DavServer) {
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { store.delete(server.id) }
                if (current.active?.id == server.id) logout()
                previews.cache.invalidate(server)
                current = current.copy(servers = current.servers.filterNot { it.id == server.id })
            } catch (e: Exception) {
                ensureActive()
                notify("无法删除已保存的连接，请重试")
            }
        }
    }

    fun setTheme(light: Boolean) {
        prefs.edit().putString("theme", if (light) "light" else "dark").apply()
        current = current.copy(light = light)
    }

    fun browse(path: List<DavEntry> = emptyList(), scope: String? = current.browseScope) {
        val server = current.active ?: return
        reader?.cancel()
        current = current.copy(loading = true, message = null, browsing = true, browseScope = scope, folders = path, entries = emptyList())
        reader = viewModelScope.launch {
            try {
                val listing = dav.listing(server, path.lastOrNull()?.url ?: server.baseUrl)
                val root = path.firstOrNull()?.library ?: listing.library
                val entries = listing.entries.filter { entry ->
                    (scope == null || ((root == null || root.scope == scope) && matchesLibrary(entry, scope))) &&
                        (!entry.directory || root?.serverFiltered == true || root?.maxDepth?.let { path.size <= it } != false)
                }
                current = current.copy(entries = entries, loading = false)
            } catch (e: Exception) {
                ensureActive()
                current = current.copy(loading = false, message = e.description())
            }
        }
    }

    fun open(entry: DavEntry, source: List<DavEntry> = current.entries) {
        val server = current.active ?: return
        if (entry.directory) return browse(current.folders + entry)
        if (!entry.isMedia && !entry.isImage) {
            current = current.copy(message = "暂不支持此文件类型")
            return
        }
        reader?.cancel()
        if (entry.isImage) {
            playback.close()
            showImage(server, ImageSequence.open(entry, source))
        } else {
            val candidates = if (current.browsing || entry.isAudio) source else current.videos.all
            cancelImageLoads()
            playback.open(server, entry, sameFolderMedia(entry, candidates))
            current = current.copy(media = entry, imagePreviews = emptyMap(), imageSequence = null, imageError = null, message = null)
        }
    }

    private fun showImage(server: DavServer, sequence: ImageSequence) {
        val entry = sequence.selected
        val window = sequence.previewWindow()
        val urls = window.mapTo(mutableSetOf()) { it.url }
        imageLoads.keys.filter { it !in urls }.forEach { imageLoads.remove(it)?.cancel() }
        current = current.copy(media = entry, imageSequence = sequence,
            imagePreviews = current.imagePreviews.filterKeys { it in urls }, imageError = null, message = null)
        for (candidate in window) {
            if (candidate.url in current.imagePreviews || candidate.url in imageLoads) continue
            val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
                try {
                    val preview = dav.readImage(server, candidate, getApplication<Application>().cacheDir)
                    ensureActive()
                    current = current.copy(imagePreviews = current.imagePreviews + (candidate.url to preview))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    ensureActive()
                    if (current.imageSequence?.selected?.url == candidate.url) {
                        current = current.copy(imageError = e.description())
                    }
                } finally {
                    if (imageLoads[candidate.url] === coroutineContext[Job]) imageLoads.remove(candidate.url)
                }
            }
            imageLoads[candidate.url] = job
            job.start()
        }
    }

    private fun cancelImageLoads() {
        val jobs = imageLoads.values.toList()
        imageLoads.clear()
        jobs.forEach { it.cancel() }
    }

    fun selectImage(index: Int, url: String) {
        val server = current.active ?: return
        if (current.deletingImage) return
        val sequence = current.imageSequence ?: return
        if (sequence.selected.url != url) sequence.select(index, url)?.let { showImage(server, it) }
    }

    fun reloadImage() {
        val server = current.active ?: return
        if (!current.deletingImage) current.imageSequence?.let { showImage(server, it) }
    }

    fun downloadImage() {
        val server = current.active ?: return
        val entry = current.imageSequence?.selected ?: return
        if (current.downloadingImage || current.deletingImage) return
        current = current.copy(downloadingImage = true)
        download = viewModelScope.launch {
            try {
                dav.downloadImage(server, entry, getApplication<Application>().contentResolver)
                notify("已保存到下载目录 / LumoLink")
            } catch (e: Exception) {
                ensureActive()
                notify(if (e is IOException) "下载失败，请检查网络和可用存储空间" else e.description())
            } finally {
                if (isActive) current = current.copy(downloadingImage = false)
            }
        }
    }

    fun deleteImage(expectedUrl: String) {
        val server = current.active ?: return
        val sequence = current.imageSequence ?: return
        val entry = sequence.selected
        if (entry.url != expectedUrl || current.deletingImage || current.downloadingImage) return
        current = current.copy(deletingImage = true)
        imageDeletion = viewModelScope.launch {
            try {
                dav.deleteImage(server, entry)
                ensureActive()
                deletedImages.add(entry.url)
                current = current.copy(
                    images = current.images.excluding(setOf(entry.url)),
                    entries = current.entries.filterNot { it.url == entry.url },
                )
                val next = sequence.removeSelected()
                if (next != null) showImage(server, next) else closeMedia()
                notify("图片已从服务器删除")
                previews.cache.invalidate(server, entry)
            } catch (e: Exception) {
                ensureActive()
                notify(if (e is IOException) "无法确认删除结果，请检查网络并刷新列表" else e.description())
            } finally {
                if (isActive) current = current.copy(deletingImage = false)
            }
        }
    }

    private fun closeMedia() {
        reader?.cancel()
        cancelImageLoads()
        playback.close()
        current = current.copy(media = null, imagePreviews = emptyMap(), imageSequence = null, imageError = null)
    }

    private fun notify(message: String) {
        Toast.makeText(getApplication<Application>(), message, Toast.LENGTH_SHORT).show()
    }

    fun back() {
        if (current.deletingImage) return
        reader?.cancel()
        when {
            current.media != null -> closeMedia()
            current.folders.isNotEmpty() -> browse(current.folders.dropLast(1))
            else -> current = current.copy(browsing = false, browseScope = null, entries = emptyList(), message = null, loading = false)
        }
    }

    fun clearError() {
        if (current.formError != null) current = current.copy(formError = null)
    }

    override fun onCleared() {
        playback.close()
        super.onCleared()
    }
}
