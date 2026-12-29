package io.github.achooluv.lumolinkapp

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Login
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.achooluv.lumolinkapp.data.*
import android.Manifest
import android.content.Context
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.*
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.*
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.journeyapps.barcodescanner.BarcodeView
import com.journeyapps.barcodescanner.DefaultDecoderFactory
import io.github.achooluv.lumolinkapp.data.fitPreview
import kotlinx.coroutines.*
import okhttp3.HttpUrl.Companion.toHttpUrl

internal fun readCode(context: Context, uri: Uri): String {
    val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        val (width, height) = fitPreview(info.size.width, info.size.height, maxEdge = 1600)
        if (width != info.size.width || height != info.size.height) decoder.setTargetSize(width, height)
    }
    val w = bitmap.width
    val h = bitmap.height
    val pixels = IntArray(w * h)
    try {
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
    } finally {
        bitmap.recycle()
    }
    val image = BinaryBitmap(HybridBinarizer(RGBLuminanceSource(w, h, pixels)))
    return QRCodeReader().decode(image, mapOf(DecodeHintType.TRY_HARDER to true)).text
}

@Composable
internal fun CameraScan(onCode: (String) -> Unit, album: () -> Unit, cancel: () -> Unit,
                        title: String = "扫码登录", hint: String = "请对准电脑端共享页面的二维码") {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val view = remember { BarcodeView(context).apply {
        decoderFactory = DefaultDecoderFactory(listOf(BarcodeFormat.QR_CODE))
    } }
    val result by rememberUpdatedState(onCode)
    DisposableEffect(view, lifecycle) {
        view.decodeSingle { result(it.text) }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) view.resume()
            if (event == Lifecycle.Event.ON_PAUSE) view.pause()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); view.stopDecoding(); view.pause() }
    }
    BackHandler(onBack = cancel)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Mark(60)
        Text(title, fontWeight = FontWeight.SemiBold, color = p.text, fontSize = 24.sp)
        Text(hint, color = p.muted)
        val shape = RoundedCornerShape(22.dp)
        AndroidView({ view }, Modifier.widthIn(max = 360.dp).fillMaxWidth().aspectRatio(1f)
            .clip(shape).border(2.dp, p.cyan, shape))
        Action("从相册识别", Icons.Outlined.PhotoLibrary, Modifier.fillMaxWidth(), click = album)
        TextButton(onClick = cancel) { Text("取消") }
    }
}

@Composable
fun Login(s: AppState, model: AppViewModel) {
    val ctx = LocalContext.current
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val editing = s.editing
    var name by remember { mutableStateOf(editing?.name.orEmpty()) }
    var address by remember { mutableStateOf(editing?.baseUrl.orEmpty()) }
    var user by remember { mutableStateOf(editing?.username.orEmpty()) }
    var password by remember { mutableStateOf(editing?.password.orEmpty()) }
    var error by remember { mutableStateOf<String?>(null) }
    var scanned by remember { mutableStateOf(false) }
    var camera by remember { mutableStateOf(false) }
    var visible by remember { mutableStateOf(false) }
    var profiles by remember { mutableStateOf(false) }
    fun resetError() { error = null; model.clearError() }
    fun submit() {
        focus.clearFocus()
        resetError()
        model.login(name, address, user, password)
    }
    fun setAddress(value: String) {
        if (normalizeAddress(value) != normalizeAddress(address)) password = ""
        address = value
        scanned = false
        resetError()
    }
    fun scan(value: String) {
        camera = false
        val url = normalizeAddress(value, scanned = true)
        if (url == null) {
            error = "二维码中没有有效的 WebDAV 地址"
            return
        }
        setAddress(url)
        val saved = matchingProfile(s.servers, url)
        if (saved != null && editing == null) {
            name = saved.name
            user = saved.username
            password = saved.password
            model.connect(saved)
        } else {
            if (name.isBlank()) name = url.toHttpUrl().host
            scanned = true
        }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) camera = true else error = "未获得相机权限，可从相册识别二维码"
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) scope.launch {
            try {
                scan(withContext(Dispatchers.IO) { readCode(ctx, uri) })
            } catch (e: Exception) {
                ensureActive()
                error = "未能识别二维码，请选择清晰的共享二维码图片"
            }
        }
    }
    if (camera) {
        CameraScan(::scan, { camera = false; picker.launch("image/*") }, { camera = false })
        return
    }
    val existing = s.active != null
    BackHandler(existing && !s.connecting) { model.cancelForm() }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 490.dp).fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(horizontal = 22.dp, vertical = 20.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Mark(62)
            Text("流光 LumoLink", color = p.text, fontSize = 26.sp, fontWeight = FontWeight.Bold)
            Panel {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text(when { editing != null -> "编辑连接"; existing -> "添加连接"; else -> "登录媒体库" },
                        color = p.text, fontWeight = FontWeight.SemiBold, fontSize = 20.sp, modifier = Modifier.weight(1f))
                    Row(Modifier.clip(RoundedCornerShape(10.dp)).spectrum(p, soft = true)
                        .clickable(enabled = !s.connecting) {
                            focus.clearFocus(); resetError(); permission.launch(Manifest.permission.CAMERA)
                        }.padding(horizontal = 11.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.QrCodeScanner, null, Modifier.size(18.dp), tint = p.text)
                        Spacer(Modifier.width(6.dp))
                        Text("扫码登录", color = p.text, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    }
                }
                Field("名称", "我的媒体库", name, Icons.Outlined.DriveFileRenameOutline, !s.connecting,
                    change = { name = it; resetError() })
                Field("服务器", "http://192.168.1.10:5180", address, Icons.Outlined.Dns, !s.connecting,
                    KeyboardType.Uri, ::setAddress, trailing = {
                        IconButton(enabled = !s.connecting, onClick = { focus.clearFocus(); picker.launch("image/*") }) {
                            Icon(Icons.Outlined.PhotoLibrary, "从相册识别二维码", tint = p.muted, modifier = Modifier.size(20.dp))
                        }
                    })
                if (scanned) Text("已识别服务器，请填写共享账号和密码", color = p.cyan, fontSize = 13.sp)
                Field("账号", "WebDAV 账号", user, Icons.Outlined.Person, !s.connecting,
                    change = { user = it; resetError() })
                Field("密码", "请输入密码", password, Icons.Outlined.Lock, !s.connecting,
                    KeyboardType.Password, { password = it; resetError() }, hide = !visible, done = ::submit,
                    trailing = {
                        IconButton(onClick = { visible = !visible }) {
                            Icon(if (visible) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                if (visible) "隐藏密码" else "显示密码", tint = p.muted, modifier = Modifier.size(20.dp))
                        }
                    })
                (error ?: s.formError)?.let { Text(it, color = p.dangerText, fontSize = 13.sp) }
                if (editing != null && (normalizeAddress(address) != editing.baseUrl || user.trim() != editing.username)) {
                    Text("保存后将切换到该账号，原连接及其传输队列会保留。", color = p.muted, fontSize = 13.sp)
                }
                Action(when { s.connecting -> "正在连接…"; existing -> "保存并连接"; else -> "登录" },
                    Icons.AutoMirrored.Outlined.Login, Modifier.fillMaxWidth(), primary = true, enabled = !s.connecting, click = ::submit)
                Text(if (address.isNotBlank() && !address.startsWith("https://", true))
                    "HTTP 未加密，请仅在可信局域网中使用。" else "密码加密保存在本机，下次打开自动登录。",
                    color = p.muted, fontSize = 12.sp, lineHeight = 17.sp)
            }
            if (existing) TextButton(enabled = !s.connecting, onClick = model::cancelForm) { Text("取消") }
            else if (s.servers.isNotEmpty()) {
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(p.panel)
                    .border(1.dp, p.line, RoundedCornerShape(16.dp)).clickable(enabled = !s.connecting) { focus.clearFocus(); profiles = true }
                    .padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.Storage, null, tint = p.cyan)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text("使用已保存的连接", fontSize = 15.sp, color = p.text, fontWeight = FontWeight.Medium)
                        Text("已保存 ${s.servers.size} 个连接", fontSize = 12.sp, color = p.muted)
                    }
                    Icon(Icons.Outlined.ChevronRight, null, tint = p.muted)
                }
                if (profiles) AccountPicker(s, { profiles = false }) { resetError(); model.connect(it) }
            }
        }
    }
}

@Composable
private fun Field(label: String, hint: String, value: String, icon: ImageVector, enabled: Boolean,
                  type: KeyboardType = KeyboardType.Text, change: (String) -> Unit, hide: Boolean = false,
                  done: (() -> Unit)? = null, trailing: (@Composable () -> Unit)? = null) {
    val interactions = remember { MutableInteractionSource() }
    val transformation = if (hide) PasswordVisualTransformation() else VisualTransformation.None
    val colors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = p.accent, unfocusedBorderColor = p.line,
        focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
        disabledContainerColor = Color.Transparent,
        focusedLabelColor = p.accent, unfocusedLabelColor = p.muted,
        focusedLeadingIconColor = p.cyan, unfocusedLeadingIconColor = p.muted)
    // Keep the label notch outside the fixed outline and reserve enough room for the full text line.
    val textSize = with(LocalDensity.current) { minOf(16f, 20.dp.toSp().value).sp }
    val lineHeight = with(LocalDensity.current) { minOf(24f, 28.dp.toSp().value).sp }
    BasicTextField(value = value, onValueChange = change,
        modifier = Modifier.fillMaxWidth().semantics { contentDescription = label }
            .padding(top = 8.dp).height(48.dp),
        singleLine = true, enabled = enabled, interactionSource = interactions,
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = p.text, fontSize = textSize, lineHeight = lineHeight),
        cursorBrush = SolidColor(p.accent), visualTransformation = transformation,
        keyboardOptions = KeyboardOptions(keyboardType = type,
            imeAction = if (done == null) ImeAction.Next else ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { done?.invoke() }),
        decorationBox = { inner ->
            OutlinedTextFieldDefaults.DecorationBox(
                value = value, innerTextField = inner, enabled = enabled, singleLine = true,
                visualTransformation = transformation, interactionSource = interactions, colors = colors,
                label = { Text(label, maxLines = 1) },
                placeholder = { Text(hint, color = p.hint, fontSize = textSize, lineHeight = lineHeight, maxLines = 1) },
                leadingIcon = { Icon(icon, null, Modifier.size(20.dp)) }, trailingIcon = trailing,
                contentPadding = OutlinedTextFieldDefaults.contentPadding(top = 8.dp, bottom = 8.dp),
                container = {
                    OutlinedTextFieldDefaults.Container(enabled, false, interactions,
                        colors = colors, shape = RoundedCornerShape(14.dp))
                })
        })
}
