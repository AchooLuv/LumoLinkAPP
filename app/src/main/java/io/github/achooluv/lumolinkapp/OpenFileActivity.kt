package io.github.achooluv.lumolinkapp

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import java.io.FileNotFoundException

internal const val APK_MIME = "application/vnd.android.package-archive"

internal fun fileMime(name: String): String {
    val extension = name.substringAfterLast('.', "").lowercase()
    if (extension == "apk") return APK_MIME
    return MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: "application/octet-stream"
}

internal class OpenFileActivity : ComponentActivity() {
    private val permission = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (packageManager.canRequestPackageInstalls()) openFile()
        else close("未开启安装权限，可稍后重试")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) return
        if (intent.type == APK_MIME && !packageManager.canRequestPackageInstalls()) {
            try {
                Toast.makeText(this, "请在系统设置中允许流光安装应用", Toast.LENGTH_LONG).show()
                permission.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
            } catch (_: ActivityNotFoundException) {
                close("请在系统设置中允许流光安装应用")
            }
        } else openFile()
    }

    private fun openFile() {
        val uri = requireNotNull(intent.data)
        try {
            contentResolver.openFileDescriptor(uri, "r")?.close() ?: throw FileNotFoundException()
            val viewer = Intent(Intent.ACTION_VIEW).setDataAndType(uri, intent.type)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(viewer)
            close()
        } catch (_: ActivityNotFoundException) {
            close(if (intent.type == APK_MIME) "系统安装器不可用" else "没有可打开此文件的应用，可在下载目录中查看")
        } catch (_: FileNotFoundException) {
            close("文件已移走或删除")
        } catch (_: SecurityException) {
            close("无法访问文件或启动安装器")
        }
    }

    private fun close(message: String? = null) {
        message?.let { Toast.makeText(this, it, Toast.LENGTH_LONG).show() }
        finish()
    }

    companion object {
        fun intent(context: Context, uri: Uri, type: String): Intent =
            Intent(context, OpenFileActivity::class.java).setDataAndType(uri, type)
    }
}
