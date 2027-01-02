package io.github.achooluv.lumolinkapp

import android.content.pm.ActivityInfo
import android.graphics.Rect
import android.text.format.Formatter
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.achooluv.lumolinkapp.data.DavEntry
import io.github.achooluv.lumolinkapp.data.DavServer
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

@Composable
internal fun VideoViewer(server: DavServer, playback: PlaybackConnection, covers: PreviewCache, autoPictureInPicture: Boolean,
                         back: () -> Unit, inPictureInPicture: Boolean = false) {
    val current by playback.screen.collectAsStateWithLifecycle()
    // Keep the outgoing page visible during its transition without keeping playback alive.
    var outgoingScreen by remember { mutableStateOf(current?.copy(player = null)) }
    if (current != null) outgoingScreen = current?.copy(player = null)
    val screen = current ?: outgoingScreen ?: return
    val player = current?.player
    val context = LocalContext.current
    val activity = context as? MainActivity
    val observed = observePlayback(player, screen.entry.url)
    var outgoingStatus by remember { mutableStateOf(observed) }
    if (current != null) outgoingStatus = observed
    val status = if (current == null) outgoingStatus else observed
    val entry = screen.entry
    var fullscreen by rememberSaveable { mutableStateOf(false) }
    var playlistOpen by rememberSaveable { mutableStateOf(false) }
    var orientation by rememberSaveable { mutableIntStateOf(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE) }
    var details by rememberSaveable(entry.url) { mutableStateOf(false) }
    val exit = {
        when {
            playlistOpen -> playlistOpen = false
            fullscreen -> fullscreen = false
            else -> back()
        }
    }

    BackHandler(fullscreen && !inPictureInPicture) { exit() }
    DisposableEffect(activity, fullscreen) {
        if (activity == null || !fullscreen) onDispose { }
        else {
            val previousOrientation = activity.requestedOrientation
            val bars = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
            val previousBehavior = bars.systemBarsBehavior
            val previousLightStatusBars = bars.isAppearanceLightStatusBars
            val previousLightNavigationBars = bars.isAppearanceLightNavigationBars
            val previousContrast = activity.window.isStatusBarContrastEnforced
            activity.window.isStatusBarContrastEnforced = false
            bars.isAppearanceLightStatusBars = false
            bars.isAppearanceLightNavigationBars = false
            bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            bars.hide(WindowInsetsCompat.Type.systemBars())
            onDispose {
                activity.requestedOrientation = previousOrientation
                bars.systemBarsBehavior = previousBehavior
                bars.isAppearanceLightStatusBars = previousLightStatusBars
                bars.isAppearanceLightNavigationBars = previousLightNavigationBars
                activity.window.isStatusBarContrastEnforced = previousContrast
                bars.show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    val size = status.size
    val canFullscreen = activity != null && entry.isVideo && size.width > 0 && size.height > 0
    val ratio = if (size.width > 0 && size.height > 0) size.width * size.pixelWidthHeightRatio / size.height else null
    val canOpenPip = current != null && activity?.supportsPip == true && canFullscreen && !screen.failed && !status.failed
    var videoBounds by remember { mutableStateOf<Rect?>(null) }
    DisposableEffect(activity) {
        onDispose { activity?.updatePip(false) }
    }
    SideEffect {
        if (!inPictureInPicture) {
            val autoEnter = canOpenPip && autoPictureInPicture && status.playWhenReady &&
                (status.state == Player.STATE_READY || status.state == Player.STATE_BUFFERING)
            activity?.updatePip(autoEnter, ratio, videoBounds.takeIf { canOpenPip })
        }
    }
    val targetOrientation = ratio?.let {
        if (it > 1f) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
    }
    LaunchedEffect(fullscreen, targetOrientation) {
        if (fullscreen && targetOrientation != null) orientation = targetOrientation
    }
    LaunchedEffect(activity, fullscreen, orientation, inPictureInPicture) {
        if (fullscreen && !inPictureInPicture) activity?.requestedOrientation = orientation
    }
    val toggleFullscreen = {
        if (fullscreen) exit()
        else if (canFullscreen && targetOrientation != null) {
            orientation = targetOrientation
            fullscreen = true
        }
    }

    val folderTitle = if (entry.isVideo) "同文件夹视频" else "同文件夹音频"
    BoxWithConstraints(Modifier.fillMaxSize().then(if (fullscreen || inPictureInPicture) Modifier else Modifier.safeDrawingPadding())) {
        val availableWidth = maxWidth
        val compact = maxHeight < 450.dp
        val playerHeight = if (entry.isAudio) 160.dp else {
            (maxWidth / maxOf(ratio ?: (16f / 9f), 1f)).coerceAtMost(maxHeight * .48f)
        }
        Column(Modifier.fillMaxSize()) {
            val playerModifier = Modifier.fillMaxWidth()
                .then(if (fullscreen || inPictureInPicture) Modifier.fillMaxHeight() else Modifier.height(playerHeight))
                .onGloballyPositioned { coordinates ->
                    if (inPictureInPicture || ratio == null) return@onGloballyPositioned
                    val bounds = coordinates.boundsInWindow()
                    val width = minOf(bounds.width, bounds.height * ratio)
                    val height = minOf(bounds.height, bounds.width / ratio)
                    videoBounds = Rect((bounds.center.x - width / 2).roundToInt(), (bounds.center.y - height / 2).roundToInt(),
                        (bounds.center.x + width / 2).roundToInt(), (bounds.center.y + height / 2).roundToInt())
                        .takeUnless { it.isEmpty }
                }
            PlaybackSurface(player, entry, status, screen.failed, fullscreen, canFullscreen, inPictureInPicture,
                if (canOpenPip) activity::openPip else null, exit, toggleFullscreen,
                { playlistOpen = true }, playback::retry, playerModifier)
            if (!fullscreen && !inPictureInPicture) {
                val info = listOfNotNull(size.displayDimensions(), status.duration.takeIf { it > 0 }?.let(::mediaTime),
                    entry.size.takeIf { it > 0 }?.let { Formatter.formatFileSize(context, it) })
                val metadata: @Composable (Modifier) -> Unit = { modifier ->
                    Column(modifier, verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(entry.name, color = p.text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (info.isNotEmpty()) Text(info.joinToString("  ·  "), color = p.muted, fontSize = 12.sp,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                val actions: @Composable RowScope.() -> Unit = {
                    Action(if (entry.isVideo) "视频详情" else "音频详情", Icons.Outlined.Info, Modifier.weight(1f)) { details = true }
                    Action("从头播放", Icons.Outlined.Replay, Modifier.weight(1f), enabled = status.duration > 0 && status.seekable) {
                        player?.seekTo(0)
                        player?.play()
                    }
                }
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (compact && availableWidth >= 520.dp) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            metadata(Modifier.weight(1f))
                            Row(Modifier.width(268.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), content = actions)
                        }
                    } else {
                        metadata(Modifier.fillMaxWidth())
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), content = actions)
                    }
                }
                HorizontalDivider(color = p.line)
                FolderListHeader(folderTitle, screen.siblings.size, compact = compact)
                FolderVideoList(server, screen, covers, playback::select, Modifier.weight(1f))
            }
        }
        if (fullscreen && playlistOpen && !inPictureInPicture) {
            val landscape = maxWidth > maxHeight
            FullscreenPlaylist(server, screen, covers, folderTitle, landscape, { playlistOpen = false }) {
                playlistOpen = false
                playback.select(it)
            }
        }
    }
    if (details && !inPictureInPicture) {
        val dimensions = size.displayDimensions()
        AlertDialog(onDismissRequest = { details = false }, title = { Text(if (entry.isVideo) "视频详情" else "音频详情") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(entry.name, fontWeight = FontWeight.SemiBold)
                    dimensions?.let { Text("分辨率  $it", color = p.muted) }
                    if (status.duration > 0) Text("时长  ${mediaTime(status.duration)}", color = p.muted)
                    if (entry.size > 0) Text("大小  ${Formatter.formatFileSize(context, entry.size)}", color = p.muted)
                    Text("连接  ${server.name}", color = p.muted)
                }
            }, confirmButton = { TextButton(onClick = { details = false }) { Text("关闭") } })
    }
}

@Composable
private fun FolderListHeader(title: String, count: Int, compact: Boolean = false, close: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = if (compact || close != null) 4.dp else 10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), color = p.text, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
        Text("$count 个", color = p.muted, fontSize = 12.sp)
        if (close != null) IconButton(onClick = close) { Icon(Icons.Outlined.Close, "关闭视频列表", tint = p.text) }
    }
}

@Composable
private fun FolderVideoList(server: DavServer, screen: PlaybackScreen, covers: PreviewCache,
                            select: (DavEntry) -> Unit, modifier: Modifier, jumpToCurrent: Boolean = false) {
    val selectedIndex = remember(jumpToCurrent, screen.entry, screen.siblings) {
        if (jumpToCurrent) screen.siblings.indexOfFirst { it.url == screen.entry.url }.coerceAtLeast(0) else 0
    }
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = selectedIndex)
    LazyColumn(modifier.fillMaxWidth(), state = listState, contentPadding = PaddingValues(bottom = 12.dp)) {
        items(screen.siblings, key = { it.url }) { item ->
            VideoListRow(server, item, covers, selected = item.url == screen.entry.url) { select(item) }
        }
    }
}

@Composable
private fun FullscreenPlaylist(server: DavServer, screen: PlaybackScreen, covers: PreviewCache,
                               title: String, landscape: Boolean, close: () -> Unit, select: (DavEntry) -> Unit) {
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = .46f)).clickable(
            interactionSource = null, indication = null, onClickLabel = "关闭视频列表", onClick = close))
        val shape = if (landscape) RoundedCornerShape(topStart = 18.dp, bottomStart = 18.dp)
        else RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp)
        val placement = if (landscape) Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(340.dp)
        else Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(.56f)
        CompositionLocalProvider(LocalPalette provides Night) {
            Surface(placement, shape = shape, color = p.panel.copy(alpha = .98f), shadowElevation = 12.dp) {
                Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                    FolderListHeader(title, screen.siblings.size, close = close)
                    HorizontalDivider(color = p.line)
                    FolderVideoList(server, screen, covers, select, Modifier.weight(1f), jumpToCurrent = true)
                }
            }
        }
    }
}

@Composable
private fun VideoListRow(server: DavServer, item: DavEntry, covers: PreviewCache, selected: Boolean, click: () -> Unit) {
    val context = LocalContext.current
    val shape = RoundedCornerShape(10.dp)
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 3.dp).clip(shape)
        .background(if (selected) p.button else Color.Transparent).clickable(onClick = click)
        .padding(horizontal = 4.dp, vertical = 5.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(116.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp)).background(p.raised),
            contentAlignment = Alignment.Center) {
            Icon(if (item.isVideo) Icons.Outlined.Movie else Icons.Outlined.MusicNote, null, tint = p.muted)
            if (item.isVideo) VideoCover(server, item, covers)
            if (selected) Icon(Icons.Outlined.PlayCircleOutline, null, tint = Color.White,
                modifier = Modifier.background(Color.Black.copy(.58f), RoundedCornerShape(20.dp)).padding(4.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(item.name, color = if (selected) p.cyan else p.text, fontSize = 14.sp,
                fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val size = item.size.takeIf { it > 0 }?.let { Formatter.formatFileSize(context, it) }
            val caption = if (selected) listOfNotNull("当前视频".takeIf { item.isVideo } ?: "当前音频", size).joinToString(" · ") else size
            if (caption != null) Text(caption, color = p.muted, fontSize = 12.sp)
        }
    }
}

private data class VideoStatus(
    val state: Int = Player.STATE_IDLE,
    val playWhenReady: Boolean = false,
    val playing: Boolean = false,
    val duration: Long = C.TIME_UNSET,
    val seekable: Boolean = false,
    val size: VideoSize = VideoSize.UNKNOWN,
    val failed: Boolean = false,
)

@Composable
private fun observePlayback(player: Player?, entryId: String): VideoStatus {
    fun snapshot(): VideoStatus {
        if (player == null || player.currentMediaItem?.mediaId != entryId) return VideoStatus()
        return VideoStatus(player.playbackState, player.playWhenReady, player.isPlaying, player.duration,
            player.isCurrentMediaItemSeekable, player.videoSize, player.playerError != null)
    }
    var status by remember(player, entryId) { mutableStateOf(snapshot()) }
    DisposableEffect(player, entryId) {
        val listener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) { status = snapshot() }
        }
        player?.addListener(listener)
        status = snapshot()
        onDispose { player?.removeListener(listener) }
    }
    return status
}

@OptIn(ExperimentalLayoutApi::class)
@androidx.annotation.OptIn(UnstableApi::class)
@Composable
private fun PlaybackSurface(player: Player?, entry: DavEntry, status: VideoStatus, connectionFailed: Boolean,
                            fullscreen: Boolean, canFullscreen: Boolean, inPictureInPicture: Boolean,
                            openPip: (() -> Unit)?, back: () -> Unit, toggleFullscreen: () -> Unit,
                            openPlaylist: () -> Unit, retry: () -> Unit, modifier: Modifier) {
    val failed = connectionFailed || status.failed
    val canLock = fullscreen && !failed && status.state != Player.STATE_ENDED
    var locked by remember(entry.url, canLock) { mutableStateOf(false) }
    var showControls by remember(entry.url, fullscreen) { mutableStateOf(true) }
    val context = LocalContext.current
    BackHandler(locked && !inPictureInPicture) {
        showControls = true
        Toast.makeText(context, "请先点击右侧锁形按钮解锁", Toast.LENGTH_SHORT).show()
    }
    var position by remember(entry.url) { mutableLongStateOf(player?.currentPosition ?: 0) }
    val duration = status.duration.coerceAtLeast(0L)
    val canSeek = !locked && !failed && status.seekable && duration > 0
    var scrub by remember(entry.url, fullscreen, inPictureInPicture, canSeek, duration) { mutableStateOf<Float?>(null) }
    fun finishSeek() {
        scrub?.let {
            position = (it * duration).toLong().coerceAtMost(duration)
            player?.seekTo(position)
        }
        scrub = null
    }
    var bufferedPosition by remember(entry.url) { mutableLongStateOf(0) }
    val visible = !inPictureInPicture && !locked && (showControls || !status.playing || failed)
    fun updateProgress(player: Player) {
        position = player.currentPosition
        bufferedPosition = player.bufferedPosition
    }
    DisposableEffect(player, entry.url, visible) {
        val listener = if (player != null && visible) object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) { updateProgress(player) }
        } else null
        if (listener != null) {
            player?.addListener(listener)
            player?.let(::updateProgress)
        }
        onDispose { if (listener != null) player?.removeListener(listener) }
    }
    LaunchedEffect(entry.url, player, visible, status.playing, status.state) {
        if (player != null && visible && (status.playing || status.state == Player.STATE_BUFFERING)) {
            while (true) {
                updateProgress(player)
                delay(250)
            }
        }
    }
    LaunchedEffect(entry.url, showControls, locked, status.playing, scrub != null) {
        if (showControls && (locked || status.playing) && scrub == null) {
            delay(4000)
            showControls = false
        }
    }
    Box(modifier.background(Color.Black)) {
        AndroidView(factory = { PlayerView(it).apply { useController = false; isFocusable = false } },
            update = { it.player = player; it.keepScreenOn = status.playWhenReady && !failed },
            onRelease = { it.player = null }, modifier = Modifier.fillMaxSize())
        if (entry.isAudio) Image(painterResource(R.drawable.brand_dark), null, Modifier.size(56.dp).align(Alignment.Center))
        if (inPictureInPicture) return@Box
        val swipe = if (entry.isVideo && canSeek && player != null) {
            Modifier.pointerInput(player, entry.url, duration, fullscreen) {
                var fraction = 0f
                detectHorizontalDragGestures(
                    onDragStart = {
                        fraction = player.currentPosition.toFloat() / duration
                        showControls = true
                    },
                    onDragCancel = { scrub = null },
                    onDragEnd = { finishSeek() },
                ) { _, dx ->
                    fraction = (fraction + dx / size.width).coerceIn(0f, 1f)
                    scrub = fraction
                }
            }
        } else Modifier
        Box(Modifier.fillMaxSize().then(swipe).clickable(interactionSource = null, indication = null,
            onClickLabel = when {
                locked -> "显示解锁按钮"
                showControls -> "隐藏播放控件"
                else -> "显示播放控件"
            }) { showControls = locked || !showControls })
        val target = scrub
        if (target != null) {
            Text("${mediaTime((target * duration).toLong())} / ${mediaTime(duration)}",
                Modifier.align(Alignment.Center).background(Color.Black.copy(.72f), RoundedCornerShape(10.dp))
                    .padding(horizontal = 16.dp, vertical = 9.dp), color = Color.White, fontFamily = FontFamily.Monospace)
        } else if (failed) {
            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("播放失败，请检查网络或媒体格式", color = Color.White, fontSize = 13.sp)
                TextButton(onClick = retry) { Text("重试", color = Color.White) }
            }
        } else if (player == null || status.state == Player.STATE_BUFFERING) {
            CircularProgressIndicator(Modifier.align(Alignment.Center).size(28.dp), color = Color.White, strokeWidth = 2.dp)
        }
        if (canLock) key(locked) {
            AnimatedVisibility(if (locked) showControls else visible, Modifier.align(Alignment.CenterEnd)
                .windowInsetsPadding(WindowInsets.displayCutout.union(WindowInsets.navigationBarsIgnoringVisibility)
                    .only(WindowInsetsSides.End)).padding(end = 12.dp), enter = fadeIn(), exit = fadeOut()) {
                IconButton(onClick = {
                    locked = !locked
                    showControls = !locked
                }, modifier = Modifier.background(Color.Black.copy(.48f), CircleShape)) {
                    Icon(if (locked) Icons.Outlined.Lock else Icons.Outlined.LockOpen,
                        if (locked) "解锁屏幕" else "锁定屏幕", tint = Color.White)
                }
            }
        }
        if (locked) return@Box
        AnimatedVisibility(visible, Modifier.align(Alignment.TopCenter), enter = fadeIn(), exit = fadeOut()) {
            Row(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Black.copy(.70f), Color.Transparent)))
                .then(if (fullscreen) Modifier.windowInsetsPadding(WindowInsets.displayCutout
                    .only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)) else Modifier)
                .padding(start = 4.dp, end = 8.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                VideoIcon(Icons.AutoMirrored.Outlined.ArrowBack, if (fullscreen) "退出全屏" else "返回", click = back)
                if (fullscreen) {
                    Text(entry.name, Modifier.weight(1f).padding(end = 4.dp), color = Color.White,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    VideoIcon(Icons.Outlined.PlaylistPlay, "同文件夹视频", click = openPlaylist)
                } else Spacer(Modifier.weight(1f))
                if (openPip != null) VideoIcon(Icons.Outlined.PictureInPictureAlt, "小窗播放", click = openPip)
            }
        }
        if (!failed) AnimatedVisibility(visible, Modifier.align(Alignment.BottomCenter), enter = fadeIn(), exit = fadeOut()) {
            Row(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(.78f))))
                .then(if (fullscreen) Modifier.windowInsetsPadding(WindowInsets.displayCutout.union(WindowInsets.navigationBarsIgnoringVisibility)
                    .only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)) else Modifier)
                .padding(horizontal = 4.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                val wantsPlay = status.playWhenReady && status.state != Player.STATE_ENDED
                VideoIcon(if (wantsPlay) Icons.Outlined.Pause else Icons.Outlined.PlayArrow,
                    if (wantsPlay) "暂停" else "播放", player != null) {
                    if (wantsPlay) player?.pause() else {
                        if (status.state == Player.STATE_ENDED) player?.seekToDefaultPosition()
                        player?.play()
                    }
                }
                val value = scrub ?: if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
                val buffered = if (duration > 0) (bufferedPosition.toFloat() / duration).coerceIn(0f, 1f) else 0f
                PlaybackSeekBar(value = value, buffered = buffered, onValueChange = { scrub = it },
                    onValueChangeFinished = ::finishSeek,
                    enabled = canSeek, modifier = Modifier.weight(1f))
                Text("${mediaTime(scrub?.let { (it * duration).toLong() } ?: position)} / ${mediaTime(duration)}",
                    Modifier.padding(horizontal = 7.dp), color = Color.White, fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace, maxLines = 1)
                if (entry.isVideo) VideoIcon(if (fullscreen) Icons.Outlined.FullscreenExit else Icons.Outlined.Fullscreen,
                    if (fullscreen) "退出全屏" else "全屏", fullscreen || canFullscreen, toggleFullscreen)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlaybackSeekBar(value: Float, buffered: Float, onValueChange: (Float) -> Unit,
                            onValueChangeFinished: () -> Unit, enabled: Boolean, modifier: Modifier) {
    val interaction = remember { MutableInteractionSource() }
    Slider(value = value, onValueChange = onValueChange, onValueChangeFinished = onValueChangeFinished,
        enabled = enabled, interactionSource = interaction,
        modifier = modifier.semantics { contentDescription = "播放进度" },
        thumb = { Spacer(Modifier.size(12.dp)) },
        track = { seek ->
            // Slider reserves the thumb's width for the two ends. Draw the dot and
            // track together so their centers cannot drift during layout.
            Canvas(Modifier.fillMaxWidth().height(12.dp)) {
                val rtl = layoutDirection == LayoutDirection.Rtl
                val y = center.y
                fun point(fraction: Float) = Offset(size.width * (if (rtl) 1f - fraction else fraction), y)
                val start = point(0f)
                val stroke = 3.dp.toPx()
                drawLine(Color.White.copy(alpha = .23f), start, point(1f), stroke, StrokeCap.Round)
                if (enabled && buffered > 0f) {
                    drawLine(Color.White.copy(alpha = .42f), start, point(buffered), stroke, StrokeCap.Round)
                }
                if (enabled) {
                    val thumbCenter = point(seek.value)
                    if (seek.value > 0f) {
                        drawLine(Night.cyan, start, thumbCenter, stroke, StrokeCap.Round)
                    }
                    drawCircle(Night.cyan, radius = 4.dp.toPx(), center = thumbCenter)
                }
            }
        })
}

@Composable
private fun VideoIcon(icon: ImageVector, label: String, enabled: Boolean = true, click: () -> Unit) {
    IconButton(onClick = click, enabled = enabled) {
        Icon(icon, label, tint = Color.White.copy(alpha = if (enabled) 1f else .38f))
    }
}

private fun VideoSize.displayDimensions(): String? = if (width > 0 && height > 0)
    "${(width * pixelWidthHeightRatio).roundToInt()} × $height" else null

private fun mediaTime(ms: Long): String {
    val seconds = ms.coerceAtLeast(0L) / 1000
    val hours = seconds / 3600
    val minutes = (seconds / 60 % 60).toString().padStart(2, '0')
    val remaining = (seconds % 60).toString().padStart(2, '0')
    return if (hours > 0) "$hours:$minutes:$remaining" else "$minutes:$remaining"
}
