package com.tgmx.app

import android.os.Bundle
import android.media.MediaRecorder
import java.io.File
import android.Manifest
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import coil.compose.AsyncImage
import coil.ImageLoader
import coil.decode.GifDecoder
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.OffsetDateTime
import okhttp3.WebSocket
import com.google.firebase.messaging.FirebaseMessaging
import kotlinx.coroutines.tasks.await

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val store = SecureSessionStore(this)
        val settings = getSharedPreferences("zxergram_settings", MODE_PRIVATE)
        val api = TgmApi(settings.getString("api_base_url", BuildConfig.ZXERGRAM_API_BASE_URL) ?: BuildConfig.ZXERGRAM_API_BASE_URL)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(
                primary = Color(0xFF67D5C2), secondary = Color(0xFF8C9EFF),
                background = Color(0xFF0B1018), surface = Color(0xFF151D29)
            )) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    TgmApp(api, store, settings)
                }
            }
        }
    }
}

@Composable
private fun TgmApp(api: TgmApi, store: SecureSessionStore, settings: SharedPreferences) {
    var phone by remember { mutableStateOf("") }
    var displayName by remember { mutableStateOf("") }
    var loginCode by remember { mutableStateOf("") }
    var codeRequested by remember { mutableStateOf(false) }
    var token by remember { mutableStateOf<String?>(store.read()) }
    var user by remember { mutableStateOf<TgmUser?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var apiBaseUrl by remember { mutableStateOf(api.currentBaseUrl()) }
    var apiSettingsMessage by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    LaunchedEffect(token) {
        val activeToken = token ?: return@LaunchedEffect
        val firebaseApp = ZxergramFirebase.app(context) ?: return@LaunchedEffect
        runCatching {
            val fcmToken = FirebaseMessaging.getInstance().token.await()
            ZxergramFirebase.saveToken(context, fcmToken)
            withContext(Dispatchers.IO) {
                api.registerPushDevice(activeToken, ZxergramFirebase.installationId(context), "fcm", fcmToken, "Android")
            }
        }
    }

    LaunchedEffect(token) {
        val current = token ?: return@LaunchedEffect
        busy = true
        try {
            user = withContext(Dispatchers.IO) { api.me(current) }
            error = null
        } catch (_: Exception) {
            val refresh = store.readRefreshToken()
            if (refresh == null) {
                store.clear(); token = null; user = null
                error = "نشست قبلی منقضی شده؛ دوباره وارد شو."
            } else {
                try {
                    val rotated = withContext(Dispatchers.IO) { api.refreshSession(refresh) }
                    store.save(rotated.first, rotated.second)
                    token = rotated.first
                    user = withContext(Dispatchers.IO) { api.me(rotated.first) }
                    error = null
                } catch (refreshError: Exception) {
                    store.clear(); token = null; user = null
                    error = refreshError.message ?: "تمدید نشست ناموفق بود؛ دوباره وارد شو."
                }
            }
        } finally { busy = false }
    }

    Surface(Modifier.fillMaxSize(), color = Color(0xFF0B1018)) {
        Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            if (busy && user == null && token != null) CircularProgressIndicator()
            else if (user != null && token != null) InboxScreen(api, token!!, user!!, onSignOut = {
                val refresh = store.readRefreshToken()
                if (refresh != null) scope.launch { runCatching { withContext(Dispatchers.IO) { api.logout(refresh) } } }
                store.clear(); token = null; user = null; loginCode = ""; codeRequested = false; error = null
            })
            else AuthScreen(
                codeRequested = codeRequested,
                onBack = { codeRequested = false; loginCode = ""; error = null },
                phone = phone, onPhoneChange = { phone = it },
                displayName = displayName, onDisplayNameChange = { displayName = it },
                loginCode = loginCode, onLoginCodeChange = { loginCode = it.filter(Char::isDigit).take(8) },
                busy = busy, error = error,
                apiBaseUrl = apiBaseUrl, onApiBaseUrlChange = { apiBaseUrl = it },
                apiSettingsMessage = apiSettingsMessage,
                onSaveApiBaseUrl = {
                    runCatching {
                        api.setBaseUrl(apiBaseUrl)
                        settings.edit().putString("api_base_url", api.currentBaseUrl()).apply()
                        apiSettingsMessage = "آدرس سرور ذخیره شد."
                    }.onFailure { apiSettingsMessage = it.message ?: "آدرس سرور نامعتبر است." }
                },
                onSubmit = {
                    error = null
                    busy = true
                    scope.launch {
                        try {
                            if (!codeRequested) {
                                // The administrator has already issued this account's phone + code.
                                // This step only reveals the code-entry field; it does not request an OTP.
                                codeRequested = true
                            } else {
                                val result = withContext(Dispatchers.IO) {
                                    api.verifyCode(phone, loginCode, displayName)
                                }
                                store.save(result.accessToken, result.refreshToken)
                                user = result.user
                                token = result.accessToken
                            }
                        } catch (e: Exception) {
                            error = e.message ?: "درخواست انجام نشد."
                        } finally { busy = false }
                    }
                }
            )
        }
    }
}

@Composable
private fun AuthScreen(
    codeRequested: Boolean, onBack: () -> Unit,
    phone: String, onPhoneChange: (String) -> Unit,
    displayName: String, onDisplayNameChange: (String) -> Unit,
    loginCode: String, onLoginCodeChange: (String) -> Unit,
    busy: Boolean, error: String?, onSubmit: () -> Unit,
    apiBaseUrl: String, onApiBaseUrlChange: (String) -> Unit,
    apiSettingsMessage: String?, onSaveApiBaseUrl: () -> Unit
) {
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Surface(
            color = Color.Black,
            shape = RoundedCornerShape(24.dp),
            modifier = Modifier.size(84.dp)
        ) {
            Image(
                painter = painterResource(R.drawable.ic_zxergram_mark),
                contentDescription = "ZXERGRAM",
                modifier = Modifier.padding(5.dp)
            )
        }
        Spacer(Modifier.height(20.dp))
        Text("ZXERGRAM", color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.Black)
        Spacer(Modifier.height(6.dp))
        Text(
            if (codeRequested) "کد ورود را وارد کنید" else "خوش آمدی",
            color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold
        )
        Spacer(Modifier.height(8.dp))
        Text(
            if (codeRequested)
                "کد فعالی را که مدیر ZXERGRAM برای همین شماره تعیین کرده، وارد کن. کد پیامکی یا تلگرامی ارسال نمی‌شود."
            else
                "برای ورود یا ساخت حساب، شماره‌ای را وارد کن که مدیر ZXERGRAM در اختیارت گذاشته است.",
            color = Color(0xFF9BA9BA), fontSize = 14.sp,
            lineHeight = 21.sp
        )
        Spacer(Modifier.height(26.dp))
        if (!codeRequested) {
            OutlinedTextField(
                value = phone, onValueChange = onPhoneChange,
                modifier = Modifier.fillMaxWidth(),
                label = { Text("شماره تلفن") },
                placeholder = { Text("+98912...") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone)
            )
        } else {
            Surface(
                color = Color(0xFF151D29), shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("شماره تلفن", color = Color(0xFF91A0B4), fontSize = 12.sp)
                        Text(phone, color = Color.White, fontWeight = FontWeight.SemiBold)
                    }
                    TextButton(onClick = onBack) { Text("تغییر") }
                }
            }
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = loginCode, onValueChange = onLoginCodeChange,
                modifier = Modifier.fillMaxWidth(),
                label = { Text("کد ۸ رقمی") },
                placeholder = { Text("••••••••") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
            )
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = displayName, onValueChange = onDisplayNameChange,
                modifier = Modifier.fillMaxWidth(),
                label = { Text("نام نمایشی (اختیاری)") },
                singleLine = true
            )
            Spacer(Modifier.height(8.dp))
            Text(
                "کد فقط یک‌بار قابل استفاده است و در زمان تعیین‌شده توسط مدیر منقضی می‌شود.",
                color = Color(0xFF718096), fontSize = 12.sp
            )
        }
        Spacer(Modifier.height(14.dp))
        OutlinedTextField(
            value = apiBaseUrl, onValueChange = onApiBaseUrlChange,
            modifier = Modifier.fillMaxWidth(),
            label = { Text("آدرس سرور ZXERGRAM") },
            placeholder = { Text("https://api.example.com") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri)
        )
        TextButton(onClick = onSaveApiBaseUrl) { Text("ذخیره آدرس سرور") }
        if (apiSettingsMessage != null) Text(apiSettingsMessage, color = Color(0xFF67D5C2), fontSize = 12.sp)
        if (error != null) {
            Spacer(Modifier.height(12.dp))
            Text(error, color = Color(0xFFFF8D8D), fontSize = 13.sp)
        }
        Spacer(Modifier.height(20.dp))
        Button(
            onClick = onSubmit,
            enabled = !busy && if (codeRequested) loginCode.length == 8 else phone.trim().length >= 8,
            modifier = Modifier.fillMaxWidth().height(52.dp),
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = Color(0xFF229D91), contentColor = Color.White
            )
        ) {
            if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            else Text(if (codeRequested) "تأیید و ورود" else "ادامه", fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.height(18.dp))
        Text("پیام‌رسان مستقل ZXERGRAM", color = Color(0xFF718096), fontSize = 12.sp)
    }
}

@Composable
private fun InboxScreen(api: TgmApi, token: String, me: TgmUser, onSignOut: () -> Unit) {
    var conversations by remember { mutableStateOf<List<TgmConversation>>(emptyList()) }
    var progression by remember { mutableStateOf<TgmProgression?>(null) }
    var selected by remember { mutableStateOf<TgmConversation?>(null) }
    var messages by remember { mutableStateOf<List<TgmMessage>>(emptyList()) }
    var hasMoreMessages by remember { mutableStateOf(false) }
    var loadingOlderMessages by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf("") }
    var editingMessage by remember { mutableStateOf<TgmMessage?>(null) }
    var editDraft by remember { mutableStateOf("") }
    var deletingMessage by remember { mutableStateOf<TgmMessage?>(null) }
    var forwardingMessage by remember { mutableStateOf<TgmMessage?>(null) }
    var replyingToMessage by remember { mutableStateOf<TgmMessage?>(null) }
    var showStickerPicker by remember { mutableStateOf(false) }
    var showEmojiPacks by remember { mutableStateOf(false) }
    var stickerSearch by remember { mutableStateOf("") }
    var selectedStickerPack by remember { mutableStateOf("پیشنهادی") }
    var isRecordingVoice by remember { mutableStateOf(false) }
    var voiceRecorder by remember { mutableStateOf<MediaRecorder?>(null) }
    var voiceFile by remember { mutableStateOf<File?>(null) }
    var reactionsByMessage by remember { mutableStateOf<Map<String, List<TgmReaction>>>(emptyMap()) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var showNewChat by remember { mutableStateOf(false) }
    var showChannels by remember { mutableStateOf(false) }
    var showCreateChannel by remember { mutableStateOf(false) }
    var showProfile by remember { mutableStateOf(false) }
    var showNotifications by remember { mutableStateOf(false) }
    var showEvents by remember { mutableStateOf(false) }
    var showGifts by remember { mutableStateOf(false) }
    var realtimeSocket by remember { mutableStateOf<WebSocket?>(null) }
    var typingUserId by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    fun refreshInbox() {
        scope.launch {
            loading = true
            try { conversations = withContext(Dispatchers.IO) { api.conversations(token) }; error = null }
            catch (e: Exception) { error = e.message ?: "دریافت گفت‌وگوها ناموفق بود." }
            finally { loading = false }
        }
    }

    val context = LocalContext.current
    fun startVoiceRecording() {
        val file = File(context.cacheDir, "zxergram-voice-${System.currentTimeMillis()}.m4a")
        var recorder: MediaRecorder? = null
        try {
            recorder = MediaRecorder().apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setAudioEncodingBitRate(96000)
                setAudioSamplingRate(44100)
                setMaxDuration(120000)
                setMaxFileSize(20L * 1024L * 1024L)
                setOutputFile(file.absolutePath)
                prepare()
                start()
            }
            voiceFile = file
            voiceRecorder = recorder
            isRecordingVoice = true
            error = "در حال ضبط پیام صوتی… برای پایان، دکمهٔ توقف را بزن."
        } catch (e: Exception) {
            runCatching { recorder?.release() }
            file.delete()
            voiceFile = null
            voiceRecorder = null
            isRecordingVoice = false
            error = e.message ?: "شروع ضبط صدا ناموفق بود."
        }
    }
    fun stopVoiceRecording() {
        val recorder = voiceRecorder
        val file = voiceFile
        voiceRecorder = null
        isRecordingVoice = false
        try {
            recorder?.stop()
            recorder?.reset()
            recorder?.release()
            if (file == null || !file.exists() || file.length() <= 0L) {
                error = "فایل صوتی خالی است."
                return
            }
            scope.launch {
                loading = true
                try {
                    val bytes = withContext(Dispatchers.IO) { file.readBytes() }
                    withContext(Dispatchers.IO) { api.uploadVoiceMessage(token, selected!!.id, bytes) }
                    messages = withContext(Dispatchers.IO) { api.messages(token, selected!!.id) }
                    refreshInbox()
                    error = "پیام صوتی ارسال شد."
                } catch (e: Exception) {
                    error = e.message ?: "ارسال پیام صوتی ناموفق بود."
                } finally {
                    file.delete()
                    voiceFile = null
                    loading = false
                }
            }
        } catch (e: Exception) {
            recorder?.release()
            file?.delete()
            voiceFile = null
            error = e.message ?: "پایان ضبط ناموفق بود."
        }
    }
    val audioPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startVoiceRecording() else error = "برای ضبط پیام صوتی باید اجازهٔ میکروفون را بدهی."
    }
    val attachmentPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        val active = selected
        if (uri != null && active != null) {
            scope.launch {
                loading = true
                try {
                    val uploaded = withContext(Dispatchers.IO) {
                        val resolver = context.contentResolver
                        val mime = resolver.getType(uri) ?: throw IllegalArgumentException("نوع فایل قابل تشخیص نیست.")
                        var filename = "attachment"
                        var declaredSize = -1L
                        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                            if (cursor.moveToFirst()) {
                                val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                                if (nameIndex >= 0) filename = cursor.getString(nameIndex) ?: filename
                                val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                                if (sizeIndex >= 0) declaredSize = cursor.getLong(sizeIndex)
                            }
                        }
                        if (declaredSize > 25L * 1024 * 1024) {
                            throw IllegalArgumentException("حجم فایل باید حداکثر ۲۵ مگابایت باشد.")
                        }
                        val bytes = resolver.openInputStream(uri)?.use { it.readBytes() }
                            ?: throw IllegalArgumentException("خواندن فایل ممکن نشد.")
                        if (bytes.isEmpty() || bytes.size > 25 * 1024 * 1024) {
                            throw IllegalArgumentException("حجم فایل باید حداکثر ۲۵ مگابایت باشد.")
                        }
                        Triple(filename, mime, bytes)
                    }
                    val (mediaId, uploadUrl) = withContext(Dispatchers.IO) {
                        api.createMediaUploadIntent(token, active.id, uploaded.first, uploaded.second, uploaded.third.size.toLong())
                    }
                    withContext(Dispatchers.IO) { api.uploadPresigned(uploadUrl, uploaded.third, uploaded.second) }
                    withContext(Dispatchers.IO) { api.completeMediaUpload(token, mediaId) }
                    val messageId = withContext(Dispatchers.IO) { api.sendMessage(token, active.id, "📎 ${uploaded.first}") }
                    withContext(Dispatchers.IO) { api.attachMedia(token, active.id, messageId, mediaId) }
                    messages = withContext(Dispatchers.IO) { api.messages(token, active.id) }
                    refreshInbox()
                } catch (e: Exception) { error = e.message ?: "ارسال فایل ناموفق بود." }
                finally { loading = false }
            }
        }
    }


    LaunchedEffect(token) {
        refreshInbox()
        runCatching { withContext(Dispatchers.IO) { api.progression(token) } }
            .onSuccess { progression = it }
    }
    fun loadOlderMessages() {
        val current = selected ?: return
        val cursor = messages.firstOrNull()?.createdAt ?: return
        if (!hasMoreMessages || loadingOlderMessages) return
        scope.launch {
            loadingOlderMessages = true
            try {
                val page = withContext(Dispatchers.IO) { api.messagesPage(token, current.id, cursor) }
                messages = page.messages + messages
                hasMoreMessages = page.hasMore
            } catch (e: Exception) {
                error = e.message ?: "بارگذاری پیام‌های قدیمی‌تر ناموفق بود."
            } finally { loadingOlderMessages = false }
        }
    }

    LaunchedEffect(selected?.id) {
        val current = selected ?: return@LaunchedEffect
        loading = true
        hasMoreMessages = false
        try {
            val page = withContext(Dispatchers.IO) { api.messagesPage(token, current.id) }
            messages = page.messages
            hasMoreMessages = page.hasMore
            withContext(Dispatchers.IO) { api.markConversationRead(token, current.id) }
            val refreshed = withContext(Dispatchers.IO) { api.messagesPage(token, current.id) }
            messages = refreshed.messages
            hasMoreMessages = refreshed.hasMore
            error = null
        } catch (e: Exception) { error = e.message ?: "دریافت پیام‌ها ناموفق بود." }
        finally { loading = false }
    }

    DisposableEffect(token) {
        val socket = api.connectRealtime(token) { event ->
            val eventType = event.optString("type")
            if (eventType == "typing.start") typingUserId = event.optString("userId")
            if (eventType == "typing.stop") typingUserId = null
            val eventConversationId = event.optJSONObject("message")?.optString("conversation_id")
                ?: event.optString("conversationId")
            scope.launch {
                if (eventType == "message.new" || eventType == "message.updated" ||
                    eventType == "message.deleted") {
                    refreshInbox()
                    val active = selected
                    if (active != null && (eventConversationId.isBlank() || active.id == eventConversationId)) {
                        runCatching {
                            messages = withContext(Dispatchers.IO) { api.messages(token, active.id) }
                        }.onFailure { error = it.message ?: "همگام‌سازی پیام‌ها ناموفق بود." }
                    }
                }
            }
        }
        realtimeSocket = socket
        onDispose { realtimeSocket = null; socket.close(1000, "screen closed") }
    }

    if (showEmojiPacks) {
        EmojiPackDialog(api, token, onDismiss = { showEmojiPacks = false }, onSendEmoji = { emoji ->
            val active = selected
            if (active != null) scope.launch {
                try {
                    withContext(Dispatchers.IO) { api.sendMessage(token, active.id, emoji) }
                    messages = withContext(Dispatchers.IO) { api.messages(token, active.id) }
                    refreshInbox()
                    showEmojiPacks = false
                } catch (e: Exception) { error = e.message ?: "ارسال ایموجی ناموفق بود." }
            }
        })
    }

    if (showStickerPicker) {
        ZestickerManagerDialog(api, token, onDismiss = { showStickerPicker = false }, onSendSticker = { sticker ->
            val active = selected
            if (active != null) scope.launch {
                try {
                    withContext(Dispatchers.IO) { api.sendMessage(token, active.id, "sticker:${sticker.id}") }
                    messages = withContext(Dispatchers.IO) { api.messages(token, active.id) }
                    refreshInbox()
                    showStickerPicker = false
                } catch (e: Exception) { error = e.message ?: "ارسال استیکر ناموفق بود." }
            }
        })
    }

    if (forwardingMessage != null) {
        AlertDialog(
            onDismissRequest = { forwardingMessage = null },
            title = { Text("فوروارد به گفت‌وگو") },
            text = {
                Column(Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
                    conversations.filter { it.id != selected?.id }.forEach { destination ->
                        TextButton(
                            modifier = Modifier.fillMaxWidth(),
                            onClick = {
                                val item = forwardingMessage!!
                                scope.launch {
                                    try {
                                        withContext(Dispatchers.IO) {
                                            api.forwardMessage(token, selected!!.id, item.id, destination.id)
                                        }
                                        forwardingMessage = null
                                        error = "پیام به " + destination.displayTitle + " فوروارد شد."
                                    } catch (e: Exception) {
                                        error = e.message ?: "فوروارد پیام ناموفق بود."
                                    }
                                }
                            }
                        ) { Text(destination.displayTitle) }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { forwardingMessage = null }) { Text("بستن") } }
        )
    }

    if (editingMessage != null) {
        AlertDialog(onDismissRequest = { editingMessage = null },
            title = { Text("ویرایش پیام") },
            text = { OutlinedTextField(editDraft, { editDraft = it.take(4096) }, Modifier.fillMaxWidth(), minLines = 2) },
            confirmButton = {
                TextButton(enabled = editDraft.isNotBlank(), onClick = {
                    val item = editingMessage!!
                    scope.launch {
                        try {
                            withContext(Dispatchers.IO) { api.editMessage(token, selected!!.id, item.id, editDraft) }
                            messages = withContext(Dispatchers.IO) { api.messages(token, selected!!.id) }
                            editingMessage = null
                        } catch (e: Exception) { error = e.message ?: "ویرایش پیام ناموفق بود." }
                    }
                }) { Text("ذخیره") }
            },
            dismissButton = { TextButton(onClick = { editingMessage = null }) { Text("انصراف") } })
    }
    if (deletingMessage != null) {
        AlertDialog(onDismissRequest = { deletingMessage = null },
            title = { Text("حذف پیام؟") }, text = { Text("این پیام برای همه حذف می‌شود.") },
            confirmButton = {
                TextButton(onClick = {
                    val item = deletingMessage!!
                    scope.launch {
                        try {
                            withContext(Dispatchers.IO) { api.deleteMessage(token, selected!!.id, item.id) }
                            messages = withContext(Dispatchers.IO) { api.messages(token, selected!!.id) }
                            deletingMessage = null
                        } catch (e: Exception) { error = e.message ?: "حذف پیام ناموفق بود." }
                    }
                }) { Text("حذف") }
            },
            dismissButton = { TextButton(onClick = { deletingMessage = null }) { Text("انصراف") } })
    }

    if (selected != null) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { selected = null; messages = emptyList(); refreshInbox() }) { Text("بازگشت") }
                Text(selected!!.displayTitle, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 18.sp)
            }
            if (error != null) Text(error!!, color = Color(0xFFFF8D8D), fontSize = 12.sp)
            if (typingUserId != null && typingUserId != me.id) {
                Text("در حال نوشتن…", color = Color(0xFF67D5C2), fontSize = 11.sp)
            }
            if (hasMoreMessages) {
                TextButton(onClick = { loadOlderMessages() }, enabled = !loadingOlderMessages,
                    modifier = Modifier.fillMaxWidth()) {
                    Text(if (loadingOlderMessages) "در حال بارگذاری…" else "پیام‌های قدیمی‌تر")
                }
            }
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), reverseLayout = false) {
                items(messages, key = { it.id }) { message ->
                    val mine = message.senderId == me.id
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = if (mine) Alignment.Start else Alignment.End) {
                        Surface(
                            color = if (mine) Color(0xFF174B49) else Color(0xFF202C3B),
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier.padding(vertical = 4.dp).widthIn(max = 300.dp)
                        ) {
                            Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                                if (message.body.startsWith("sticker:")) StickerMessage(api, token, message.body.removePrefix("sticker:")) else Text(message.body, color = Color.White)
                                message.attachments.forEach { attachment -> AttachmentPreview(api, token, selected!!.id, attachment) }
                                if (message.forwardedFromMessageId != null) Text("فوروارد شده", color = Color(0xFF9BA9BA), fontSize = 10.sp)
                                if (message.editedAt != null) Text("ویرایش‌شده", color = Color(0xFF9BA9BA), fontSize = 10.sp)
                                if (mine && message.readByCount > 0) Text("خوانده‌شده توسط ${message.readByCount}", color = Color(0xFF67D5C2), fontSize = 10.sp)
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            listOf("👍", "❤️", "😂", "🔥").forEach { emoji ->
                                val count = reactionsByMessage[message.id]?.firstOrNull { it.emoji == emoji }?.count ?: 0
                                TextButton(onClick = {
                                    scope.launch {
                                        try {
                                            withContext(Dispatchers.IO) { api.addReaction(token, message.id, emoji) }
                                            val updated = withContext(Dispatchers.IO) { api.reactions(token, message.id) }
                                            reactionsByMessage = reactionsByMessage + (message.id to updated)
                                        } catch (e: Exception) { error = e.message ?: "ثبت واکنش ناموفق بود." }
                                    }
                                }, contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp)) {
                                    Text(if (count > 0) "$emoji $count" else emoji, fontSize = 12.sp)
                                }
                            }
                            TextButton(onClick = { replyingToMessage = message }) { Text("پاسخ", fontSize = 11.sp) }
                            TextButton(onClick = { forwardingMessage = message }) { Text("فوروارد", fontSize = 11.sp) }
                            TextButton(onClick = {
                                scope.launch {
                                    try { withContext(Dispatchers.IO) { api.pinMessage(token, selected!!.id, message.id) }; error = "پیام سنجاق شد." }
                                    catch (e: Exception) { error = e.message ?: "سنجاق پیام ناموفق بود." }
                                }
                            }) { Text("سنجاق", fontSize = 11.sp) }
                            if (mine) {
                                TextButton(onClick = { editingMessage = message; editDraft = message.body }) {
                                    Text("ویرایش", fontSize = 11.sp)
                                }
                                TextButton(onClick = { deletingMessage = message }) {
                                    Text("حذف", color = Color(0xFFFF8D8D), fontSize = 11.sp)
                                }
                            }
                        }
                    }
                }
            }
            if (selected!!.kind == "channel" && !selected!!.canPost) {
                Text("این کانال فقط برای خواندن است؛ ارسال پست فقط برای مدیران مجاز است.",
                    color = Color(0xFF9BA9BA), modifier = Modifier.fillMaxWidth().padding(12.dp),
                    fontSize = 13.sp)
            } else {
                Column {
                    if (replyingToMessage != null) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text("پاسخ به: " + replyingToMessage!!.body.take(70), color = Color(0xFF67D5C2), modifier = Modifier.weight(1f), fontSize = 12.sp)
                            TextButton(onClick = { replyingToMessage = null }) { Text("لغو") }
                        }
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = {
                        if (isRecordingVoice) stopVoiceRecording()
                        else audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    }) { Text(if (isRecordingVoice) "پایان ضبط" else "ضبط صدا") }
                    TextButton(onClick = { showStickerPicker = true }) { Text("Zesticker") }
                    TextButton(onClick = { showEmojiPacks = true }) { Text("Emoji") }
                    TextButton(onClick = { attachmentPicker.launch("image/gif") }) { Text("GIF") }
                    TextButton(onClick = { attachmentPicker.launch("*/*") }) { Text("پیوست") }
                    OutlinedTextField(draft, { value ->
                        draft = value
                        if (selected!!.kind != "channel") realtimeSocket?.let { socket -> api.sendTyping(socket, selected!!.id, value.isNotBlank()) }
                    }, Modifier.weight(1f),
                        placeholder = { Text(if (selected!!.kind == "channel") "پست جدید..." else "پیام بنویس...") }, maxLines = 4)
                    Spacer(Modifier.width(8.dp))
                    Button(enabled = draft.isNotBlank() && !loading, onClick = {
                        val body = draft.trim()
                        draft = ""
                        val replyId = replyingToMessage?.id
                        replyingToMessage = null
                        scope.launch {
                            try {
                                realtimeSocket?.let { api.sendTyping(it, selected!!.id, false) }
                                withContext(Dispatchers.IO) { api.sendMessage(token, selected!!.id, body, replyId) }
                                messages = withContext(Dispatchers.IO) { api.messages(token, selected!!.id) }
                                refreshInbox()
                            } catch (e: Exception) { error = e.message ?: "ارسال پیام ناموفق بود." }
                        }
                    }) { Text(if (selected!!.kind == "channel") "انتشار" else "ارسال") }
                    }
                }
            }
        }
    } else {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("ZXERGRAM", color = Color(0xFF67D5C2), fontSize = 30.sp, fontWeight = FontWeight.Black)
                    Text(me.displayName.ifBlank { me.phone }, color = Color(0xFF9BA9BA), fontSize = 13.sp)
                    Text(
                        "سطح ${me.level} · " + when (me.role) {
                            "owner" -> "مالک"
                            "admin" -> "مدیر"
                            else -> "کاربر"
                        } + if (me.premiumUnlimited) " · Premium نامحدود" else "",
                        color = Color(0xFF67D5C2), fontSize = 11.sp
                    )
                    progression?.let { progress ->
                        Text("XP ${progress.totalXp} · " + if (progress.levelLocked) "سطح دستی" else "تا سطح بعدی ${progress.xpRemaining} XP",
                            color = Color(0xFF9BA9BA), fontSize = 11.sp)
                    }
                }
                TextButton(onClick = onSignOut) { Text("خروج") }
            }
            Spacer(Modifier.height(18.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("گفت‌وگوها", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { showProfile = true }) { Text("پروفایل") }
                Button(onClick = { showNewChat = true }) { Text("جدید") }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = { showChannels = true }) { Text("کانال‌ها") }
                TextButton(onClick = { showNotifications = true }) { Text("اعلان‌ها") }
                TextButton(onClick = { showEvents = true }) { Text("رویدادها") }
                TextButton(onClick = { showGifts = true }) { Text("گیفت‌های من") }
                TextButton(onClick = {
                    scope.launch {
                        try {
                            val (channel, canPost) = withContext(Dispatchers.IO) { api.joinOfficialChannel(token) }
                            selected = TgmConversation(channel.id, "channel", channel.title, emptyList(), null, canPost)
                            refreshInbox()
                        } catch (e: Exception) { error = e.message ?: "ورود به کانال رسمی ناموفق بود." }
                    }
                }) { Text("کانال رسمی") }
            }
            if (error != null) Text(error!!, color = Color(0xFFFF8D8D), fontSize = 12.sp)
            if (loading && conversations.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            } else if (conversations.isEmpty()) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Text("هنوز گفت‌وگویی نداری. یک گفت‌وگوی جدید بساز.", color = Color(0xFF9BA9BA))
                }
            } else {
                LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                    items(conversations, key = { it.id }) { conversation ->
                        Surface(
                            onClick = { selected = conversation },
                            modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp),
                            color = Color(0xFF151D29), shape = RoundedCornerShape(16.dp)
                        ) {
                            Column(Modifier.padding(16.dp)) {
                                Text(conversation.displayTitle, color = Color.White, fontWeight = FontWeight.Bold)
                                Spacer(Modifier.height(5.dp))
                                Text(conversation.lastMessage ?: "گفت‌وگو را شروع کنید",
                                    color = Color(0xFF9BA9BA), fontSize = 13.sp, maxLines = 1)
                            }
                        }
                    }
                }
            }
        }
        if (showNewChat) NewChatDialog(api, token, onDismiss = { showNewChat = false },
            onCreated = { id ->
                showNewChat = false
                refreshInbox()
                scope.launch {
                    try {
                        val fresh = withContext(Dispatchers.IO) { api.conversations(token) }
                        conversations = fresh
                        selected = fresh.firstOrNull { it.id == id }
                    } catch (e: Exception) { error = e.message ?: "گفت‌وگو ساخته شد اما بارگذاری نشد." }
                }
            })
        if (showChannels) ChannelBrowserDialog(api, token, onDismiss = { showChannels = false },
            onJoined = { channel, id, canPost ->
                showChannels = false
                selected = TgmConversation(id, "channel", channel.title, emptyList(), null, canPost)
                refreshInbox()
            }, onCreate = { showChannels = false; showCreateChannel = true })
        if (showCreateChannel) CreateChannelDialog(api, token, onDismiss = { showCreateChannel = false },
            onCreated = { channel ->
                showCreateChannel = false
                selected = TgmConversation(channel.id, "channel", channel.title, emptyList(), null)
                refreshInbox()
            })
        if (showProfile) ProfileDialog(api, token, me, onDismiss = { showProfile = false })
        if (showNotifications) NotificationsDialog(api, token, onDismiss = { showNotifications = false })
        if (showEvents) EventsDialog(api, token, onDismiss = { showEvents = false })
        if (showGifts) GiftCollectionDialog(api, token, onDismiss = { showGifts = false })
    }
}

@Composable
private fun NewChatDialog(
    api: TgmApi, token: String, onDismiss: () -> Unit, onCreated: (String) -> Unit
) {
    var query by remember { mutableStateOf("") }
    var groupTitle by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<TgmContact>>(emptyList()) }
    var selectedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("گفت‌وگوی جدید") },
        text = {
            Column(Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    query, { query = it }, Modifier.fillMaxWidth(),
                    label = { Text("نام یا نام کاربری") }, singleLine = true
                )
                Spacer(Modifier.height(8.dp))
                Button(enabled = query.trim().length >= 2 && !busy, onClick = {
                    busy = true
                    scope.launch {
                        try {
                            results = withContext(Dispatchers.IO) { api.searchUsers(token, query.trim()) }
                            error = null
                        } catch (e: Exception) { error = e.message ?: "جست‌وجو ناموفق بود." }
                        finally { busy = false }
                    }
                }) { Text(if (busy) "در حال جست‌وجو..." else "جست‌وجو") }
                if (results.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Text("برای گروه اعضا را انتخاب کن؛ برای گفت‌وگوی خصوصی روی نام بزن.",
                        color = Color(0xFF91A4B9), fontSize = 12.sp)
                    results.forEach { contact ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(
                                checked = selectedIds.contains(contact.id),
                                onCheckedChange = { checked ->
                                    selectedIds = if (checked) selectedIds + contact.id else selectedIds - contact.id
                                }
                            )
                            TextButton(
                                onClick = {
                                    busy = true
                                    scope.launch {
                                        try {
                                            val id = withContext(Dispatchers.IO) { api.createDirect(token, contact.id) }
                                            onCreated(id)
                                        } catch (e: Exception) { error = e.message ?: "ساخت گفت‌وگو ناموفق بود." }
                                        finally { busy = false }
                                    }
                                },
                                enabled = !busy
                            ) { Text(contact.displayName.ifBlank { contact.username ?: "کاربر ZXERGRAM" } + if (contact.badgeText.isNotBlank()) "  " + contact.badgeText else "") }
                        }
                    }
                }
                if (selectedIds.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        groupTitle, { groupTitle = it.take(80) }, Modifier.fillMaxWidth(),
                        label = { Text("نام گروه") }, singleLine = true
                    )
                    Button(
                        enabled = !busy && groupTitle.isNotBlank(),
                        onClick = {
                            busy = true
                            scope.launch {
                                try {
                                    val id = withContext(Dispatchers.IO) {
                                        api.createGroup(token, groupTitle, selectedIds)
                                    }
                                    onCreated(id)
                                } catch (e: Exception) { error = e.message ?: "ساخت گروه ناموفق بود." }
                                finally { busy = false }
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("ساخت گروه (${selectedIds.size} عضو)") }
                }
                if (error != null) Text(error!!, color = Color(0xFFFF8D8D), fontSize = 12.sp)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("بستن") } }
    )
}


@Composable
private fun ChannelBrowserDialog(
    api: TgmApi, token: String, onDismiss: () -> Unit,
    onJoined: (TgmChannel, String, Boolean) -> Unit, onCreate: () -> Unit
) {
    var query by remember { mutableStateOf("") }
    var channels by remember { mutableStateOf<List<TgmChannel>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) {
        busy = true
        try { channels = withContext(Dispatchers.IO) { api.channels(token) } }
        catch (e: Exception) { error = e.message }
        finally { busy = false }
    }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("کانال‌های عمومی") },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 440.dp)) {
                OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(),
                    label = { Text("جست‌وجوی کانال") }, singleLine = true)
                Row {
                    TextButton(onClick = {
                        busy = true
                        scope.launch {
                            try { channels = withContext(Dispatchers.IO) { api.channels(token, query) }; error = null }
                            catch (e: Exception) { error = e.message }
                            finally { busy = false }
                        }
                    }) { Text("جست‌وجو") }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = onCreate) { Text("ساخت کانال") }
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                LazyColumn {
                    items(channels, key = { it.id }) { channel ->
                        Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                            Text(channel.title, color = Color.White, fontWeight = FontWeight.Bold)
                            Text("@" + channel.slug + " · " + channel.memberCount + " عضو",
                                color = Color(0xFF9BA9BA), fontSize = 12.sp)
                            if (channel.description.isNotBlank()) Text(channel.description,
                                color = Color(0xFF9BA9BA), fontSize = 12.sp)
                            TextButton(enabled = !busy, onClick = {
                                busy = true
                                scope.launch {
                                    try {
                                        val (id, canPost) = withContext(Dispatchers.IO) { api.joinChannel(token, channel.slug) }
                                        onJoined(channel, id, canPost)
                                    } catch (e: Exception) { error = e.message ?: "عضویت ناموفق بود." }
                                    finally { busy = false }
                                }
                            }) { Text("عضویت و بازکردن") }
                            Divider()
                        }
                    }
                }
                if (error != null) Text(error!!, color = Color(0xFFFF8D8D), fontSize = 12.sp)
            }
        }, confirmButton = { TextButton(onClick = onDismiss) { Text("بستن") } })
}

@Composable
private fun CreateChannelDialog(
    api: TgmApi, token: String, onDismiss: () -> Unit, onCreated: (TgmChannel) -> Unit
) {
    var title by remember { mutableStateOf("") }
    var slug by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    AlertDialog(onDismissRequest = onDismiss, title = { Text("ساخت کانال") },
        text = {
            Column {
                OutlinedTextField(title, { title = it.take(80) }, Modifier.fillMaxWidth(), label = { Text("نام کانال") })
                OutlinedTextField(slug, { slug = it.lowercase().filter { ch -> ch.isLetterOrDigit() || ch == '_' }.take(32) },
                    Modifier.fillMaxWidth(), label = { Text("شناسه انگلیسی (۴ تا ۳۲ حرف)") })
                OutlinedTextField(description, { description = it.take(500) }, Modifier.fillMaxWidth(),
                    label = { Text("توضیحات") }, maxLines = 3)
                if (error != null) Text(error!!, color = Color(0xFFFF8D8D), fontSize = 12.sp)
            }
        }, confirmButton = {
            Button(enabled = !busy && title.trim().length >= 2 && slug.length >= 4, onClick = {
                busy = true
                scope.launch {
                    try {
                        val channel = withContext(Dispatchers.IO) { api.createChannel(token, title, slug, description) }
                        onCreated(channel)
                    } catch (e: Exception) { error = e.message ?: "ساخت کانال ناموفق بود." }
                    finally { busy = false }
                }
            }) { Text(if (busy) "در حال ساخت..." else "ساخت") }
        }, dismissButton = { TextButton(onClick = onDismiss) { Text("انصراف") } })
}

@Composable
private fun ProfileDialog(api: TgmApi, token: String, me: TgmUser, onDismiss: () -> Unit) {
    var displayName by remember { mutableStateOf(me.displayName) }
    var username by remember { mutableStateOf("") }
    var bio by remember { mutableStateOf("") }
    var badgeLabels by remember { mutableStateOf<List<String>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(token) {
        try {
            val p = withContext(Dispatchers.IO) { api.profile(token) }
            displayName = p.displayName
            username = p.username ?: ""
            bio = p.bio
            badgeLabels = buildList { if (p.verified) add("✓ تأیید هویت"); if (p.major) add("★ میجر"); if (p.official) add("◆ رسمی"); if (p.creator) add("✦ سازنده محتوا") }
        } catch (e: Exception) { error = e.message }
        finally { loading = false }
    }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("پروفایل من") },
        text = {
            Column {
                Text(me.phone, color = Color(0xFF9BA9BA), fontSize = 12.sp)
                if (badgeLabels.isNotEmpty()) Text(badgeLabels.joinToString("   "), color = Color(0xFF67D5C2), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                OutlinedTextField(displayName, { displayName = it.take(60) }, Modifier.fillMaxWidth(), label = { Text("نام نمایشی") })
                OutlinedTextField(username, { username = it.filter { ch -> ch.isLetterOrDigit() || ch == '_' }.take(32) },
                    Modifier.fillMaxWidth(), label = { Text("نام کاربری") })
                OutlinedTextField(bio, { bio = it.take(160) }, Modifier.fillMaxWidth(), label = { Text("درباره من") }, maxLines = 3)
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (error != null) Text(error!!, color = Color(0xFFFF8D8D), fontSize = 12.sp)
            }
        }, confirmButton = {
            Button(enabled = !busy && !loading && displayName.isNotBlank(), onClick = {
                busy = true
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) { api.updateProfile(token, displayName, username, bio) }
                        onDismiss()
                    } catch (e: Exception) { error = e.message ?: "ذخیره پروفایل ناموفق بود." }
                    finally { busy = false }
                }
            }) { Text(if (busy) "در حال ذخیره..." else "ذخیره") }
        }, dismissButton = { TextButton(onClick = onDismiss) { Text("بستن") } })
}

@Composable
private fun NotificationsDialog(api: TgmApi, token: String, onDismiss: () -> Unit) {
    var notifications by remember { mutableStateOf<List<TgmNotification>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(token) {
        try { notifications = withContext(Dispatchers.IO) { api.notifications(token) } }
        catch (e: Exception) { error = e.message ?: "دریافت اعلان‌ها ناموفق بود." }
        finally { loading = false }
    }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("اعلان‌ها") },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 440.dp)) {
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (error != null) Text(error!!, color = Color(0xFFFF8D8D))
                if (!loading && notifications.isEmpty()) Text("اعلان تازه‌ای وجود ندارد.", color = Color(0xFF9BA9BA))
                LazyColumn {
                    items(notifications, key = { it.id }) { item ->
                        Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(item.title, color = Color.White, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                                if (!item.read) Text("جدید", color = Color(0xFF67D5C2), fontSize = 11.sp)
                            }
                            if (item.body.isNotBlank()) Text(item.body, color = Color(0xFF9BA9BA), fontSize = 12.sp)
                            if (!item.read) TextButton(onClick = {
                                scope.launch {
                                    try {
                                        withContext(Dispatchers.IO) { api.markNotificationRead(token, item.id) }
                                        notifications = notifications.map { if (it.id == item.id) it.copy(read = true) else it }
                                    } catch (e: Exception) { error = e.message }
                                }
                            }) { Text("خوانده شد") }
                            Divider()
                        }
                    }
                }
            }
        }, confirmButton = { TextButton(onClick = onDismiss) { Text("بستن") } })
}

@Composable
private fun EventsDialog(api: TgmApi, token: String, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    var events by remember { mutableStateOf<List<TgmEvent>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(token) {
        try { events = withContext(Dispatchers.IO) { api.events(token) } }
        catch (e: Exception) { error = e.message ?: "دریافت رویدادها ناموفق بود." }
        finally { loading = false }
    }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("رویدادها و یادآورها") },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 440.dp)) {
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (error != null) Text(error!!, color = Color(0xFFFF8D8D))
                if (!loading && events.isEmpty()) Text("فعلاً رویدادی ثبت نشده است.", color = Color(0xFF9BA9BA))
                LazyColumn {
                    items(events, key = { it.id }) { event ->
                        Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                            Text(event.title, color = Color.White, fontWeight = FontWeight.Bold)
                            if (event.body.isNotBlank()) Text(event.body, color = Color(0xFF9BA9BA), fontSize = 12.sp)
                            Text(event.startsAt, color = Color(0xFF8C9EFF), fontSize = 11.sp)
                            TextButton(enabled = !event.reminderSet, onClick = {
                                scope.launch {
                                    try {
                                        withContext(Dispatchers.IO) { api.setEventReminder(token, event.id) }
                                        val triggerAt = OffsetDateTime.parse(event.startsAt).toInstant().toEpochMilli()
                                        EventReminderScheduler.schedule(context, event.id, event.title, triggerAt)
                                        if (Build.VERSION.SDK_INT >= 33 &&
                                            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                                            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                                        }
                                        events = events.map { if (it.id == event.id) it.copy(reminderSet = true) else it }
                                    } catch (e: Exception) { error = e.message ?: "تنظیم یادآور ناموفق بود." }
                                }
                            }) { Text(if (event.reminderSet) "یادآور فعال است" else "یادآوری در زمان رویداد") }
                            Divider()
                        }
                    }
                }
            }
        }, confirmButton = { TextButton(onClick = onDismiss) { Text("بستن") } })
}

@Composable
private fun GiftCollectionDialog(api: TgmApi, token: String, onDismiss: () -> Unit) {
    var gifts by remember { mutableStateOf<List<TgmGift>>(emptyList()) }
    var query by remember { mutableStateOf("") }
    var contacts by remember { mutableStateOf<List<TgmContact>>(emptyList()) }
    var selectedRecipient by remember { mutableStateOf<TgmContact?>(null) }
    var loading by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(token) {
        try { gifts = withContext(Dispatchers.IO) { api.myGifts(token) } }
        catch (e: Exception) { error = e.message ?: "دریافت گیفت‌ها ناموفق بود." }
        finally { loading = false }
    }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("مجموعه گیفت‌های من") },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 480.dp)) {
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (error != null) Text(error!!, color = Color(0xFFFF8D8D), fontSize = 12.sp)
                if (gifts.isEmpty() && !loading) Text("هنوز گیفتی نداری.", color = Color(0xFF9BA9BA))
                LazyColumn(Modifier.weight(1f, fill = false)) {
                    items(gifts, key = { it.id }) { gift ->
                        Column(Modifier.fillMaxWidth().padding(vertical = 7.dp)) {
                            Text("${gift.title} · #${gift.serialNumber}", color = Color.White, fontWeight = FontWeight.SemiBold)
                            if (selectedRecipient != null) {
                                TextButton(enabled = !busy, onClick = {
                                    busy = true
                                    scope.launch {
                                        try {
                                            withContext(Dispatchers.IO) { api.transferGift(token, gift.id, selectedRecipient!!.id) }
                                            gifts = withContext(Dispatchers.IO) { api.myGifts(token) }
                                            error = "گیفت برای ${selectedRecipient!!.displayName} ارسال شد."
                                        } catch (e: Exception) { error = e.message ?: "ارسال گیفت ناموفق بود." }
                                        finally { busy = false }
                                    }
                                }) { Text("ارسال به ${selectedRecipient!!.displayName}") }
                            }
                            Divider()
                        }
                    }
                }
                Text("ارسال هدیه به کاربر", color = Color.White, fontWeight = FontWeight.Bold)
                OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), label = { Text("نام کاربری یا نام") }, singleLine = true)
                Row {
                    TextButton(enabled = !busy && query.trim().length >= 2, onClick = {
                        busy = true
                        scope.launch {
                            try { contacts = withContext(Dispatchers.IO) { api.searchUsers(token, query.trim()) }; error = null }
                            catch (e: Exception) { error = e.message }
                            finally { busy = false }
                        }
                    }) { Text("جست‌وجو") }
                    if (selectedRecipient != null) TextButton(onClick = { selectedRecipient = null }) { Text("تغییر گیرنده") }
                }
                contacts.forEach { contact ->
                    TextButton(onClick = { selectedRecipient = contact }, modifier = Modifier.fillMaxWidth()) {
                        Text((if (selectedRecipient?.id == contact.id) "✓ " else "") + contact.displayName + (contact.username?.let { " · @$it" } ?: "") + if (contact.badgeText.isNotBlank()) "  " + contact.badgeText else "")
                    }
                }
            }
        }, confirmButton = { TextButton(onClick = onDismiss) { Text("بستن") } })
}


@Composable
private fun AttachmentPreview(api: TgmApi, token: String, conversationId: String, attachment: TgmAttachment) {
    var url by remember(attachment.id) { mutableStateOf<String?>(null) }
    var failed by remember(attachment.id) { mutableStateOf(false) }
    val context = LocalContext.current
    val imageLoader = remember { ImageLoader.Builder(context).components { add(GifDecoder.Factory()) }.build() }
    LaunchedEffect(attachment.id) {
        runCatching { withContext(Dispatchers.IO) { api.mediaDownloadUrl(token, conversationId, attachment.id) } }
            .onSuccess { url = it }.onFailure { failed = true }
    }
    when {
        url == null && !failed -> Text("در حال آماده‌سازی ${attachment.filename}…", color = Color(0xFF8C9EFF), fontSize = 11.sp)
        url != null && attachment.contentType.startsWith("image/") -> AsyncImage(
            model = url, imageLoader = imageLoader, contentDescription = attachment.filename,
            contentScale = ContentScale.Fit, modifier = Modifier.sizeIn(maxWidth = 220.dp, maxHeight = 220.dp))
        url != null -> TextButton(onClick = { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }) {
            Text("📎 ${attachment.filename}", color = Color(0xFF8C9EFF), fontSize = 12.sp)
        }
        else -> Text("فایل در دسترس نیست", color = Color(0xFFFF8D8D), fontSize = 11.sp)
    }
}

@Composable
private fun EmojiPackDialog(api: TgmApi, token: String, onDismiss: () -> Unit, onSendEmoji: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var mine by remember { mutableStateOf<List<TgmEmojiPack>>(emptyList()) }
    var publicPacks by remember { mutableStateOf<List<TgmEmojiPack>>(emptyList()) }
    var installed by remember { mutableStateOf<List<TgmEmojiPack>>(emptyList()) }
    var title by remember { mutableStateOf("") }
    var shortName by remember { mutableStateOf("") }
    var emojiText by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    fun reload() { scope.launch {
        try {
            val data = withContext(Dispatchers.IO) { Triple(api.myEmojiPacks(token), api.publicEmojiPacks(token), api.installedEmojiPacks(token)) }
            mine = data.first; publicPacks = data.second; installed = data.third
        } catch (e: Exception) { error = e.message ?: "دریافت پک‌های ایموجی ناموفق بود." }
    } }
    LaunchedEffect(Unit) { reload() }
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text("Emoji Packs · پک‌های ایموجی", color = Color.White, fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 500.dp).verticalScroll(rememberScrollState())) {
                Text("ساخت پک مستقل ایموجی", color = Color(0xFF67D5C2), fontWeight = FontWeight.Bold)
                OutlinedTextField(title, { title = it.take(64) }, Modifier.fillMaxWidth(), label = { Text("نام پک") }, singleLine = true)
                OutlinedTextField(shortName, { shortName = it.lowercase().filter { c -> c.isLetterOrDigit() || c == '_' }.take(40) }, Modifier.fillMaxWidth(), label = { Text("شناسه انگلیسی") }, singleLine = true)
                OutlinedTextField(emojiText, { emojiText = it.take(1500) }, Modifier.fillMaxWidth(), label = { Text("ایموجی‌ها را با فاصله یا ویرگول جدا کن") }, minLines = 2)
                Button(enabled = !busy && title.isNotBlank() && shortName.length in 4..40 && emojiText.isNotBlank(), onClick = {
                    val items = emojiText.split(Regex("[,\\s]+")).filter { it.isNotBlank() }.distinct().take(100)
                    scope.launch {
                        busy = true; error = null
                        try {
                            val pack = withContext(Dispatchers.IO) { api.createEmojiPack(token, title, shortName, items) }
                            withContext(Dispatchers.IO) { api.publishEmojiPack(token, pack.id); api.installEmojiPack(token, pack.id) }
                            title = ""; shortName = ""; emojiText = ""; reload()
                        } catch (e: Exception) { error = e.message ?: "ساخت پک ایموجی ناموفق بود." }
                        finally { busy = false }
                    }
                }, modifier = Modifier.fillMaxWidth()) { Text("ساخت و انتشار پک") }
                Spacer(Modifier.height(12.dp))
                Text("پک‌های من", color = Color(0xFF67D5C2), fontWeight = FontWeight.Bold)
                mine.forEach { pack ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(pack.title, color = Color.White, modifier = Modifier.weight(1f))
                        Text(pack.emojis.joinToString(" "), color = Color(0xFFCBD5E1), fontSize = 16.sp)
                    }
                }
                Spacer(Modifier.height(10.dp))
                Text("ایموجی‌های نصب‌شده · برای ارسال لمس کن", color = Color(0xFF67D5C2), fontWeight = FontWeight.Bold)
                installed.forEach { pack ->
                    Text(pack.title, color = Color.White, fontSize = 12.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                        pack.emojis.forEach { emoji -> TextButton(onClick = { onSendEmoji(emoji) }, contentPadding = PaddingValues(2.dp)) { Text(emoji, fontSize = 22.sp) } }
                    }
                }
                Text("پک‌های عمومی", color = Color(0xFF67D5C2), fontWeight = FontWeight.Bold)
                publicPacks.filter { item -> installed.none { it.id == item.id } && mine.none { it.id == item.id } }.forEach { pack ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) { Text(pack.title, color = Color.White); Text(pack.emojis.take(8).joinToString(" "), color = Color(0xFF91A4B9)) }
                        TextButton(onClick = { scope.launch {
                            try { withContext(Dispatchers.IO) { api.installEmojiPack(token, pack.id) }; reload() }
                            catch (e: Exception) { error = e.message ?: "نصب پک ناموفق بود." }
                        } }) { Text("نصب") }
                    }
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (error != null) Text(error!!, color = Color(0xFFFF8D8D), fontSize = 12.sp)
            }
        }, confirmButton = { TextButton(onClick = onDismiss) { Text("بستن") } })
}

@Composable
private fun StickerMessage(api: TgmApi, token: String, stickerId: String) {
    var media by remember(stickerId) { mutableStateOf<TgmStickerMedia?>(null) }
    var failed by remember(stickerId) { mutableStateOf(false) }
    val context = LocalContext.current
    LaunchedEffect(stickerId) {
        runCatching { withContext(Dispatchers.IO) { api.stickerMedia(token, stickerId) } }
            .onSuccess { media = it }.onFailure { failed = true }
    }
    when {
        media == null && !failed -> CircularProgressIndicator(Modifier.size(28.dp), color = Color(0xFF67D5C2))
        media?.contentType?.startsWith("image/") == true -> AsyncImage(model = media!!.url, contentDescription = media!!.filename,
            contentScale = ContentScale.Fit, modifier = Modifier.sizeIn(maxWidth = 180.dp, maxHeight = 180.dp))
        media != null -> TextButton(onClick = { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(media!!.url))) }) {
            Text("استیکر متحرک · باز کردن", color = Color(0xFF67D5C2))
        }
        else -> Text("استیکر در دسترس نیست", color = Color(0xFFFF8D8D), fontSize = 12.sp)
    }
}
@Composable
private fun ZestickerManagerDialog(api: TgmApi, token: String, onDismiss: () -> Unit, onSendSticker: (TgmStickerItem) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var packs by remember { mutableStateOf<List<TgmStickerPack>>(emptyList()) }
    var publicPacks by remember { mutableStateOf<List<TgmStickerPack>>(emptyList()) }
    var installedPacks by remember { mutableStateOf<List<TgmStickerPack>>(emptyList()) }
    var selectedItems by remember { mutableStateOf<List<TgmStickerItem>>(emptyList()) }
    var viewingPack by remember { mutableStateOf<TgmStickerPack?>(null) }
    var title by remember { mutableStateOf("") }
    var shortName by remember { mutableStateOf("") }
    var selectedPackId by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    fun reload() {
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    Triple(api.myStickerPacks(token), api.publicStickerPacks(token), api.installedStickerPacks(token))
                }
                packs = result.first
                publicPacks = result.second
                installedPacks = result.third
            } catch (e: Exception) {
                error = e.message ?: "دریافت پک‌ها ناموفق بود."
            }
        }
    }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && selectedPackId != null) {
            scope.launch {
                busy = true
                error = null
                try {
                    val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                        ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null } ?: "sticker"
                    val ext = name.substringAfterLast('.', "").lowercase()
                    val type = when (ext) {
                        "png" -> "image/png"
                        "jpg", "jpeg" -> "image/jpeg"
                        "webp" -> "image/webp"
                        "tgs" -> "application/x-tgsticker"
                        else -> throw IllegalArgumentException("فقط PNG، JPG، WebP و TGS پشتیبانی می‌شوند.")
                    }
                    val bytes = withContext(Dispatchers.IO) {
                        context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                            ?: throw IllegalStateException("خواندن فایل ممکن نشد.")
                    }
                    if (bytes.isEmpty() || bytes.size > 5 * 1024 * 1024) {
                        throw IllegalArgumentException("حجم فایل باید حداکثر ۵ مگابایت باشد.")
                    }
                    val (id, url) = withContext(Dispatchers.IO) {
                        api.createStickerUploadIntent(token, selectedPackId!!, name, type, bytes.size.toLong())
                    }
                    withContext(Dispatchers.IO) {
                        api.uploadPresigned(url, bytes, type)
                        api.completeStickerUpload(token, id)
                    }
                    reload()
                } catch (e: Exception) {
                    error = e.message ?: "افزودن استیکر ناموفق بود."
                } finally {
                    busy = false
                }
            }
        }
    }

    LaunchedEffect(Unit) { reload() }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Zesticker", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 21.sp)
                    Spacer(Modifier.width(8.dp))
                    Surface(color = Color(0xFF168FCA), shape = RoundedCornerShape(50)) {
                        Text("✓", color = Color.White, modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp), fontSize = 12.sp)
                    }
                }
                Text("ساخت و مدیریت پک استیکر", color = Color(0xFF91A4B9), fontSize = 11.sp)
            }
        },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
                Text("پک جدید", color = Color(0xFF67D5C2), fontWeight = FontWeight.Bold)
                OutlinedTextField(title, { title = it.take(64) }, Modifier.fillMaxWidth(), label = { Text("نام پک") }, singleLine = true)
                OutlinedTextField(
                    shortName,
                    { shortName = it.lowercase().filter { ch -> ch.isLetterOrDigit() || ch == '_' }.take(40) },
                    Modifier.fillMaxWidth(), label = { Text("شناسه انگلیسی (۴ تا ۴۰ حرف)") }, singleLine = true
                )
                Button(
                    enabled = !busy && title.isNotBlank() && shortName.length in 4..40,
                    onClick = {
                        scope.launch {
                            busy = true
                            error = null
                            try {
                                val pack = withContext(Dispatchers.IO) { api.createStickerPack(token, title, shortName) }
                                title = ""
                                shortName = ""
                                selectedPackId = pack.id
                                reload()
                            } catch (e: Exception) {
                                error = e.message ?: "ساخت پک ناموفق بود."
                            } finally {
                                busy = false
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("ساخت پک") }

                Spacer(Modifier.height(12.dp))
                Text("پک‌های من", color = Color(0xFF67D5C2), fontWeight = FontWeight.Bold)
                if (packs.isEmpty()) Text("هنوز پک استیکری نساخته‌ای.", color = Color(0xFF91A4B9), fontSize = 12.sp)
                packs.forEach { pack ->
                    Surface(
                        color = if (selectedPackId == pack.id) Color(0xFF203B45) else Color(0xFF202C3B),
                        shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
                    ) {
                        Column(Modifier.padding(10.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(pack.title, color = Color.White, fontWeight = FontWeight.SemiBold)
                                    Text("@${pack.shortName} · ${pack.stickerCount} استیکر · ${if (pack.published) "منتشرشده" else "پیش‌نویس"}",
                                        color = Color(0xFF91A4B9), fontSize = 10.sp)
                                }
                                TextButton(onClick = { selectedPackId = pack.id }) {
                                    Text(if (selectedPackId == pack.id) "انتخاب شد" else "انتخاب")
                                }
                            }
                            if (selectedPackId == pack.id && !pack.published) {
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    OutlinedButton(
                                        enabled = !busy,
                                        onClick = { filePicker.launch(arrayOf("*/*")) },
                                        modifier = Modifier.weight(1f)
                                    ) { Text("افزودن فایل") }
                                    Button(
                                        enabled = !busy && pack.stickerCount > 0,
                                        onClick = {
                                            scope.launch {
                                                busy = true
                                                try {
                                                    withContext(Dispatchers.IO) { api.publishStickerPack(token, pack.id); api.installStickerPack(token, pack.id) }
                                                    reload()
                                                } catch (e: Exception) {
                                                    error = e.message ?: "انتشار پک ناموفق بود."
                                                } finally {
                                                    busy = false
                                                }
                                            }
                                        },
                                        modifier = Modifier.weight(1f)
                                    ) { Text("انتشار پک") }
                                }
                            }
                        }
                    }
                }

                Spacer(Modifier.height(14.dp))
                Text("استیکرهای نصب‌شده · برای ارسال انتخاب کن", color = Color(0xFF67D5C2), fontWeight = FontWeight.Bold)
installedPacks.forEach { pack ->
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(pack.title, color = Color.White, fontWeight = FontWeight.SemiBold)
            Text("${pack.stickerCount} استیکر", color = Color(0xFF91A4B9), fontSize = 10.sp)
        }
        TextButton(onClick = {
            scope.launch {
                busy = true
                try { selectedItems = withContext(Dispatchers.IO) { api.stickerPackItems(token, pack.id) }; viewingPack = pack }
                catch (e: Exception) { error = e.message ?: "بارگذاری استیکرها ناموفق بود." }
                finally { busy = false }
            }
        }) { Text("مشاهده") }
        TextButton(onClick = {
            scope.launch {
                try { withContext(Dispatchers.IO) { api.uninstallStickerPack(token, pack.id) }; reload() }
                catch (e: Exception) { error = e.message ?: "حذف پک ناموفق بود." }
            }
        }) { Text("حذف") }
    }
}
if (viewingPack != null) {
    Text("محتویات ${viewingPack!!.title}", color = Color.White, fontWeight = FontWeight.Bold)
    selectedItems.forEach { sticker ->
        Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(sticker.filename, color = Color(0xFFCBD5E1), modifier = Modifier.weight(1f), fontSize = 11.sp)
            Button(onClick = { onSendSticker(sticker) }) { Text("ارسال") }
        }
    }
}

Text("پک‌های عمومی", color = Color(0xFF67D5C2), fontWeight = FontWeight.Bold)
                if (publicPacks.isEmpty()) Text("فعلاً پک عمومی منتشرشده‌ای وجود ندارد.", color = Color(0xFF91A4B9), fontSize = 12.sp)
                publicPacks.filter { item -> packs.none { it.id == item.id } }.forEach { pack ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(pack.title, color = Color.White, fontWeight = FontWeight.SemiBold)
                            Text("@${pack.shortName} · ${pack.stickerCount} استیکر", color = Color(0xFF91A4B9), fontSize = 10.sp)
                        }
                        if (installedPacks.any { it.id == pack.id }) {
                            Text("نصب‌شده ✓", color = Color(0xFF67D5C2), fontSize = 11.sp)
                        } else {
                            OutlinedButton(enabled = !busy, onClick = {
                                scope.launch {
                                    busy = true
                                    try {
                                        withContext(Dispatchers.IO) { api.installStickerPack(token, pack.id) }
                                        reload()
                                    } catch (e: Exception) {
                                        error = e.message ?: "نصب پک ناموفق بود."
                                    } finally {
                                        busy = false
                                    }
                                }
                            }) { Text("نصب") }
                        }
                    }
                }

                Text("فرمت‌های استیکر: PNG، JPG، WebP و TGS. GIF قابلیت جداگانه‌ای است.",
                    color = Color(0xFF718096), fontSize = 10.sp, lineHeight = 15.sp)
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (error != null) Text(error!!, color = Color(0xFFFF8D8D), fontSize = 12.sp)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("بستن") } }
    )
}
