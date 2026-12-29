package io.github.achooluv.lumolinkapp

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteException
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.provider.MediaStore
import androidx.core.app.NotificationCompat
import io.github.achooluv.lumolinkapp.data.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.IOException
import java.util.UUID

internal data class TransferStatus(
    val profile: String? = null,
    val paired: Boolean = false,
    val registering: Boolean = false,
    val automatic: Boolean = false,
    val online: Boolean = false,
    val background: Boolean = false,
    val running: Boolean = false,
    val staging: Boolean = false,
    val active: Map<String, Int> = emptyMap(),
    val errors: Map<String, String> = emptyMap(),
    val records: List<TransferItem> = emptyList(),
    val received: List<TransferItem> = emptyList(),
    val problem: String? = null,
)

internal class TransferController private constructor(private val context: Context) {
    private val prefs = context.getSharedPreferences("file_transfer", Context.MODE_PRIVATE)
    private val ledger = TransferLedger(context)
    private val store = ServerStore(context)
    private val api = TransferApi()
    private val jobs = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val outgoing = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
    private val mutable = MutableStateFlow(TransferStatus())
    val state = mutable.asStateFlow()
    private var connection: Job? = null
    private var foreground: DavServer? = null
    private var foregroundRegistration: Boolean? = null
    private var serviceOwner: DavServer? = null
    private val sendLock = Mutex()
    private val historyLock = Any()
    private var owner: DavServer? = null
    private var ownerRegistration: Boolean? = null
    private var stagingJob: Job? = null

    fun wantsBackground(profile: String) = prefs.getBoolean("background_$profile", false)
    fun setBackground(profile: String, enabled: Boolean) {
        prefs.edit().putBoolean("background_$profile", enabled).apply()
        mutable.update { if (it.profile == profile) it.copy(background = enabled) else it }
    }

    @Synchronized fun bind(server: DavServer?, registration: Boolean? = null) {
        foreground = server
        foregroundRegistration = registration
        updateConnection()
    }

    @Synchronized fun service(enabled: Boolean, profile: String? = null) {
        serviceOwner = if (enabled) store.all().firstOrNull { it.id == profile } else null
        updateConnection()
        mutable.update { it.copy(running = serviceOwner?.id == it.profile && serviceOwner != null) }
    }

    @Synchronized private fun updateConnection(force: Boolean = false) {
        val next = foreground ?: serviceOwner
        val registration = if (foreground != null) foregroundRegistration else ownerRegistration.takeIf { next == owner }
        if (next == owner && (registration == ownerRegistration || registration == null) && !force) return
        val previous = connection
        previous?.cancel()
        owner = next
        ownerRegistration = registration
        if (next == null) {
            // Preserve the last visible list while the Activity is stopped.
            mutable.update { it.copy(online = false, active = emptyMap()) }
            connection = null
            return
        }
        mutable.value = TransferStatus(profile = next.id, background = wantsBackground(next.id), running = serviceOwner?.id == next.id,
            staging = stagingJob?.isActive == true)
        connection = jobs.launch {
            previous?.join()
            try {
                synchronized(historyLock) { publishHistory(next.id) }
                val saved = store.transferToken(next)
                val automatic = registration == true || (saved != null && saved == store.registrationToken(next))
                update(next.id) { it.copy(automatic = automatic) }
                val token = saved ?: if (automatic && registrationBlocked(next)) {
                    update(next.id) { it.copy(problem = "互传已断开，可手动重新连接") }
                    null
                } else if (registration == true) register(next) else null
                update(next.id) { it.copy(paired = token != null) }
                if (token != null) coroutineScope {
                    val sender = launch { sendLoop(next, token) }
                    try { receiveLoop(next, token) } finally { sender.cancel() }
                }
            } catch (_: SQLiteException) {
                update(next.id) { it.copy(paired = false, online = false, problem = "无法读取传输记录，请重新连接") }
            }
        }
    }

    fun reconnect() = synchronized(this) { updateConnection(force = true) }

    private fun registrationKey(server: DavServer) = "registration_paused_" + server.id
    private fun registrationIdentity(server: DavServer) = server.baseUrl + "\n" + server.username
    private fun registrationBlocked(server: DavServer) =
        prefs.getString(registrationKey(server), null) == registrationIdentity(server)

    private fun blockRegistration(server: DavServer) {
        prefs.edit().putString(registrationKey(server), registrationIdentity(server)).apply()
    }

    private fun registrationToken(server: DavServer): String = store.registrationToken(server)
        ?: newRegistrationToken().also { store.saveRegistrationToken(server, it) }

    private fun newRegistrationToken(): String = ByteArray(32).also(java.security.SecureRandom()::nextBytes)
        .joinToString("") { "%02x".format(it) }

    private suspend fun register(server: DavServer): String? {
        update(server.id) { it.copy(registering = true) }
        var delayMs = 1000L
        try {
            val token = registrationToken(server)
            while (currentCoroutineContext().isActive) {
                try {
                    api.register(server, token, Build.MODEL.ifBlank { "Android" })
                    store.saveTransferToken(server, token)
                    update(server.id) { it.copy(problem = null) }
                    return token
                } catch (e: TransferHttpError) {
                    if (e.status == 403) blockRegistration(server)
                    if (e.status in 400..499) {
                        update(server.id) { it.copy(problem = if (e.status == 403) "电脑已断开此设备" else "无法建立互传连接，请刷新 WebDAV 或重试") }
                        return null
                    }
                } catch (_: IOException) { /* Retry temporary network failures. */ }
                update(server.id) { it.copy(problem = "等待电脑连接") }
                delay(delayMs)
                delayMs = (delayMs * 2).coerceAtMost(15_000)
            }
            return null
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            update(server.id) { it.copy(problem = "无法保存互传设备信息") }
            return null
        } finally {
            update(server.id) { it.copy(registering = false) }
        }
    }

    suspend fun resumeRegistration(server: DavServer) = withContext(Dispatchers.IO) {
        var token = registrationToken(server)
        try {
            withTimeoutOrNull(7000) { api.register(server, token, Build.MODEL.ifBlank { "Android" }); true }
                ?: throw IOException("连接超时")
        } catch (e: TransferHttpError) {
            if (e.status != 403) throw e
            token = newRegistrationToken()
            store.saveRegistrationToken(server, token)
            withTimeoutOrNull(7000) { api.register(server, token, Build.MODEL.ifBlank { "Android" }); true }
                ?: throw IOException("连接超时")
        }
        store.saveTransferToken(server, token)
        prefs.edit().remove(registrationKey(server)).apply()
        reconnect()
    }

    suspend fun pair(server: DavServer, code: String, name: String) = withContext(Dispatchers.IO) {
        val token = api.pair(server, code.trim(), name.trim())
        store.saveTransferToken(server, token)
        reconnect()
    }

    suspend fun unpair(server: DavServer): Boolean = withContext(Dispatchers.IO) {
        blockRegistration(server)
        val token = store.transferToken(server)
        val removed = if (token == null) true else try {
            withTimeout(6000) { api.unpair(server, token) }
            true
        } catch (_: TimeoutCancellationException) { false }
        catch (e: CancellationException) { throw e }
        catch (_: IOException) { false }
        store.saveTransferToken(server, null)
        setBackground(server.id, false)
        reconnect()
        removed
    }

    private inline fun update(profile: String, change: (TransferStatus) -> TransferStatus) {
        mutable.update { if (it.profile == profile) change(it) else it }
    }

    private fun payload(id: String) = File(File(context.filesDir, "transfers"), id)
    private fun acknowledge(item: TransferItem) = synchronized(historyLock) {
        ledger.save(item.copy(acknowledged = true))
        if (item.incoming) update(item.profile) { it.copy(received = it.received.filterNot { row -> row.id == item.id }) }
        else payload(item.id).delete()
        publishHistory(item.profile)
    }

    suspend fun clearHistory(profile: String) = withContext(Dispatchers.IO) {
        synchronized(historyLock) {
            ledger.clear(profile)
            publishHistory(profile)
        }
    }

    private fun publishHistory(profile: String) {
        val records = ledger.visible(profile)
        update(profile) { it.copy(records = records) }
    }

    @Synchronized fun stage(server: DavServer, uris: List<Uri>, text: String? = null) {
        if (stagingJob?.isActive == true) return
        if ((uris.isEmpty() == (text == null)) || uris.size > MAX_TRANSFER_BATCH) return
        update(server.id) { it.copy(staging = true, problem = null) }
        stagingJob = jobs.launch {
            val items = mutableListOf<TransferItem>()
            val created = mutableListOf<File>()
            val batch = UUID.randomUUID().toString()
            val count = uris.size.coerceAtLeast(1)
            var staged = false
            try {
                val directory = File(context.filesDir, "transfers")
                check(directory.mkdirs() || directory.isDirectory) { "无法创建传输目录" }
                repeat(count) { index ->
                    val id = UUID.randomUUID().toString()
                    val file = File(directory, id)
                    created += file
                    val name: String
                    val size: Long
                    if (text != null) {
                        val bytes = text.encodeToByteArray()
                        require(bytes.size in 1..MAX_TRANSFER_TEXT) { "文本最多支持 1 MiB" }
                        file.writeBytes(bytes)
                        size = bytes.size.toLong()
                        name = "剪贴板文本"
                    } else {
                        val uri = uris[index]
                        require(uri.scheme == ContentResolverScheme) { "无法读取该分享来源" }
                        val input = context.contentResolver.openInputStream(uri) ?: throw IOException("无法读取分享文件")
                        size = input.use { file.outputStream().use(it::copyTo) }
                        name = transferName(context.contentResolver, uri)
                    }
                    items += TransferItem(id, server.id, batch, if (text == null) "file" else "text", name,
                        size, count, false, System.currentTimeMillis())
                }
                synchronized(historyLock) {
                    ledger.stage(items)
                    staged = true
                    outgoing.trySend(Unit)
                    publishHistory(server.id)
                }
            } catch (e: Exception) {
                if (!staged) created.forEach(File::delete)
                if (e is CancellationException) throw e
                val message = if (staged) "已加入发送队列，暂时无法读取传输记录" else e.message ?: "无法加入发送队列"
                update(server.id) { it.copy(problem = message) }
            } finally { update(server.id) { it.copy(staging = false) } }
        }
    }

    fun cancelBatch(item: TransferItem) {
        jobs.launch {
            sendLock.withLock {
                val removed = try {
                    synchronized(historyLock) {
                        val pending = ledger.cancelBatch(item)
                        val ids = pending.mapTo(hashSetOf()) { it.id }
                        update(item.profile) { status ->
                            status.copy(errors = status.errors - ids,
                                records = status.records.filterNot { it.id in ids && !it.incoming })
                        }
                        pending
                    }
                } catch (_: SQLiteException) {
                    update(item.profile) { it.copy(problem = "无法取消这批发送") }
                    return@withLock
                }
                removed.forEach { payload(it.id).delete() }
            }
        }
    }

    fun text(item: TransferItem): String = payload(item.id).readText()

    private fun progress(item: TransferItem, value: Long) {
        val percent = if (item.size == 0L) 100 else ((value.toDouble() / item.size) * 100).toInt().coerceIn(0, 100)
        update(item.profile) { if (it.active[item.id] == percent) it else it.copy(active = it.active + (item.id to percent)) }
    }

    private fun active(item: TransferItem, value: Boolean) = update(item.profile) {
        if (value) it.copy(active = it.active + (item.id to 0), errors = it.errors - item.id)
        else it.copy(active = it.active - item.id)
    }

    private fun transferError(item: TransferItem, error: Exception) = update(item.profile) {
        it.copy(errors = it.errors + (item.id to (error.message ?: "传输失败，将自动重试")))
    }

    private suspend fun sendLoop(server: DavServer, token: String) {
        var backoff = 1000L
        while (currentCoroutineContext().isActive) {
            val next = ledger.next(server.id)
            if (next == null) {
                outgoing.receive()
                continue
            }
            try {
                sendLock.withLock {
                    if (ledger.read(next)?.acknowledged == false) {
                        active(next, true)
                        try {
                            api.send(server, token, next, payload(next.id)) { progress(next, it) }
                            acknowledge(next)
                            complete(next)
                        } finally { active(next, false) }
                    }
                }
                backoff = 1000
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                transferError(next, e)
                if ((e as? TransferHttpError)?.status == 401) return
                delay(backoff)
                backoff = (backoff * 2).coerceAtMost(15_000)
            }
        }
    }

    private suspend fun receiveLoop(server: DavServer, token: String) {
        var backoff = 1000L
        val retryAt = mutableMapOf<String, Long>()
        while (currentCoroutineContext().isActive) {
            try {
                val items = api.pending(server, token, immediate = !state.value.online)
                synchronized(historyLock) {
                    val pending = items.filterNot(ledger::isAcknowledged)
                    update(server.id) { it.copy(online = true, problem = null, received = pending) }
                }
                var attempted = false
                for (item in items) {
                    if ((retryAt[item.id] ?: 0) > android.os.SystemClock.elapsedRealtime()) continue
                    attempted = true
                    active(item, true)
                    try {
                        val stored = ledger.read(item) ?: withReceiveWakeLock { saveIncoming(server, token, item) }
                        api.ack(server, token, item.id)
                        if (!stored.acknowledged) {
                            acknowledge(stored)
                            complete(stored)
                        }
                        retryAt.remove(item.id)
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) {
                        if ((e as? TransferHttpError)?.status == 401) throw e
                        if ((e as? TransferHttpError)?.status != 404) {
                            transferError(item, e)
                            retryAt[item.id] = android.os.SystemClock.elapsedRealtime() + 5000
                        }
                    } finally { active(item, false) }
                }
                if (!attempted && items.isNotEmpty()) delay(1000)
                if (retryAt.isNotEmpty()) retryAt.keys.retainAll(items.mapTo(hashSetOf()) { it.id })
                backoff = 1000
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if ((e as? TransferHttpError)?.status == 401) {
                    blockRegistration(server)
                    store.saveTransferToken(server, null)
                    setBackground(server.id, false)
                    synchronized(this) {
                        if (serviceOwner?.id == server.id) context.stopService(Intent(context, TransferService::class.java))
                    }
                    update(server.id) { it.copy(online = false, paired = false, received = emptyList(),
                        problem = "电脑已断开此设备") }
                    return
                }
                update(server.id) { it.copy(online = false) }
                delay(backoff)
                backoff = (backoff * 2).coerceAtMost(15_000)
            }
        }
    }

    private suspend fun <T> withReceiveWakeLock(block: suspend () -> T): T {
        val lock = context.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "LumoLink:ReceiveFile")
        lock.acquire(30 * 60_000L)
        return try { block() } finally { if (lock.isHeld) lock.release() }
    }

    private suspend fun saveIncoming(server: DavServer, token: String, item: TransferItem): TransferItem {
        if (item.kind == "text") {
            val path = payload(item.id)
            check(path.parentFile!!.mkdirs() || path.parentFile!!.isDirectory)
            var stored = false
            try {
                path.outputStream().use { stream ->
                    api.receive(server, token, item, stream) { progress(item, it) }
                    stream.fd.sync()
                }
                ledger.save(item)
                stored = true
                return item
            } finally { if (!stored) path.delete() }
        }
        val resolver = context.contentResolver
        val name = item.name.replace(Regex("[\\p{Cntrl}\\\\/:*?\"<>|]"), "_").trim(' ', '.').ifEmpty { "文件" }
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, fileMime(name))
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/LumoLink")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: throw IOException("无法创建下载文件")
        var stored = false
        try {
            val descriptor = resolver.openFileDescriptor(uri, "w") ?: throw IOException("无法打开下载文件")
            android.os.ParcelFileDescriptor.AutoCloseOutputStream(descriptor).use {
                api.receive(server, token, item, it) { size -> progress(item, size) }
                it.fd.sync()
            }
            check(resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null) == 1) { "无法保存下载文件" }
            val result = item.copy(saved = uri.toString())
            ledger.save(result)
            stored = true
            return result
        } finally { if (!stored) resolver.delete(uri, null, null) }
    }

    private fun complete(item: TransferItem) {
        if (ledger.batchComplete(item)) TransferNotifications.completed(context, item)
    }

    companion object {
        private const val ContentResolverScheme = "content"
        @Volatile private var instance: TransferController? = null
        fun get(context: Context): TransferController = instance ?: synchronized(this) {
            instance ?: TransferController(context.applicationContext).also { instance = it }
        }
    }
}

internal object TransferNotifications {
    const val SERVICE_ID = 9420
    private const val BACKGROUND = "transfer_background"
    private const val COMPLETED = "transfer_completed"

    private fun manager(context: Context) = context.getSystemService(NotificationManager::class.java)
    private fun channels(context: Context) {
        manager(context).createNotificationChannel(NotificationChannel(BACKGROUND, "文件互传 · 后台接收", NotificationManager.IMPORTANCE_LOW))
        manager(context).createNotificationChannel(NotificationChannel(COMPLETED, "文件互传 · 传输完成", NotificationManager.IMPORTANCE_DEFAULT))
    }
    private fun open(context: Context) = PendingIntent.getActivity(context, 9419,
        Intent(context, MainActivity::class.java).setAction(OPEN_TRANSFERS).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    fun service(context: Context): Notification {
        channels(context)
        val stop = PendingIntent.getService(context, SERVICE_ID,
            Intent(context, TransferService::class.java).setAction(TransferService.STOP), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(context, BACKGROUND).setSmallIcon(android.R.drawable.stat_sys_download)
            .setSubText("后台接收已开启").setContentText("等待已配对的电脑发送文件").setShowWhen(false)
            .setOngoing(true).setSilent(true).setContentIntent(open(context))
            .addAction(0, "关闭后台接收", stop).build()
    }

    fun completed(context: Context, item: TransferItem) {
        if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
            != android.content.pm.PackageManager.PERMISSION_GRANTED) return
        channels(context)
        val id = item.batch.hashCode()
        val title = if (item.incoming) "接收完成" else "发送完成"
        val body = when {
            item.count == 1 -> item.name
            item.incoming -> "${item.count} 项已保存"
            else -> "${item.count} 项已发送"
        }
        val target = item.saved?.takeIf { item.count == 1 }?.let {
            PendingIntent.getActivity(context, id, OpenFileActivity.intent(context, Uri.parse(it), fileMime(item.name)),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        } ?: open(context)
        manager(context).notify(id, NotificationCompat.Builder(context, COMPLETED)
            .setSmallIcon(android.R.drawable.stat_sys_download_done).setContentTitle(title)
            .setContentText(body).setAutoCancel(true).setContentIntent(target).build())
    }

    const val OPEN_TRANSFERS = "io.github.achooluv.lumolinkapp.OPEN_TRANSFERS"
}
