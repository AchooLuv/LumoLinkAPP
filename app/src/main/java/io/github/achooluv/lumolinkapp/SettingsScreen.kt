package io.github.achooluv.lumolinkapp

import android.net.Uri
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.selectable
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
import io.github.achooluv.lumolinkapp.data.DavServer

@Composable
internal fun SettingsGroup(content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Column(Modifier.fillMaxWidth().clip(shape).background(p.panel).border(1.dp, p.line, shape), content = content)
}

@Composable
internal fun SettingsScreen(s: AppState, model: AppViewModel, openTransfers: () -> Unit) {
    val server = s.active ?: return
    var manage by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 84.dp)) {
        Text("设置", Modifier.padding(top = 8.dp, bottom = 12.dp), color = p.text, fontSize = 23.sp, fontWeight = FontWeight.SemiBold)
        SettingsGroup {
            Row(Modifier.fillMaxWidth().clickable(enabled = !s.connecting, role = Role.Button) { manage = true }
                .padding(14.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.size(42.dp).clip(RoundedCornerShape(14.dp)).spectrum(p, soft = true), contentAlignment = Alignment.Center) {
                    Icon(Icons.Outlined.Computer, null, tint = p.accent)
                }
                Column(Modifier.weight(1f)) {
                    Text(server.name, color = p.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(server.username.ifBlank { "匿名账号" } + " · " + Uri.parse(server.baseUrl).authority,
                        color = p.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(if (s.connecting) "正在连接…" else "当前连接", color = p.cyan, fontSize = 11.sp)
                }
                Icon(Icons.Outlined.ChevronRight, "管理连接", Modifier.size(20.dp), tint = p.muted)
            }
        }
        SettingsCaption("功能与外观")
        SettingsGroup {
            Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = openTransfers).padding(horizontal = 14.dp, vertical = 13.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(Icons.Outlined.SwapHoriz, null, Modifier.size(20.dp), tint = p.accent)
                Column(Modifier.weight(1f)) {
                    Text("文件互传", color = p.text, fontSize = 14.sp)
                    Text("发送文件、文字和链接", color = p.muted, fontSize = 12.sp)
                }
                Icon(Icons.Outlined.ChevronRight, null, Modifier.size(20.dp), tint = p.muted)
            }
            HorizontalDivider(color = p.line)
            Row(Modifier.fillMaxWidth().heightIn(min = 62.dp).padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(Icons.Outlined.Palette, null, Modifier.size(20.dp), tint = p.accent)
                Text("主题", Modifier.weight(1f), color = p.text, fontSize = 14.sp)
                Row(Modifier.clip(RoundedCornerShape(9.dp)).background(p.raised).border(1.dp, p.line, RoundedCornerShape(9.dp)).padding(3.dp)) {
                    listOf(true to "浅色", false to "深色").forEach { (light, name) ->
                        val shape = RoundedCornerShape(6.dp)
                        Box(Modifier.clip(shape).background(if (s.light == light) p.panel else p.raised)
                            .selectable(s.light == light, role = Role.RadioButton) { model.setTheme(light) }
                            .padding(horizontal = 10.dp, vertical = 7.dp)) {
                            Text(name, color = if (s.light == light) p.text else p.muted, fontSize = 12.sp)
                        }
                    }
                }
            }
        }
        SettingsCaption("关于流光")
        VersionCard()
        TextButton(onClick = model::logout, modifier = Modifier.fillMaxWidth().padding(top = 14.dp)) {
            Text("退出登录", color = p.dangerText, fontSize = 13.sp)
        }
    }
    if (manage) ConnectionManager(s, model) { manage = false }
}

@Composable
private fun SettingsCaption(title: String) {
    Text(title, Modifier.padding(start = 10.dp, top = 18.dp, bottom = 7.dp), color = p.muted, fontSize = 12.sp)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ConnectionManager(s: AppState, model: AppViewModel, dismiss: () -> Unit) {
    var remove by remember { mutableStateOf<DavServer?>(null) }
    ModalBottomSheet(onDismissRequest = dismiss, containerColor = p.panel,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = PageInset).padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth().padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("连接管理", Modifier.weight(1f), color = p.text, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                IconButton(onClick = dismiss) { Icon(Icons.Outlined.Close, "关闭", tint = p.muted) }
            }
            s.servers.forEach { server ->
                val current = server.id == s.active?.id
                val shape = RoundedCornerShape(12.dp)
                Column(Modifier.fillMaxWidth().clip(shape).background(if (current) p.accent.copy(.10f) else p.raised)
                    .border(1.dp, if (current) p.accent.copy(.4f) else p.line, shape)) {
                    Row(Modifier.fillMaxWidth().clickable(enabled = !s.connecting, role = Role.Button) {
                        dismiss()
                        if (!current) model.connect(server)
                    }.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Icon(Icons.Outlined.Computer, null, tint = p.accent)
                        Column(Modifier.weight(1f)) {
                            Text(server.name, color = p.text, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(server.username.ifBlank { "匿名账号" } + " · " + server.baseUrl, color = p.muted,
                                fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        if (current) Icon(Icons.Outlined.Check, "当前连接", Modifier.size(20.dp), tint = p.accent)
                    }
                    Row(Modifier.fillMaxWidth().padding(end = 4.dp), horizontalArrangement = Arrangement.End) {
                        TextButton(enabled = !s.connecting, onClick = { dismiss(); model.connect(server) }) { Text("重新连接", color = p.muted, fontSize = 12.sp) }
                        TextButton(enabled = !s.connecting, onClick = { dismiss(); model.showForm(server) }) { Text("编辑", color = p.muted, fontSize = 12.sp) }
                        TextButton(enabled = !s.connecting, onClick = { remove = server }) { Text("删除", color = p.dangerText, fontSize = 12.sp) }
                    }
                }
            }
            Action("添加连接", Icons.Outlined.Add, Modifier.fillMaxWidth(), primary = true, enabled = !s.connecting) {
                dismiss(); model.showForm()
            }
        }
    }
    remove?.let { server ->
        AlertDialog(onDismissRequest = { remove = null }, title = { Text("删除连接？") },
            text = { Text("将移除本机保存的「" + server.name + "」及密码，服务器文件不受影响。") },
            confirmButton = { TextButton(onClick = { remove = null; if (server.id == s.active?.id) dismiss(); model.delete(server) }) { Text("删除", color = p.dangerText) } },
            dismissButton = { TextButton(onClick = { remove = null }) { Text("取消") } })
    }
}
