package io.github.achooluv.lumolinkapp

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.achooluv.lumolinkapp.data.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Picker(title: String, dismiss: () -> Unit, rows: LazyListScope.() -> Unit) {
    ModalBottomSheet(onDismissRequest = dismiss, containerColor = p.panel,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        dragHandle = { BottomSheetDefaults.DragHandle(color = p.hint) }) {
        Row(Modifier.fillMaxWidth().padding(start = 22.dp, end = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), color = p.text, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            IconButton(onClick = dismiss) { Icon(Icons.Outlined.Close, "关闭", tint = p.muted) }
        }
        LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 22.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp), content = rows)
    }
}

@Composable
private fun Choice(selected: Boolean, click: () -> Unit, content: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
        .background(if (selected) p.accent.copy(.14f) else p.input)
        .clickable(role = Role.Button, onClick = click).padding(horizontal = 14.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        content()
        if (selected) Icon(Icons.Outlined.Check, "已选中", Modifier.size(20.dp), tint = p.accent)
        else Spacer(Modifier.size(20.dp))
    }
}

@Composable
fun AccountPicker(s: AppState, dismiss: () -> Unit, select: (DavServer) -> Unit) {
    Picker(if (s.active == null) "已保存的连接" else "切换账号", dismiss) {
        items(s.servers, key = { it.id }) { server ->
            val current = server.id == s.active?.id
            Choice(current, { dismiss(); if (!current) select(server) }) {
                AccountIcon()
                Column(Modifier.weight(1f)) {
                    Text(server.name, color = p.text, fontWeight = FontWeight.SemiBold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(server.username.ifBlank { "匿名账号" } + " · " + server.baseUrl, color = p.muted,
                        fontSize = 13.sp, lineHeight = 18.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun AccountIcon() {
    Box(Modifier.size(42.dp).clip(CircleShape).spectrum(p, soft = true), contentAlignment = Alignment.Center) {
        Icon(Icons.Outlined.Person, null, tint = p.text)
    }
}

@Composable
fun AccountHeader(s: AppState, model: AppViewModel) {
    val server = s.active ?: return
    var expanded by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(vertical = 12.dp).clip(RoundedCornerShape(14.dp))
        .clickable(enabled = !s.connecting, role = Role.Button, onClickLabel = "切换账号") { expanded = true }
        .padding(vertical = 6.dp, horizontal = 4.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        AccountIcon()
        Column(Modifier.weight(1f)) {
            Text(server.username.ifBlank { "匿名账号" }, color = p.text, fontWeight = FontWeight.SemiBold,
                fontSize = 19.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(server.name, color = p.muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (s.connecting) CircularProgressIndicator(Modifier.size(18.dp), color = p.cyan, strokeWidth = 2.dp)
        else Icon(Icons.Outlined.SwapHoriz, "切换账号", tint = p.muted)
    }
    if (expanded) AccountPicker(s, { expanded = false }) { model.connect(it) }
}

@Composable
fun FolderHeader(library: MediaLibrary, selected: MediaFolder?, busy: Boolean, onSelect: (String?) -> Unit,
                 onBrowse: () -> Unit, onRefresh: () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(14.dp)
    Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(shape).background(p.input)
                .border(1.dp, p.line, shape).clickable(role = Role.Button) { expanded = true }
                .padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(9.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Folder, null, Modifier.size(19.dp), tint = p.cyan)
                Text(selected?.name ?: "全部文件夹", Modifier.weight(1f, fill = false), color = p.text,
                    fontWeight = FontWeight.SemiBold, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text((selected?.items ?: library.all).size.toString(), color = p.muted, fontSize = 13.sp)
                Icon(Icons.Outlined.ExpandMore, "筛选文件夹", Modifier.size(18.dp), tint = p.muted)
            }
        }
        Spacer(Modifier.width(6.dp))
        IconButton(onClick = onBrowse) { Icon(Icons.Outlined.FolderOpen, "浏览文件夹", tint = p.muted) }
        if (busy) Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = p.cyan)
        } else IconButton(onClick = onRefresh) { Icon(Icons.Outlined.Refresh, "刷新媒体库", tint = p.muted) }
    }
    if (expanded) Picker("筛选文件夹", { expanded = false }) {
        item {
            Choice(selected == null, { expanded = false; onSelect(null) }) {
                Icon(Icons.Outlined.FolderOpen, null, Modifier.size(20.dp), tint = p.cyan)
                Text("全部文件夹", Modifier.weight(1f), color = p.text)
                Text(library.all.size.toString(), color = p.muted, fontSize = 14.sp)
            }
        }
        items(library.folders, key = { it.url }) { folder ->
            Choice(selected?.url == folder.url, { expanded = false; onSelect(folder.url) }) {
                Icon(Icons.Outlined.Folder, null, Modifier.size(20.dp), tint = p.muted)
                Text(folder.name, Modifier.weight(1f), color = p.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(folder.items.size.toString(), color = p.muted, fontSize = 14.sp)
            }
        }
    }
}
