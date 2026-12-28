package io.github.achooluv.lumolinkapp

import android.Manifest
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.achooluv.lumolinkapp.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

@Composable
internal fun TransferEntry(onOpen: () -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Surface(Modifier.fillMaxWidth(), shape = shape, color = p.card, border = BorderStroke(1.dp, p.line)) {
        Row(Modifier.clickable(role = Role.Button, onClick = onOpen).padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            TransferGlyph(Icons.Outlined.SwapHoriz)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("文件互传", color = p.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Text("发送文件和剪贴板，查看传输记录", color = p.muted, fontSize = 12.sp)
            }
            Icon(Icons.Outlined.ChevronRight, null, Modifier.size(20.dp), tint = p.muted)
        }
    }
}

@Composable
private fun TransferGlyph(icon: ImageVector) {
    Box(Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)).spectrum(p, soft = true), contentAlignment = Alignment.Center) {
        Icon(icon, null, Modifier.size(20.dp), tint = p.cyan)
    }
}

private enum class RecordFilter(val label: String) { ALL("全部"), INCOMING("收到"), OUTGOING("发出") }

internal data class SharedTransfer(val files: List<Uri> = emptyList(), val text: String? = null) {
    companion object {
        @Suppress("DEPRECATION")
        fun fromIntent(intent: Intent): SharedTransfer? {
            val streams = when (intent.action) {
                Intent.ACTION_SEND -> listOfNotNull(intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
                Intent.ACTION_SEND_MULTIPLE -> intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
                else -> return null
            }
            val files = streams.ifEmpty {
                val clip = intent.clipData
                List(clip?.itemCount ?: 0) { clip!!.getItemAt(it).uri }.filterNotNull()
            }.filter { it.scheme == "content" }
            if (files.isNotEmpty()) return SharedTransfer(files.distinct())
            return intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.takeIf(String::isNotEmpty)
                ?.let { SharedTransfer(text = it) }
        }
    }
}

@Composable
internal fun TransferScreen(
    server: DavServer, controller: TransferController, shared: SharedTransfer?, dismissShare: () -> Unit,
    close: () -> Unit, background: (Boolean) -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val snapshot by controller.state.collectAsStateWithLifecycle()
    val status = snapshot.takeIf { it.profile == server.id } ?: TransferStatus()
    val clipboard = remember(ctx) { ctx.getSystemService(ClipboardManager::class.java) }
    var code by rememberSaveable { mutableStateOf("") }
    var device by rememberSaveable { mutableStateOf(Build.MODEL.take(64)) }
    var scanning by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var filter by rememberSaveable { mutableStateOf(RecordFilter.ALL) }
    var connectionOptions by rememberSaveable { mutableStateOf(false) }
    val notifications = remember(ctx) { ctx.getSystemService(NotificationManager::class.java) }
    var notifyAllowed by remember { mutableStateOf(notifications.areNotificationsEnabled()) }
    var permissionAsked by rememberSaveable { mutableStateOf(false) }
    var cancel by remember { mutableStateOf<TransferItem?>(null) }
    var confirmUnpair by remember { mutableStateOf(false) }
    var confirmClear by remember(server.id) { mutableStateOf(false) }
    var clearing by remember { mutableStateOf(false) }
    val hasFinished = remember(status.records) { status.records.any { it.acknowledged } }
    fun tell(message: String) = Toast.makeText(ctx, message, Toast.LENGTH_SHORT).show()
    val askNotify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        notifyAllowed = allowed
        permissionAsked = true
    }
    val notificationSettings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        notifyAllowed = notifications.areNotificationsEnabled()
    }
    fun enableNotifications() {
        if (Build.VERSION.SDK_INT >= 33 && !permissionAsked &&
            ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            askNotify.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else notificationSettings.launch(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName))
    }
    val pickFiles = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { files ->
        if (files.size > MAX_TRANSFER_BATCH) tell("每批最多发送 1000 个文件")
        else if (files.isNotEmpty()) controller.stage(server, files)
    }
    fun setCode(value: String) {
        val found = value.trim().removePrefix("lumolink:transfer:")
        if (found.matches(Regex("[a-fA-F0-9]{64}"))) {
            code = found.lowercase()
            error = null
        } else error = "没有识别到文件互传配对码"
        scanning = false
    }
    val pickCode = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) scope.launch {
            try { setCode(withContext(Dispatchers.IO) { readCode(ctx, uri) }) }
            catch (_: Exception) { ensureActive(); error = "未能识别图片中的配对码" }
        }
    }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) scanning = true else tell("可从相册识别二维码，或手动输入配对码")
    }
    if (scanning) {
        CameraScan(::setCode, { scanning = false; pickCode.launch("image/*") }, { scanning = false },
            "扫码配对", "请对准电脑端文件互传的二维码")
        return
    }
    BackHandler(onBack = close)
    Column(Modifier.fillMaxSize().padding(horizontal = 18.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = close) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "返回", tint = p.text) }
            Text("文件互传", color = p.text, fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
        }
        val known = remember(status.records) { status.records.filter { it.incoming }.mapTo(hashSetOf()) { it.id } }
        val records = remember(status.records, status.received, filter) {
            (status.records + status.received.filter { it.id !in known }).filter {
                filter == RecordFilter.ALL || it.incoming == (filter == RecordFilter.INCOMING)
            }
        }
        val date = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 4.dp, bottom = 20.dp)) {
            item {
                Panel {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        TransferGlyph(Icons.Outlined.Computer)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(server.name, color = p.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(when {
                                status.online -> "已连接"
                                status.paired -> "电脑离线 · 发送内容会排队"
                                status.registering -> "正在建立连接…"
                                else -> "互传未连接"
                            }, color = if (status.online) p.cyan else p.muted, fontSize = 12.sp)
                        }
                        if (status.paired) IconButton(onClick = { connectionOptions = !connectionOptions }) {
                            Icon(Icons.Outlined.Settings, "互传连接设置", tint = p.muted)
                        }
                    }
                    if (!status.paired && status.automatic && !status.registering) {
                        Action("连接设备", Icons.Outlined.Link, enabled = !busy) {
                            scope.launch {
                                busy = true
                                error = null
                                try { controller.resumeRegistration(server) }
                                catch (_: Exception) { ensureActive(); error = "连接失败，请确认电脑在线且 WebDAV 账号有效" }
                                finally { busy = false }
                            }
                        }
                    } else if (!status.paired && !status.automatic && status.profile == server.id) {
                        Text("新版电脑端支持自动连接。旧版可在电脑端生成配对码。", color = p.muted, fontSize = 13.sp)
                        OutlinedTextField(device, { device = it.take(64) }, Modifier.fillMaxWidth(),
                            label = { Text("此设备的名称") }, singleLine = true)
                        OutlinedTextField(code, { code = it.trim().removePrefix("lumolink:transfer:").lowercase().take(64) },
                            Modifier.fillMaxWidth(), label = { Text("配对码") }, singleLine = true)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Action("扫一扫", Icons.Outlined.QrCodeScanner, Modifier.weight(1f), enabled = !busy) {
                                if (ctx.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) scanning = true
                                else camera.launch(Manifest.permission.CAMERA)
                            }
                            Action("配对", Icons.Outlined.Link, Modifier.weight(1f), primary = true,
                                enabled = !busy && code.matches(Regex("[a-f0-9]{64}")) && device.isNotBlank()) {
                                scope.launch {
                                    busy = true
                                    error = null
                                    try { controller.pair(server, code, device); code = "" }
                                    catch (e: Exception) {
                                        ensureActive()
                                        error = if (e is TransferHttpError && e.status == 401) "配对码已失效，请在电脑端重新生成"
                                            else "配对失败，请确认电脑端 WebDAV 已开启且地址可访问"
                                    } finally { busy = false }
                                }
                            }
                        }
                        TextButton(onClick = { pickCode.launch("image/*") }, enabled = !busy) { Text("从相册识别") }
                    } else if (status.paired) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Column(Modifier.weight(1f)) {
                                Text("后台接收", color = p.text, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                                Text("切换应用或锁屏后继续接收", color = p.muted, fontSize = 12.sp)
                            }
                            Switch(
                                checked = status.background,
                                onCheckedChange = {
                                    background(it)
                                    if (it && !notifyAllowed) enableNotifications()
                                },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = p.onGradient,
                                    checkedTrackColor = p.cyan,
                                    uncheckedThumbColor = p.muted,
                                    uncheckedTrackColor = p.button,
                                    uncheckedBorderColor = p.line,
                                ),
                            )
                        }
                        if (connectionOptions) {
                            if (!notifyAllowed) TextButton(onClick = ::enableNotifications) { Text("开启传输通知") }
                            TextButton(onClick = { confirmUnpair = true }) { Text("断开互传", color = p.dangerText) }
                        }
                    }
                    (error ?: status.problem)?.let { Text(it, color = p.dangerText, fontSize = 13.sp) }
                }
            }
            if (shared != null) item {
                Spacer(Modifier.height(12.dp))
                Panel {
                    Text("系统分享", color = p.text, fontWeight = FontWeight.SemiBold)
                    Text(shared.text?.take(180) ?: "已选择 %s 个文件".format(shared.files.size), color = p.muted, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    if (!status.paired) Text("建立互传连接后可以发送。", color = p.muted, fontSize = 12.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Action("取消", Icons.Outlined.Close, Modifier.weight(1f), click = dismissShare)
                        Action("发送", Icons.AutoMirrored.Outlined.Send, Modifier.weight(1f), primary = true,
                            enabled = status.paired && !status.staging) {
                            when {
                                shared.files.size > MAX_TRANSFER_BATCH -> tell("每批最多发送 1000 个文件")
                                (shared.text?.encodeToByteArray()?.size ?: 0) > MAX_TRANSFER_TEXT -> tell("文本最多支持 1 MiB")
                                else -> { controller.stage(server, shared.files, shared.text); dismissShare() }
                            }
                        }
                    }
                }
            }
            if (status.paired && shared == null) item {
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Action("选择文件", Icons.Outlined.FolderOpen, Modifier.weight(1f), primary = true, enabled = !status.staging) {
                        pickFiles.launch(arrayOf("*/*"))
                    }
                    Action("发送剪贴板", Icons.Outlined.ContentPaste, Modifier.weight(1f), enabled = !status.staging) {
                        val text = clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.let { it.text?.toString() ?: it.uri?.toString() }
                        when {
                            text.isNullOrEmpty() -> tell("剪贴板中没有文本或链接")
                            text.encodeToByteArray().size > MAX_TRANSFER_TEXT -> tell("文本最多支持 1 MiB")
                            else -> controller.stage(server, emptyList(), text)
                        }
                    }
                }
            }
            if (status.staging) item { Text("正在准备发送文件…", Modifier.padding(top = 8.dp), color = p.muted, fontSize = 12.sp) }
            item {
                Column(Modifier.fillMaxWidth().padding(top = 22.dp, bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                        Column(Modifier.weight(1f)) {
                            Text("传输记录", color = p.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                            Text("文件保存到 下载/LumoLink", color = p.muted, fontSize = 12.sp)
                        }
                        if (status.errors.isNotEmpty() && status.paired) TextButton(onClick = controller::retry) { Text("重试") }
                        TextButton(onClick = { confirmClear = true }, enabled = hasFinished && !clearing) {
                            Text("清空记录", color = if (hasFinished && !clearing) p.muted else p.muted.copy(alpha = 0.5f))
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        RecordFilter.entries.forEach { option ->
                            val selected = filter == option
                            Box(Modifier.clip(CircleShape).background(if (selected) p.button else p.bg.copy(alpha = 0f))
                                .selectable(selected, role = Role.Tab) { filter = option }.heightIn(min = 38.dp)
                                .padding(horizontal = 14.dp), contentAlignment = Alignment.Center) {
                                Text(option.label, color = if (selected) p.cyan else p.muted, fontSize = 13.sp)
                            }
                        }
                    }
                }
            }
            if (records.isEmpty()) item {
                Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), color = p.card, border = BorderStroke(1.dp, p.line)) {
                    Box(Modifier.padding(22.dp), contentAlignment = Alignment.Center) {
                        Text(when (filter) {
                            RecordFilter.ALL -> "还没有传输记录"
                            RecordFilter.INCOMING -> "还没有收到内容"
                            RecordFilter.OUTGOING -> "还没有发送内容"
                        }, color = p.muted, fontSize = 13.sp)
                    }
                }
            }
            itemsIndexed(records, key = { _, item -> item.incoming.toString() + "/" + item.id }) { index, item ->
                val percent = status.active[item.id]
                val problem = status.errors[item.id]
                TransferRecordRow(item, percent, problem, index == 0, index == records.lastIndex, date) {
                    if (item.incoming && item.acknowledged && item.kind == "text") {
                        IconButton(onClick = {
                            scope.launch {
                                try {
                                    clipboard.setPrimaryClip(ClipData.newPlainText("流光", withContext(Dispatchers.IO) { controller.text(item) }))
                                    if (Build.VERSION.SDK_INT < 33) tell("已复制")
                                }
                                catch (_: Exception) { ensureActive(); tell("无法读取这条文本") }
                            }
                        }) { Icon(Icons.Outlined.ContentCopy, "复制文本", tint = p.cyan, modifier = Modifier.size(19.dp)) }
                    } else if (item.saved != null && item.acknowledged) {
                        IconButton(onClick = {
                            try { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(item.saved)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
                            catch (_: ActivityNotFoundException) { tell("请在系统文件管理器的 下载/LumoLink 中查看") }
                            catch (_: SecurityException) { tell("文件已移走或无法访问") }
                        }) { Icon(Icons.AutoMirrored.Outlined.OpenInNew, "打开文件", tint = p.cyan, modifier = Modifier.size(19.dp)) }
                    } else if (!item.incoming && !item.acknowledged && percent == null) {
                        IconButton(onClick = { cancel = item }) { Icon(Icons.Outlined.Close, "取消发送", tint = p.muted, modifier = Modifier.size(19.dp)) }
                    }
                }
            }
        }
    }
    cancel?.let { item -> AlertDialog(onDismissRequest = { cancel = null }, title = { Text("取消本批发送？") },
        text = { Text("已送达的内容会保留。") }, dismissButton = { TextButton(onClick = { cancel = null }) { Text("返回") } },
        confirmButton = { TextButton(onClick = { controller.cancelBatch(item); cancel = null }) { Text("取消发送") } }) }
    if (confirmClear) AlertDialog(onDismissRequest = { if (!clearing) confirmClear = false },
        title = { Text("清空传输记录？") },
        text = { Text("将清空此连接下已完成的记录。进行中或待发送的任务、已保存的文件都会保留。") },
        dismissButton = { TextButton(onClick = { confirmClear = false }, enabled = !clearing) { Text("返回") } },
        confirmButton = { TextButton(onClick = {
            scope.launch {
                clearing = true
                try {
                    controller.clearHistory(server.id)
                    confirmClear = false
                    tell("传输记录已清空")
                } catch (_: Exception) { ensureActive(); tell("无法清空传输记录，请重试") }
                finally { clearing = false }
            }
        }, enabled = !clearing) { Text("清空记录", color = p.dangerText) } })
    if (confirmUnpair) AlertDialog(onDismissRequest = { confirmUnpair = false }, title = { Text("断开互传？") },
        text = { Text("将停止后台接收。电脑在线时，也会移除对应设备和「发送到」快捷方式。") },
        dismissButton = { TextButton(onClick = { confirmUnpair = false }) { Text("返回") } },
        confirmButton = { TextButton(onClick = {
            confirmUnpair = false
            scope.launch {
                busy = true
                background(false)
                try {
                    if (!controller.unpair(server)) tell("已从手机取消配对，请在电脑端移除此设备")
                } catch (_: Exception) { ensureActive(); tell("取消配对失败，请重试") }
                finally { busy = false }
            }
        }) { Text("断开互传", color = p.dangerText) } })
}

@Composable
private fun TransferRecordRow(item: TransferItem, percent: Int?, problem: String?, first: Boolean, last: Boolean,
                              date: DateFormat, action: @Composable () -> Unit) {
    val top = if (first) 14.dp else 0.dp
    val bottom = if (last) 14.dp else 0.dp
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(top, top, bottom, bottom), color = p.card) {
        Column {
            if (!first) HorizontalDivider(Modifier.padding(horizontal = 12.dp), color = p.line)
            Row(Modifier.heightIn(min = 65.dp).padding(start = 12.dp, end = 5.dp, top = 7.dp, bottom = 7.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TransferGlyph(if (item.incoming) Icons.Outlined.Download else Icons.Outlined.Upload)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(item.name, color = p.text, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        fontWeight = FontWeight.Medium)
                    val detail = remember(item.size, item.created, date) { transferSize(item.size) + " · " + date.format(Date(item.created)) }
                    Text(detail, color = p.muted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val label = when {
                        item.acknowledged -> if (item.incoming) "已接收" else "已发送"
                        percent != null -> (if (item.incoming) "接收" else "发送") + "中 · $percent%"
                        problem != null -> "等待重试 · $problem"
                        item.incoming -> "等待接收"
                        else -> "等待发送"
                    }
                    Text(label, color = when {
                        problem != null -> p.dangerText
                        item.acknowledged || percent != null -> p.cyan
                        else -> p.muted
                    }, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                action()
            }
            if (percent != null) LinearProgressIndicator(progress = { percent.coerceIn(0, 100) / 100f },
                modifier = Modifier.fillMaxWidth().padding(start = 58.dp, end = 14.dp, bottom = 6.dp).height(3.dp).clip(CircleShape),
                color = p.cyan, trackColor = p.line, drawStopIndicator = {})
        }
    }
}

private fun transferSize(size: Long): String = when {
    size < 1024 -> "$size B"
    size < 1024L * 1024 -> "%.1f KB".format(size / 1024.0)
    size < 1024L * 1024 * 1024 -> "%.1f MB".format(size / (1024.0 * 1024))
    else -> "%.2f GB".format(size / (1024.0 * 1024 * 1024))
}
