package io.github.achooluv.lumolinkapp

import android.text.format.Formatter
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import kotlinx.coroutines.launch
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.achooluv.lumolinkapp.data.DavEntry
import io.github.achooluv.lumolinkapp.data.LoadedImage

@Composable
fun ImageViewer(s: AppState, model: AppViewModel) {
    val sequence = s.imageSequence ?: return
    val item = sequence.selected
    var details by rememberSaveable(item.url) { mutableStateOf(false) }
    var confirmDelete by rememberSaveable(item.url) { mutableStateOf(false) }
    val pager = key(sequence.items.size) { rememberPagerState(initialPage = sequence.index) { sequence.items.size } }
    val scope = rememberCoroutineScope()
    val changing = pager.isScrollInProgress || pager.settledPage != sequence.index
    LaunchedEffect(pager) {
        snapshotFlow { pager.settledPage }.collect { page ->
            sequence.items.getOrNull(page)?.let { model.selectImage(page, it.url) }
        }
    }
    val position = "${sequence.index + 1} / ${sequence.items.size}"
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = model::back, enabled = !s.deletingImage) {
                Icon(Icons.AutoMirrored.Outlined.ArrowBack, "返回", tint = if (s.deletingImage) p.hint else p.text)
            }
            Text(item.name, color = p.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Text(position, Modifier.padding(start = 12.dp), color = p.muted, fontSize = 13.sp)
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 10.dp)) {
            val wide = maxWidth >= 580.dp && maxHeight < 450.dp
            val preview: @Composable (Modifier) -> Unit = { modifier ->
                HorizontalPager(state = pager, modifier = modifier.clip(RoundedCornerShape(14.dp))
                    .background(p.panel).semantics {
                        customActions = buildList {
                            if (!s.deletingImage && pager.currentPage > 0) {
                                add(CustomAccessibilityAction("上一张") {
                                    scope.launch { pager.animateScrollToPage(pager.currentPage - 1) }
                                    true
                                })
                            }
                            if (!s.deletingImage && pager.currentPage < sequence.items.lastIndex) {
                                add(CustomAccessibilityAction("下一张") {
                                    scope.launch { pager.animateScrollToPage(pager.currentPage + 1) }
                                    true
                                })
                            }
                        }
                    }, userScrollEnabled = !s.deletingImage, pageSpacing = 10.dp,
                    beyondViewportPageCount = 1, key = { sequence.items[it].url }) { page ->
                    val photo = sequence.items[page]
                    ImagePreview(s.imagePreviews[photo.url], s.imageError.takeIf { page == sequence.index },
                        photo.name, model::reloadImage, Modifier.fillMaxSize(), loading = page == pager.currentPage)
                }
            }
            val controls: @Composable (Modifier) -> Unit = { modifier ->
                ImageControls(busy = s.downloadingImage || s.deletingImage || changing,
                    changing = changing, downloading = s.downloadingImage,
                    deleting = s.deletingImage,
                    download = model::downloadImage, details = { details = true }, delete = { confirmDelete = true },
                    modifier = modifier)
            }
            if (wide) {
                Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    preview(Modifier.weight(1f).fillMaxHeight())
                    controls(Modifier.width(300.dp).verticalScroll(rememberScrollState()).align(Alignment.Bottom))
                }
            } else {
                Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    preview(Modifier.weight(1f).fillMaxWidth())
                    controls(Modifier.widthIn(max = 480.dp).fillMaxWidth().align(Alignment.CenterHorizontally))
                }
            }
        }
    }
    if (details) ImageDetails(item, s.image, dismiss = { details = false })
    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text("删除图片？") },
        text = { Text("将从服务器删除「${item.name}」，此操作无法撤销。") },
        confirmButton = {
            TextButton(onClick = {
                confirmDelete = false
                model.deleteImage(item.url)
            }) {
                Text("删除", color = p.dangerText)
            }
        },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("取消") } },
    )
}

@Composable
private fun ImagePreview(image: LoadedImage?, error: String?, name: String, retry: () -> Unit, modifier: Modifier, loading: Boolean) {
    Box(modifier.clip(RoundedCornerShape(14.dp)).background(p.panel), contentAlignment = Alignment.Center) {
        when {
            image != null -> {
                val bitmap = remember(image) { image.bitmap.asImageBitmap() }
                Image(bitmap, name, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
            }
            error != null -> Column(Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(error, color = p.dangerText, textAlign = TextAlign.Center)
                Action("重试", Icons.Outlined.Refresh, click = retry)
            }
            loading -> CircularProgressIndicator(Modifier.size(28.dp), color = p.cyan, strokeWidth = 2.dp)
        }
    }
}

@Composable
private fun ImageControls(busy: Boolean, changing: Boolean, downloading: Boolean, deleting: Boolean,
                          download: () -> Unit, details: () -> Unit, delete: () -> Unit, modifier: Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Action(if (deleting) "删除中" else "删除", Icons.Outlined.DeleteOutline, Modifier.weight(1f),
            danger = true, enabled = !busy, click = delete)
        Action("详情", Icons.Outlined.Info, Modifier.weight(1f), enabled = !changing && !deleting, click = details)
        Action(if (downloading) "下载中" else "下载", Icons.Outlined.FileDownload, Modifier.weight(1f),
            primary = true, enabled = !busy, click = download)
    }
}

@Composable
private fun ImageDetails(item: DavEntry, image: LoadedImage?, dismiss: () -> Unit) {
    val context = LocalContext.current
    val format = item.contentType.takeIf { it.startsWith("image/") } ?: item.name.substringAfterLast('.', "")
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("图片详情") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                DetailField("文件名", item.name)
                DetailField("格式", format.ifBlank { "未知" })
                DetailField("文件大小", if (item.size > 0) Formatter.formatFileSize(context, item.size) else "未知")
                DetailField("原始尺寸", if (image != null) "${image.width} × ${image.height} 像素" else "暂不可用")
            }
        },
        confirmButton = { TextButton(onClick = dismiss) { Text("关闭") } },
    )
}

@Composable
private fun DetailField(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, color = p.muted, fontSize = 12.sp)
        Text(value, color = p.text, fontSize = 14.sp)
    }
}
