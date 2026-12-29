package io.github.achooluv.lumolinkapp

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.sp
import io.github.achooluv.lumolinkapp.data.*
import android.app.UiModeManager
import android.app.PictureInPictureParams
import android.app.PictureInPictureUiState
import android.app.AppOpsManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import android.net.Uri
import android.widget.Toast
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.Role
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.Lifecycle
import kotlinx.coroutines.launch
import kotlin.math.abs

class MainActivity : ComponentActivity() {
    private val model: AppViewModel by viewModels()
    private val transfers by lazy { TransferController.get(this) }
    private var showTransfers by mutableStateOf(false)
    private var shared by mutableStateOf<SharedTransfer?>(null)
    private var pipActive by mutableStateOf(false)
    private var pipTransitioning by mutableStateOf(false)
    private var pipParams: PipParams? = null
    internal val supportsPip: Boolean
        get() = packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)

    private data class PipParams(val autoEnter: Boolean, val aspect: Rational, val source: Rect?) {
        fun build(): PictureInPictureParams = PictureInPictureParams.Builder()
            .setAspectRatio(aspect)
            .setSourceRectHint(source)
            .apply { if (Build.VERSION.SDK_INT >= 31) setAutoEnterEnabled(autoEnter) }
            .build()
    }

    override fun onStart() {
        super.onStart()
        model.playback.setVisible(true)
        val state = model.state.value
        bindTransfers(state.active, state.transferRegistration)
    }

    override fun onStop() {
        // A visible PiP Activity stays started. Once its window is gone, pause as usual.
        model.playback.setVisible(false)
        transfers.bind(null)
        super.onStop()
    }

    internal fun updatePip(autoEnter: Boolean, videoAspect: Float? = null, source: Rect? = null) {
        if (!supportsPip || isFinishing || isDestroyed) return
        val ratio = (videoAspect ?: 16f / 9f).coerceIn(.419f, 2.389f)
        val params = PipParams(autoEnter, Rational((ratio * 10000).toInt(), 10000), source)
        if (params == pipParams) return
        setPictureInPictureParams(params.build())
        pipParams = params
    }

    @Suppress("DEPRECATION")
    private fun isPipAllowed(): Boolean = getSystemService(AppOpsManager::class.java)
        .checkOpNoThrow(AppOpsManager.OPSTR_PICTURE_IN_PICTURE, applicationInfo.uid, packageName) == AppOpsManager.MODE_ALLOWED

    private fun openPipSettings() {
        Toast.makeText(this, "请允许 LumoLink 使用画中画", Toast.LENGTH_LONG).show()
        try {
            startActivity(Intent("android.settings.PICTURE_IN_PICTURE_SETTINGS", Uri.parse("package:$packageName")))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, "请在系统设置中开启画中画权限", Toast.LENGTH_LONG).show()
        }
    }

    internal fun openPip() {
        if (!supportsPip || isInPictureInPictureMode) return
        if (!isPipAllowed()) {
            openPipSettings()
            return
        }
        val params = pipParams ?: return
        if (!enterPictureInPictureMode(params.build())) {
            Toast.makeText(this, "当前无法打开画中画", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (Build.VERSION.SDK_INT < 31 && pipParams?.autoEnter == true && isPipAllowed()) openPip()
    }

    override fun onPictureInPictureUiStateChanged(pipState: PictureInPictureUiState) {
        super.onPictureInPictureUiStateChanged(pipState)
        if (Build.VERSION.SDK_INT >= 35 && pipState.isTransitioningToPip) pipTransitioning = true
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        pipActive = isInPictureInPictureMode
        pipTransitioning = false
        if (pipActive) model.playback.setVisible(true)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        showTransfers = savedInstanceState?.getBoolean("showTransfers") ?: false
        if (savedInstanceState == null || savedInstanceState.getBoolean("pendingShare")) handleShare(intent)
        setContent {
            val s by model.state.collectAsStateWithLifecycle()
            LaunchedEffect(s.active, s.transferRegistration) {
                if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) bindTransfers(s.active, s.transferRegistration)
            }
            LaunchedEffect(s.light) {
                val style = if (s.light) SystemBarStyle.light(0, 0) else SystemBarStyle.dark(0)
                enableEdgeToEdge(style, style)
                if (Build.VERSION.SDK_INT >= 31) {
                    val night = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
                    if ((night == Configuration.UI_MODE_NIGHT_YES) == s.light) {
                        getSystemService(UiModeManager::class.java).setApplicationNightMode(
                            if (s.light) UiModeManager.MODE_NIGHT_NO else UiModeManager.MODE_NIGHT_YES)
                    }
                }
            }
            LumoTheme(s.light, edgeToEdgeContent = !showTransfers && s.media?.isImage == false) {
                val server = s.active
                if (server == null) Login(s, model)
                else key(server.id) {
                    val pager = rememberPagerState { pages.size }
                    if (showTransfers && !pipActive && !pipTransitioning) {
                        TransferScreen(server, transfers, shared, { shared = null },
                            { shared = null; showTransfers = false }, { enabled -> setBackgroundReceive(server, enabled) })
                    } else Home(s, model, pager, pipActive || pipTransitioning) { showTransfers = true }
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("showTransfers", showTransfers)
        outState.putBoolean("pendingShare", shared != null)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShare(intent)
    }

    private fun handleShare(intent: Intent) {
        if (intent.action == TransferNotifications.OPEN_TRANSFERS) showTransfers = true
        SharedTransfer.fromIntent(intent)?.let {
            shared = it
            showTransfers = true
        }
    }

    private fun bindTransfers(server: DavServer?, registration: Boolean?) {
        transfers.bind(server, registration)
        if (server != null && transfers.wantsBackground(server.id)) setBackgroundReceive(server, true)
        else stopService(Intent(this, TransferService::class.java))
    }

    private fun setBackgroundReceive(server: DavServer, enabled: Boolean) {
        transfers.setBackground(server.id, enabled)
        val service = Intent(this, TransferService::class.java).putExtra(TransferService.PROFILE, server.id)
        if (!enabled) stopService(service)
        else try { startForegroundService(service) } catch (_: IllegalStateException) {
            transfers.setBackground(server.id, false)
            Toast.makeText(this, "无法启动后台接收，请在流光打开时重试", Toast.LENGTH_LONG).show()
        }
    }
}

private val pages = listOf("图片" to Icons.Outlined.PhotoLibrary, "视频" to Icons.Outlined.Movie,
    "设置" to Icons.Outlined.Settings)

@Composable
private fun Home(s: AppState, model: AppViewModel, pager: PagerState, inPictureInPicture: Boolean, openTransfers: () -> Unit) {
    val scope = rememberCoroutineScope()
    val server = s.active ?: return
    val imageGrid = key(s.imageRoot) { rememberLazyStaggeredGridState() }
    val videoGrid = key(s.videoRoot) { rememberLazyStaggeredGridState() }
    BackHandler(!s.formOpen && (s.media != null || s.browsing || pager.currentPage != 0)) {
        if (s.media != null || s.browsing) model.back() else scope.launch { pager.animateScrollToPage(0) }
    }
    if (s.formOpen) {
        Login(s, model)
        return
    }
    if (s.media != null) {
        MediaViewer(s, model, inPictureInPicture)
        return
    }
    if (s.browsing) {
        Folders(s, model)
        return
    }
    Box(Modifier.fillMaxSize()) {
        HorizontalPager(state = pager, modifier = Modifier.fillMaxSize(),
            verticalAlignment = Alignment.Top) { page ->
            Column(Modifier.fillMaxSize().padding(horizontal = 18.dp)) {
                if (page == 2) {
                    AccountHeader(s, model)
                    s.message?.let { Text(it, color = p.dangerText, fontSize = 13.sp) }
                    Settings(s, model, openTransfers)
                } else {
                    val pictures = page == 0
                    val library = if (pictures) s.images else s.videos
                    val root = if (pictures) s.imageRoot else s.videoRoot
                    val folder = library.folder(root)
                    val busy = s.scanning || s.connecting
                    FolderHeader(library, folder, busy, onSelect = { model.filterRoot(pictures, it) },
                        onBrowse = { model.browse(scope = if (pictures) "image" else "video") }, onRefresh = { model.connect(server) })
                    s.message?.let { Text(it, color = p.dangerText, fontSize = 13.sp) }
                    val entries = if (root == null) library.all else folder?.items.orEmpty()
                    Library(server, entries, pictures, busy, if (pictures) imageGrid else videoGrid, model.previews) {
                        model.open(it, entries)
                    }
                }
            }
        }
        BottomNavBar(pager, onSelect = { index -> scope.launch { pager.animateScrollToPage(index) } },
            modifier = Modifier.align(Alignment.BottomCenter))
    }
}

@Composable
private fun BottomNavBar(pager: PagerState, onSelect: (Int) -> Unit,
                         modifier: Modifier = Modifier) {
    val page = (pager.currentPage + pager.currentPageOffsetFraction).coerceIn(0f, (pages.size - 1).toFloat())
    Box(modifier.fillMaxWidth().padding(horizontal = 52.dp, vertical = 8.dp)) {
        Surface(modifier = Modifier.align(Alignment.Center).widthIn(max = 344.dp).fillMaxWidth(),
            shape = CircleShape, color = p.panel.copy(alpha = .72f), shadowElevation = 10.dp,
            border = BorderStroke(1.dp, p.line)) {
            BoxWithConstraints(Modifier.fillMaxWidth().padding(4.dp)) {
                val gap = 4.dp
                val itemWidth = (maxWidth - gap * (pages.size - 1)) / pages.size
                Box(Modifier.offset { IntOffset((itemWidth * page + gap * page).roundToPx(), 0) }
                    .width(itemWidth).height(36.dp).clip(CircleShape).spectrum(p))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                    pages.forEachIndexed { index, (label, icon) ->
                        val fraction = (1f - abs(page - index.toFloat())).coerceIn(0f, 1f)
                        val foreground = lerp(p.muted, p.onGradient, fraction)
                        Row(Modifier.weight(1f).height(36.dp).clip(CircleShape)
                            .selectable(pager.currentPage == index, role = Role.Tab) { onSelect(index) },
                            horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                            Icon(icon, null, Modifier.size(18.dp), tint = foreground)
                            Spacer(Modifier.width(5.dp))
                            Text(label, color = foreground, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Settings(s: AppState, model: AppViewModel, openTransfers: () -> Unit) {
    var remove by remember { mutableStateOf<DavServer?>(null) }
    val server = s.active ?: return
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        TransferEntry(openTransfers)
        Panel {
            Section(Icons.Outlined.Palette, "主题")
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                listOf(Night, Day).forEach { theme ->
                    val selected = s.light == theme.light
                    val shape = RoundedCornerShape(10.dp)
                    Row(Modifier.weight(1f).clip(shape).background(theme.bg)
                        .border(1.dp, if (selected) p.accent else p.line, shape)
                        .selectable(selected, role = Role.RadioButton) { model.setTheme(theme.light) }.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Icon(if (theme.light) Icons.Outlined.LightMode else Icons.Outlined.DarkMode, null,
                            Modifier.size(19.dp), tint = theme.cyan)
                        Spacer(Modifier.width(8.dp))
                        Text(if (theme.light) "浅色" else "深色", color = theme.text, fontSize = 14.sp)
                        if (selected) {
                            Spacer(Modifier.weight(1f))
                            Icon(Icons.Outlined.Check, null, Modifier.size(18.dp), tint = theme.cyan)
                        }
                    }
                }
            }
        }
        Panel {
            Section(Icons.Outlined.Storage, "连接与账号")
            s.servers.forEach { item ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).clickable(enabled = !s.connecting) { model.connect(item) }) {
                        Text(item.name, color = if (item.id == server.id) p.cyan else p.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(item.username.ifBlank { "匿名" } + " · " + item.baseUrl, color = p.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (item.id == server.id) {
                        IconButton(enabled = !s.connecting, onClick = { model.connect(item) }) { Icon(Icons.Outlined.Refresh, "重新连接", tint = p.muted) }
                    }
                    IconButton(enabled = !s.connecting, onClick = { model.showForm(item) }) { Icon(Icons.Outlined.Edit, "编辑", tint = p.muted) }
                    IconButton(enabled = !s.connecting, onClick = { remove = item }) { Icon(Icons.Outlined.DeleteOutline, "删除", tint = p.danger) }
                }
            }
            Action("添加连接", Icons.Outlined.Add, Modifier.fillMaxWidth(), enabled = !s.connecting) { model.showForm() }
        }
        VersionCard()
        Action("退出登录", Icons.Outlined.Logout, Modifier.fillMaxWidth(), danger = true, click = model::logout)
        Spacer(Modifier.height(64.dp))
    }
    remove?.let { item ->
        AlertDialog(onDismissRequest = { remove = null }, title = { Text("删除连接？") },
            text = { Text("将移除本机保存的「" + item.name + "」及密码，服务器文件不受影响。") },
            confirmButton = { TextButton(onClick = { remove = null; model.delete(item) }) { Text("删除", color = p.danger) } },
            dismissButton = { TextButton(onClick = { remove = null }) { Text("取消") } })
    }
}

@Composable
private fun Section(icon: ImageVector, title: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(20.dp), tint = p.cyan)
        Spacer(Modifier.width(9.dp))
        Text(title, color = p.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
    }
}
