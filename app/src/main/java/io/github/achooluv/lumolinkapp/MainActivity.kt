package io.github.achooluv.lumolinkapp

import androidx.compose.foundation.*
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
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
            LumoTheme(s.light, edgeToEdgeContent = true) {
                val server = s.active
                if (server == null) Box(Modifier.fillMaxSize().safeDrawingPadding()) { Login(s, model) }
                else key(server.id) {
                    val pager = rememberPagerState { pages.size }
                    AnimatedContent(showTransfers && !pipActive && !pipTransitioning,
                        modifier = Modifier.fillMaxSize(), label = "transfers",
                        transitionSpec = { pageTransition(if (targetState) 1 else -1, pipActive || pipTransitioning) }) { transferPage ->
                        if (transferPage) {
                            Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                                TransferScreen(server, transfers, shared, { shared = null },
                                    { shared = null; showTransfers = false }, { enabled -> setBackgroundReceive(server, enabled) })
                            }
                        } else Home(s, model, pager, pipActive || pipTransitioning) { showTransfers = true }
                    }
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

private fun pageTransition(direction: Int, immediate: Boolean = false): ContentTransform {
    val duration = if (immediate) 0 else 220
    return ContentTransform(
        slideInHorizontally(tween(duration)) { it * direction / 6 } + fadeIn(tween(duration)),
        slideOutHorizontally(tween(duration)) { -it * direction / 6 } + fadeOut(tween(duration)),
        sizeTransform = null)
}

private fun AppState.pageKey(): String = when {
    formOpen -> "form"
    media != null -> if (media.isImage) "image" else "video"
    browsing -> "folders/" + browseScope + "/" + folders.lastOrNull()?.url.orEmpty()
    else -> "home"
}

private fun AppState.pageDepth() = when {
    formOpen -> 1001
    media != null -> 1000
    browsing -> folders.size + 1
    else -> 0
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
private fun Home(s: AppState, model: AppViewModel, pager: PagerState, inPictureInPicture: Boolean, openTransfers: () -> Unit) {
    val scope = rememberCoroutineScope()
    val imageGrid = key(s.imageRoot) { rememberLazyStaggeredGridState() }
    val videoGrid = key(s.videoRoot) { rememberLazyStaggeredGridState() }
    BackHandler(!s.formOpen && (s.media != null || s.browsing || pager.currentPage != 0)) {
        if (s.media != null || s.browsing) model.back() else scope.launch { pager.animateScrollToPage(0) }
    }
    AnimatedContent(s, modifier = Modifier.fillMaxSize(), contentKey = { it.pageKey() }, label = "subpage",
        transitionSpec = { pageTransition(if (targetState.pageDepth() >= initialState.pageDepth()) 1 else -1, inPictureInPicture) }) { state ->
        val videoPage = state.media?.isImage == false && !state.formOpen
        Box(Modifier.fillMaxSize().then(if (videoPage) Modifier else Modifier.safeDrawingPadding())) {
            when {
                state.formOpen -> Login(state, model)
                state.media != null -> MediaViewer(state, model, inPictureInPicture)
                state.browsing -> Folders(state, model)
                else -> HomeLibrary(state, model, pager, imageGrid, videoGrid, openTransfers)
            }
        }
    }
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
private fun HomeLibrary(s: AppState, model: AppViewModel, pager: PagerState,
                        imageGrid: androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridState,
                        videoGrid: androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridState,
                        openTransfers: () -> Unit) {
    val scope = rememberCoroutineScope()
    val server = s.active ?: return
    Box(Modifier.fillMaxSize()) {
        HorizontalPager(state = pager, modifier = Modifier.fillMaxSize(),
            verticalAlignment = Alignment.Top) { page ->
            Column(Modifier.fillMaxSize().padding(horizontal = PageInset)) {
                if (page == 2) {
                    s.message?.let { Text(it, color = p.dangerText, fontSize = 13.sp) }
                    SettingsScreen(s, model, openTransfers)
                } else {
                    val pictures = page == 0
                    val library = if (pictures) s.images else s.videos
                    val root = if (pictures) s.imageRoot else s.videoRoot
                    val folder = library.folder(root)
                    val busy = s.scanning || s.connecting
                    FolderHeader(if (pictures) "图片" else "视频", library, folder,
                        onSelect = { model.filterRoot(pictures, it) },
                        onBrowse = { model.browse(scope = if (pictures) "image" else "video") })
                    s.message?.let { Text(it, color = p.dangerText, fontSize = 13.sp) }
                    val entries = if (root == null) library.all else folder?.items.orEmpty()
                    PullToRefreshBox(isRefreshing = busy, onRefresh = { if (!busy) model.connect(server) }, modifier = Modifier.weight(1f)) {
                        Library(server, entries, pictures, busy, if (pictures) imageGrid else videoGrid, model.previews) {
                            model.open(it, entries)
                        }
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
