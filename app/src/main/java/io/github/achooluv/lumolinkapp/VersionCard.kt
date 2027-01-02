package io.github.achooluv.lumolinkapp

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.text.format.Formatter
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
private fun RowScope.AboutLabel(title: String, subtitle: String) {
    Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
        Text(title, color = p.text, fontWeight = FontWeight.Medium, fontSize = 14.sp)
        Text(subtitle, color = p.muted, fontSize = 12.sp)
    }
}

@Composable
internal fun VersionCard() {
    val context = LocalContext.current
    val updates = remember { AppUpdates.get(context) }
    val state by updates.state.collectAsStateWithLifecycle()
    var visible by rememberSaveable { mutableStateOf(false) }
    val stage = state
    val available = stage as? AppUpdateState.Available
    val label = when (stage) {
        AppUpdateState.Checking -> "正在检查…"
        AppUpdateState.Current -> "已是最新 · 重新检查"
        is AppUpdateState.Downloading -> "下载中 ${stage.received * 100 / stage.total}%"
        is AppUpdateState.Cancelling -> "正在取消…"
        is AppUpdateState.Ready -> "安装更新"
        is AppUpdateState.Failed -> "重新下载"
        is AppUpdateState.Offered -> "查看新版本"
        else -> "检查更新"
    }
    SettingsGroup {
        Row(Modifier.fillMaxWidth().clickable(enabled = stage != AppUpdateState.Checking, role = Role.Button) {
            visible = true
            if (available == null) updates.check()
        }.heightIn(min = 62.dp).padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.SystemUpdate, null, Modifier.size(20.dp), tint = p.accent)
            AboutLabel("应用版本", "v${BuildConfig.VERSION_NAME}")
            Text(label, color = p.cyan, fontSize = 13.sp)
        }
        if (stage is AppUpdateState.CheckFailed) Text(stage.message, Modifier.padding(horizontal = 14.dp, vertical = 8.dp), color = p.dangerText, fontSize = 12.sp)
        HorizontalDivider(color = p.line)
        Row(Modifier.fillMaxWidth().clickable(role = Role.Button) {
            try {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(PROJECT_URL)))
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(context, "没有可打开项目主页的应用", Toast.LENGTH_SHORT).show()
            }
        }.heightIn(min = 62.dp).padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(painterResource(R.drawable.ic_github), null, Modifier.size(20.dp), tint = p.accent)
            AboutLabel("项目主页", "GitHub · $REPO")
            Icon(Icons.AutoMirrored.Outlined.OpenInNew, null, Modifier.size(18.dp), tint = p.muted)
        }
    }
    if (!visible || available == null) return
    val release = available.release
    val downloading = stage is AppUpdateState.Downloading || stage is AppUpdateState.Cancelling
    AlertDialog(onDismissRequest = { visible = false }, containerColor = p.panel,
        title = { Text("更新到 v${release.version}", color = p.text, fontSize = 20.sp) },
        text = {
            Column(Modifier.height(260.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("当前版本 v${BuildConfig.VERSION_NAME}" + (release.apk?.let {
                    "  ·  " + Formatter.formatShortFileSize(context, it.size)
                } ?: ""), color = p.muted, fontSize = 13.sp)
                Text(release.notes.ifBlank { "此版本暂无更新说明。" }, color = p.text,
                    modifier = Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()), fontSize = 14.sp)
                when {
                    release.apk == null -> Text("此版本没有可校验的 arm64 安装包。", color = p.dangerText)
                    stage is AppUpdateState.Downloading -> {
                        LinearProgressIndicator(progress = { stage.received.toFloat() / stage.total },
                            modifier = Modifier.fillMaxWidth(), color = p.cyan, trackColor = p.line, drawStopIndicator = {})
                        Text(Formatter.formatShortFileSize(context, stage.received) + " / " +
                            Formatter.formatShortFileSize(context, stage.total), color = p.muted, fontSize = 12.sp)
                        Text("关闭弹窗后可继续下载。应用进程结束会中止下载。", color = p.muted, fontSize = 12.sp)
                    }
                    stage is AppUpdateState.Cancelling -> Text("正在取消下载…", color = p.muted)
                    stage is AppUpdateState.Failed -> Text(stage.message, color = p.dangerText)
                    stage is AppUpdateState.Ready -> Text("已下载，安装时需在系统弹窗中确认。", color = p.cyan)
                }
            }
        },
        dismissButton = {
            if (downloading) TextButton(onClick = updates::cancel, enabled = stage is AppUpdateState.Downloading) {
                Text("取消下载", color = p.dangerText)
            } else TextButton(onClick = { visible = false }) { Text("稍后", color = p.muted) }
        },
        confirmButton = {
            when {
                downloading -> TextButton(onClick = { visible = false }) { Text("后台下载", color = p.cyan) }
                stage is AppUpdateState.Ready -> TextButton(onClick = { updates.install(context) }) { Text("立即安装", color = p.cyan) }
                release.apk == null -> TextButton(onClick = updates::check) { Text("重新检查", color = p.cyan) }
                else -> TextButton(onClick = updates::start) {
                    Text(if (stage is AppUpdateState.Failed) "重新下载" else "下载更新", color = p.cyan)
                }
            }
        })
}
