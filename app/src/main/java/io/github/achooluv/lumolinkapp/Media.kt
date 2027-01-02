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
import androidx.compose.ui.graphics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.achooluv.lumolinkapp.data.*
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import coil.imageLoader
import android.media.MediaMetadataRetriever
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridState
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.items
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import coil.compose.AsyncImage
import coil.request.ImageRequest
import kotlinx.coroutines.*

private val covers = Dispatchers.IO.limitedParallelism(2)

internal class PreviewCache(context: Context) {
    // 带版本的 DAV 列表已经标明了文件是否变化，无需为每张图重新发 HTTP 请求。
    val images = context.imageLoader.newBuilder().respectCacheHeaders(false).build()
    val cache = LibraryCache(images.diskCache)

    val ratios = android.util.LruCache<String, Float>(1500)
    val frames = object : android.util.LruCache<String, Bitmap>(12 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }

    fun clear() {
        ratios.evictAll()
        frames.evictAll()
    }
}

@Composable
internal fun Library(server: DavServer, entries: List<DavEntry>, pictures: Boolean, busy: Boolean,
                     grid: LazyStaggeredGridState, previews: PreviewCache, open: (DavEntry) -> Unit) {
    if (entries.isEmpty()) {
        Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(if (pictures) Icons.Outlined.PhotoLibrary else Icons.Outlined.Movie,
                    null, Modifier.size(48.dp), tint = p.hint)
                Text(when { busy -> "正在读取媒体库…"; pictures -> "暂无图片"; else -> "暂无视频" }, color = p.muted)
            }
        }
        return
    }
    LazyVerticalStaggeredGrid(state = grid, columns = StaggeredGridCells.Fixed(2),
        contentPadding = PaddingValues(bottom = 68.dp), horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalItemSpacing = 10.dp) {
        items(entries, key = { it.url }) { item ->
            Column(Modifier.clip(RoundedCornerShape(12.dp)).background(p.panel).clickable { open(item) }) {
                val key = previewKey(server, item)
                var ratio by remember(key) { mutableFloatStateOf(previews.ratios.get(key) ?: if (pictures) 1f else 16f / 9f) }
                fun setRatio(width: Float, height: Float) {
                    if (width > 0 && height > 0 && width.isFinite() && height.isFinite()) {
                        ratio = (width / height).coerceIn(.60f, 2f)
                        previews.ratios.put(key, ratio)
                    }
                }
                Box(Modifier.fillMaxWidth().aspectRatio(ratio).background(p.raised),
                    contentAlignment = Alignment.Center) {
                    Icon(if (pictures) Icons.Outlined.Image else Icons.Outlined.Movie, null, tint = p.muted)
                    if (pictures) {
                        val context = LocalContext.current
                        val request = remember(server, item) {
                            ImageRequest.Builder(context).data(item.url)
                                .addHeader("Authorization", CredentialsHelper.basic(server.username, server.password))
                                .diskCacheKey(key)
                                .memoryCacheKey(key).build()
                        }
                        AsyncImage(request, item.name, imageLoader = if (item.revision.isEmpty()) context.imageLoader else previews.images,
                            modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop,
                            onSuccess = { state ->
                                val size = state.painter.intrinsicSize
                                setRatio(size.width, size.height)
                            })
                    } else {
                        VideoCover(server, item, previews) { frame -> setRatio(frame.width.toFloat(), frame.height.toFloat()) }
                        Icon(Icons.Outlined.PlayArrow, "播放", Modifier.size(34.dp).clip(CircleShape)
                            .background(Color.Black.copy(.55f)).padding(5.dp), tint = Color.White)
                    }
                }
                if (!pictures) Text(item.name, color = p.text, fontSize = 13.sp, lineHeight = 18.sp, maxLines = 2,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(10.dp))
            }
        }
    }
}

@Composable
internal fun VideoCover(server: DavServer, item: DavEntry, previews: PreviewCache, onFrame: ((Bitmap) -> Unit)? = null) {
    val key = "cover|" + previewKey(server, item)
    val cover by key(key) {
        produceState(previews.frames.get(key)) {
            value = previews.frames.get(key) ?: withContext(covers) {
                previews.frames.get(key) ?: previews.cache.readFile(key) { BitmapFactory.decodeFile(it.path) }
                    ?: readVideoCover(server, item)?.also { frame ->
                        if (item.revision.isNotEmpty()) previews.cache.writeFile(key) { file ->
                            file.outputStream().use { frame.compress(Bitmap.CompressFormat.JPEG, 90, it) }
                        }
                    }
            }?.also { previews.frames.put(key, it) }
        }
    }
    cover?.let {
        if (onFrame != null) LaunchedEffect(it) { onFrame(it) }
        Image(remember(it) { it.asImageBitmap() }, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    }
}

private fun readVideoCover(server: DavServer, item: DavEntry): Bitmap? {
    val media = MediaMetadataRetriever()
    return try {
        media.setDataSource(item.url, mapOf("Authorization" to CredentialsHelper.basic(server.username, server.password)))
        media.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 540, 720)
    } catch (_: RuntimeException) {
        null
    } finally {
        runCatching { media.release() }
    }
}

@Composable
private fun Toolbar(title: String, model: AppViewModel) {
    Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = model::back) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "返回", tint = p.text) }
        Text(title, fontWeight = FontWeight.SemiBold, color = p.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun Folders(s: AppState, model: AppViewModel) {
    Column(Modifier.fillMaxSize()) {
        Toolbar(s.folders.lastOrNull()?.name ?: "全部文件", model)
        s.message?.let { Text(it, Modifier.padding(18.dp), color = p.dangerText) }
        if (s.loading && s.entries.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = p.cyan, strokeWidth = 2.dp)
            }
        } else if (s.entries.isEmpty() && s.message == null) Text("文件夹为空", Modifier.padding(20.dp), color = p.muted)
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = PageInset),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(s.entries, key = { it.url }) { entry ->
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(p.card)
                    .clickable { model.open(entry) }.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(when { entry.directory -> Icons.Outlined.Folder; entry.isImage -> Icons.Outlined.Image
                        entry.isVideo -> Icons.Outlined.Movie; entry.isAudio -> Icons.Outlined.MusicNote
                        else -> Icons.Outlined.InsertDriveFile }, null, tint = p.cyan)
                    Text(entry.name, modifier = Modifier.weight(1f).padding(horizontal = 12.dp), color = p.text,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (entry.directory) Icon(Icons.Outlined.ChevronRight, null, tint = p.muted)
                }
            }
        }
    }
}

@Composable
fun MediaViewer(s: AppState, model: AppViewModel, inPictureInPicture: Boolean = false) {
    val item = s.media ?: return
    val server = s.active ?: return
    if (item.isImage) {
        ImageViewer(s, model)
        return
    }
    VideoViewer(server, model.playback, model.previews, s.autoPictureInPicture, model::back, inPictureInPicture)
}
