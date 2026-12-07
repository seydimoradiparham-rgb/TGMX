package com.tgmx.app

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.runtime.CompositionLocalProvider

private val Night = Color(0xFF0B1020)
private val SurfaceOne = Color(0xFF141C30)
private val SurfaceTwo = Color(0xFF1B2740)
private val Cyan = Color(0xFF55D8F2)
private val Violet = Color(0xFF9B8CFF)
private val Mint = Color(0xFF62D6B0)
private val MainText = Color(0xFFF2F6FF)
private val MutedText = Color(0xFF93A2BC)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { TGMXTheme { TGMXRoot() } }
    }
}

@Composable
private fun TGMXTheme(content: @Composable () -> Unit) {
    val scheme = darkColorScheme(
        primary = Cyan,
        secondary = Violet,
        tertiary = Mint,
        background = Night,
        surface = SurfaceOne,
        onPrimary = Night,
        onSecondary = Night,
        onBackground = MainText,
        onSurface = MainText
    )
    MaterialTheme(colorScheme = scheme) {
        Surface(modifier = Modifier.fillMaxSize(), color = Night) { content() }
    }
}

private data class ChatItem(
    val name: String,
    val message: String,
    val time: String,
    val unread: Int,
    val initials: String,
    val online: Boolean,
    val id: String? = null
)

private val sampleChats = listOf(
    ChatItem("گروه توسعه ZXERGRAM", "نسخه جدید رابط کاربری آماده شد ✨", "۱۲:۴۸", 3, "T", true),
    ChatItem("آرمان", "فایل طراحی رو بررسی کردم", "۱۱:۲۶", 0, "آ", true),
    ChatItem("تیم محصول", "جلسه طراحی پنل ادمین", "دیروز", 1, "P", false),
    ChatItem("سارا", "عالیه، منتظر نسخه بعدی‌ام", "دیروز", 0, "س", false),
    ChatItem("اطلاع‌رسانی ZXERGRAM", "به فضای مستقل خودت خوش اومدی", "شنبه", 0, "✦", false)
)

@Composable
private fun LoginScreen(onAuthenticated: (String, String, String) -> Unit) {
    val context = LocalContext.current
    val settings = remember { context.getSharedPreferences("tgmx_settings", 0) }
    var apiUrl by remember { mutableStateOf(settings.getString("api_url", BuildConfig.TGMX_API_BASE_URL) ?: BuildConfig.TGMX_API_BASE_URL) }
    var phone by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var activationCode by remember { mutableStateOf("") }
    var displayName by remember { mutableStateOf("") }
    var activationMode by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        Column(Modifier.fillMaxSize().background(Night).verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.Center) {
            Text("ZXERGRAM", color = Cyan, fontSize = 34.sp, fontWeight = FontWeight.ExtraBold)
            Text("ورود به فضای مستقل گفتگوها", color = MainText, fontSize = 19.sp, fontWeight = FontWeight.Bold)
            Text(if (activationMode) "کد یک‌بارمصرفی را وارد کن که مدیر برای حسابت ساخته است." else "با شماره و رمز حساب ZXERGRAM وارد شو.", color = MutedText, fontSize = 12.sp)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { activationMode = false; error = null }, modifier = Modifier.weight(1f)) { Text("ورود", color = if (!activationMode) Cyan else MutedText) }
                TextButton(onClick = { activationMode = true; error = null }, modifier = Modifier.weight(1f)) { Text("فعال‌سازی حساب", color = if (activationMode) Cyan else MutedText) }
            }
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(value = apiUrl, onValueChange = { apiUrl = it.take(240) }, label = { Text("آدرس HTTPS سرور ZXERGRAM") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            OutlinedTextField(value = phone, onValueChange = { phone = it }, label = { Text("شماره با کد کشور") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            if (activationMode) {
                OutlinedTextField(value = activationCode, onValueChange = { activationCode = it.take(128) }, label = { Text("کد فعال‌سازی") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                OutlinedTextField(value = displayName, onValueChange = { displayName = it.take(60) }, label = { Text("نام نمایشی (اختیاری)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            }
            OutlinedTextField(value = password, onValueChange = { password = it }, label = { Text("رمز عبور (حداقل ۱۰ کاراکتر)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            error?.let { Text(it, color = Color(0xFFFF8B8B), fontSize = 12.sp) }
            Button(onClick = {
                busy = true
                error = null
                scope.launch {
                    try {
                        TGMXApi.configureBaseUrl(apiUrl)
                        settings.edit().putString("api_url", apiUrl.trim()).apply()
                        val response = if (activationMode) TGMXApi.activate(phone.trim(), activationCode.trim(), password, displayName.trim())
                            else TGMXApi.login(phone.trim(), password)
                        onAuthenticated(response.getString("accessToken"), response.getString("refreshToken"), response.getJSONObject("user").optString("role", "user"))
                    }
                    catch (e: Exception) { error = e.message ?: "ورود ناموفق بود" }
                    finally { busy = false }
                }
            }, enabled = !busy && phone.startsWith("+") && password.length >= 10 && (!activationMode || activationCode.length >= 20), modifier = Modifier.fillMaxWidth()) {
                if (busy) CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                else Text(if (activationMode) "فعال‌سازی و ورود" else "ورود")
            }
            Text("نشانی سرور با پارامتر Build به نام TGMX_API_BASE_URL تنظیم می‌شود.", color = MutedText, fontSize = 10.sp)
        }
    }
}

@Composable
private fun TGMXRoot() {
    val context = LocalContext.current
    val settings = remember(context) { context.getSharedPreferences("tgmx_settings", 0) }
    val storedSession = remember(context) { SessionStore.load(context) }
    val savedApiUrl = remember { settings.getString("api_url", BuildConfig.TGMX_API_BASE_URL) ?: BuildConfig.TGMX_API_BASE_URL }
    var accessToken by remember { mutableStateOf<String?>(null) }
    var refreshToken by remember { mutableStateOf(storedSession?.refreshToken) }
    var accountRole by remember { mutableStateOf(storedSession?.role ?: "user") }
    var restoringSession by remember { mutableStateOf(storedSession != null) }
    val rootScope = rememberCoroutineScope()

    LaunchedEffect(storedSession) {
        if (storedSession != null) {
            try {
                TGMXApi.configureBaseUrl(savedApiUrl)
                val refreshed = TGMXApi.refreshSession(storedSession.refreshToken)
                val newAccess = refreshed.getString("accessToken")
                val newRefresh = refreshed.getString("refreshToken")
                SessionStore.save(context, newAccess, newRefresh, storedSession.role)
                accessToken = newAccess
                refreshToken = newRefresh
                accountRole = storedSession.role
            } catch (_: Exception) {
                SessionStore.clear(context)
                accessToken = null
                refreshToken = null
                accountRole = "user"
            } finally {
                restoringSession = false
            }
        }
    }

    LaunchedEffect(refreshToken) {
        val activeRefreshToken = refreshToken ?: return@LaunchedEffect
        while (true) {
            delay(12 * 60 * 1000L)
            try {
                val refreshed = TGMXApi.refreshSession(activeRefreshToken)
                val newAccess = refreshed.getString("accessToken")
                val newRefresh = refreshed.getString("refreshToken")
                SessionStore.save(context, newAccess, newRefresh, accountRole)
                accessToken = newAccess
                refreshToken = newRefresh
            } catch (_: Exception) {
                SessionStore.clear(context)
                accessToken = null
                refreshToken = null
                accountRole = "user"
                break
            }
        }
    }

    if (restoringSession) {
        Box(Modifier.fillMaxSize().background(Night), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = Cyan)
        }
        return
    }
    if (accessToken == null) {
        LoginScreen(onAuthenticated = { token, refresh, role ->
            SessionStore.save(context, token, refresh, role)
            accessToken = token
            refreshToken = refresh
            accountRole = role
        })
        return
    }
    var tab by remember { mutableStateOf("chats") }
    var selectedChat by remember { mutableStateOf<ChatItem?>(null) }
    var conversationRefresh by remember { mutableIntStateOf(0) }
    DisposableEffect(accessToken) {
        val socket = TGMXApi.connectRealtime(accessToken!!) {
            Handler(Looper.getMainLooper()).post { conversationRefresh++ }
        }
        onDispose { socket.close(1000, "screen closed") }
    }
    var showNewChat by remember { mutableStateOf(false) }
    var showAdmin by remember { mutableStateOf(false) }

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        when {
            selectedChat != null -> ChatScreen(chat = selectedChat!!, token = accessToken!!, realtimeSignal = conversationRefresh, onBack = { selectedChat = null })
            showNewChat -> NewChatScreen(token = accessToken!!, onBack = { showNewChat = false }, onCreated = { chat -> selectedChat = chat; showNewChat = false })
            showAdmin && accountRole == "admin" -> AdminDashboard(token = accessToken!!, onBack = { showAdmin = false })
            else -> Scaffold(
                containerColor = Night,
                bottomBar = {
                    NavigationBar(containerColor = SurfaceOne, contentColor = MutedText) {
                        NavigationBarItem(selected = tab == "chats", onClick = { tab = "chats" },
                            icon = { Icon(Icons.Filled.ChatBubble, null) }, label = { Text("گفتگوها") })
                        NavigationBarItem(selected = tab == "contacts", onClick = { tab = "contacts" },
                            icon = { Icon(Icons.Filled.People, null) }, label = { Text("مخاطبین") })
                        NavigationBarItem(selected = tab == "shop", onClick = { tab = "shop" },
                            icon = { Icon(Icons.Filled.AutoAwesome, null) }, label = { Text("ویترین") })
                        NavigationBarItem(selected = tab == "profile", onClick = { tab = "profile" },
                            icon = { Icon(Icons.Filled.Person, null) }, label = { Text("پروفایل") })
                    }
                }
            ) { padding ->
                Box(Modifier.fillMaxSize().padding(padding)) {
                    when (tab) {
                        "chats" -> ChatList(token = accessToken!!, realtimeSignal = conversationRefresh, onOpen = { selectedChat = it }, onNewChat = { showNewChat = true })
                        "contacts" -> NewChatScreen(token = accessToken!!, onBack = { tab = "chats" }, onCreated = { selectedChat = it }, screenTitle = "مخاطبین")
                        "shop" -> StorePage(token = accessToken!!)
                        else -> ProfilePage(
                            onAdmin = { showAdmin = true },
                            onLogout = {
                                val currentRefresh = refreshToken
                                rootScope.launch {
                                    if (!currentRefresh.isNullOrBlank()) runCatching { TGMXApi.logout(currentRefresh) }
                                    SessionStore.clear(context)
                                    accessToken = null
                                    refreshToken = null
                                    accountRole = "user"
                                }
                            },
                            isAdmin = accountRole == "admin",
                            token = accessToken!!
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TopHeader(title: String, subtitle: String? = null, action: @Composable (() -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 18.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = MainText, fontSize = 25.sp, fontWeight = FontWeight.Bold)
            if (subtitle != null) Text(subtitle, color = MutedText, fontSize = 12.sp)
        }
        action?.invoke()
    }
}

@Composable
private fun ChatList(token: String, realtimeSignal: Int, onOpen: (ChatItem) -> Unit, onNewChat: () -> Unit) {
    var chats by remember { mutableStateOf<List<ChatItem>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    LaunchedEffect(token, refresh, realtimeSignal) {
        loading = true
        try {
            val result = TGMXApi.conversations(token)
            val mapped = mutableListOf<ChatItem>()
            for (i in 0 until result.length()) {
                val item = result.optJSONObject(i) ?: continue
                val last = item.optJSONObject("last_message")
                val title = item.optString("title").takeIf { it.isNotBlank() } ?: "گفتگوی ZXERGRAM"
                mapped += ChatItem(name = title, message = last?.optString("body") ?: "هنوز پیامی ارسال نشده",
                    time = last?.optString("createdAt")?.take(16)?.replace("T", " ") ?: "",
                    unread = 0, initials = title.take(1), online = false, id = item.optString("id"))
            }
            chats = mapped
            error = null
        } catch (e: Exception) { error = e.message ?: "دریافت گفتگوها ناموفق بود" }
        finally { loading = false }
    }
    Column(Modifier.fillMaxSize()) {
        TopHeader("گفتگوها", "ارتباطاتت، در فضای خودت", {
            Row {
                IconButton(onClick = onNewChat) { Icon(Icons.Filled.Add, "گفتگوی جدید", tint = Cyan) }
                IconButton(onClick = { refresh++ }) { Icon(Icons.Filled.Refresh, "تازه‌سازی", tint = MainText) }
            }
        })
        Surface(Modifier.fillMaxWidth().padding(horizontal = 16.dp), color = SurfaceOne, shape = RoundedCornerShape(18.dp)) {
            Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Bolt, null, tint = Cyan)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text("ZXERGRAM؛ ارتباط مستقل", color = MainText, fontWeight = FontWeight.SemiBold)
                    Text("گفتگوهای دریافت‌شده از سرور اختصاصی ZXERGRAM", color = MutedText, fontSize = 11.sp)
                }
            }
        }
        when {
            loading -> Text("در حال دریافت گفتگوها…", color = MutedText, modifier = Modifier.padding(20.dp))
            error != null -> Text(error!!, color = Color(0xFFFF8B8B), modifier = Modifier.padding(20.dp))
            chats.isEmpty() -> Text("هنوز گفتگویی نداری. وقتی گفتگوی جدیدی برای حسابت ساخته شود اینجا نمایش داده می‌شود.", color = MutedText, modifier = Modifier.padding(20.dp))
            else -> LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
                items(chats) { chat ->
                    Row(Modifier.fillMaxWidth().clickable { onOpen(chat) }.padding(horizontal = 18.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(52.dp).clip(CircleShape).background(SurfaceTwo), contentAlignment = Alignment.Center) {
                            Text(chat.initials, color = Cyan, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                        }
                        Spacer(Modifier.width(13.dp))
                        Column(Modifier.weight(1f)) {
                            Text(chat.name, color = MainText, fontWeight = FontWeight.SemiBold, maxLines = 1)
                            Text(chat.message, color = MutedText, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Text(chat.time, color = MutedText, fontSize = 10.sp)
                    }
                    HorizontalDivider(color = SurfaceOne, modifier = Modifier.padding(start = 82.dp, end = 18.dp))
                }
            }
        }
    }
}

@Composable
private fun NewChatScreen(token: String, onBack: () -> Unit, onCreated: (ChatItem) -> Unit, screenTitle: String = "گفتگوی جدید") {
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<org.json.JSONArray?>(null) }
    var busyId by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var groupMode by remember { mutableStateOf(false) }
    var groupTitle by remember { mutableStateOf("") }
    val selectedUsers = remember { mutableStateListOf<Pair<String, String>>() }
    val scope = rememberCoroutineScope()

    Column(Modifier.fillMaxSize().background(Night).padding(18.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.Filled.ArrowForward, "بازگشت", tint = MainText) }
            Text(screenTitle, color = MainText, fontSize = 21.sp, fontWeight = FontWeight.Bold)
        }
        Text("با نام نمایشی یا یوزرنیم جستجو کن؛ شماره تلفن کاربران نمایش داده نمی‌شود.", color = MutedText, fontSize = 12.sp)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = !groupMode, onClick = { groupMode = false; selectedUsers.clear() }, label = { Text("گفتگوی خصوصی") })
            FilterChip(selected = groupMode, onClick = { groupMode = true; selectedUsers.clear() }, label = { Text("ساخت گروه") })
        }
        if (groupMode) {
            OutlinedTextField(value = groupTitle, onValueChange = { groupTitle = it.take(80) }, modifier = Modifier.fillMaxWidth(),
                label = { Text("نام گروه") }, singleLine = true)
            Text("اعضا: ${selectedUsers.size} نفر انتخاب‌شده + خودت", color = MutedText, fontSize = 11.sp)
        }
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(value = query, onValueChange = { query = it.take(40) }, modifier = Modifier.fillMaxWidth(),
            label = { Text("نام یا یوزرنیم") }, singleLine = true)
        Button(onClick = {
            scope.launch {
                try { results = TGMXApi.searchPublicUsers(token, query.trim()); error = null }
                catch (e: Exception) { error = e.message ?: "جستجو ناموفق بود" }
            }
        }, enabled = query.trim().length >= 2, modifier = Modifier.fillMaxWidth()) { Text("جستجو") }
        if (groupMode) {
            Button(
                onClick = {
                    busyId = "group"
                    scope.launch {
                        try {
                            val created = TGMXApi.createGroupConversation(token, selectedUsers.map { it.first }, groupTitle)
                            onCreated(ChatItem(groupTitle.trim(), "گروه ایجاد شد", "", 0, groupTitle.trim().take(1), false, created.optString("id")))
                        } catch (e: Exception) { error = e.message ?: "ساخت گروه ناموفق بود" }
                        finally { busyId = null }
                    }
                },
                enabled = groupTitle.trim().isNotEmpty() && selectedUsers.isNotEmpty() && busyId == null,
                modifier = Modifier.fillMaxWidth()
            ) {
                if (busyId == "group") CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                else Text("ساخت گروه")
            }
        }
        error?.let { Text(it, color = Color(0xFFFF8B8B), fontSize = 12.sp) }
        results?.let { list ->
            if (list.length() == 0) Text("کاربری پیدا نشد.", color = MutedText, modifier = Modifier.padding(16.dp))
            else LazyColumn {
                items(list.length()) { index ->
                    val user = list.optJSONObject(index) ?: return@items
                    val id = user.optString("id")
                    val name = user.optString("display_name").ifBlank { "کاربر ZXERGRAM" }
                    val username = user.optString("username")
                    val isSelected = selectedUsers.any { it.first == id }
                    Row(Modifier.fillMaxWidth().clickable(enabled = busyId == null) {
                        if (groupMode) {
                            if (isSelected) selectedUsers.removeAll { it.first == id }
                            else selectedUsers.add(id to name)
                        } else {
                            busyId = id
                            scope.launch {
                                try {
                                    val conversation = TGMXApi.createConversation(token, id)
                                    onCreated(ChatItem(name, "گفتگوی جدید", "", 0, name.take(1), false, conversation.optString("id")))
                                } catch (e: Exception) { error = e.message ?: "ساخت گفتگو ناموفق بود" }
                                finally { busyId = null }
                            }
                        }
                    }.padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(44.dp).clip(CircleShape).background(SurfaceTwo), contentAlignment = Alignment.Center) {
                            Text(name.take(1), color = Cyan, fontWeight = FontWeight.Bold)
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(name, color = MainText, fontWeight = FontWeight.SemiBold)
                            if (username.isNotBlank()) Text("@$username", color = Cyan, fontSize = 11.sp)
                        }
                        if (groupMode) Checkbox(checked = isSelected, onCheckedChange = { checked ->
                            if (checked && !isSelected) selectedUsers.add(id to name)
                            if (!checked && isSelected) selectedUsers.removeAll { it.first == id }
                        })
                        else if (busyId == id) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        else Icon(Icons.Filled.ChatBubbleOutline, null, tint = MutedText)
                    }
                    HorizontalDivider(color = SurfaceOne)
                }
            }
        }
    }
}

@Composable
private fun ChatScreen(chat: ChatItem, token: String, realtimeSignal: Int, onBack: () -> Unit) {
    var draft by remember { mutableStateOf("") }
    var messages by remember { mutableStateOf<org.json.JSONArray?>(null) }
    var userId by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var sending by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    var editingMessageId by remember { mutableStateOf<String?>(null) }
    var editDraft by remember { mutableStateOf("") }
    var deletingMessageId by remember { mutableStateOf<String?>(null) }
    var actionBusy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(token, chat.id, refresh, realtimeSignal) {
        try {
            userId = TGMXApi.me(token).optString("id")
            val loaded = TGMXApi.messages(token, chat.id ?: "")
            messages = loaded
            if (loaded.length() > 0) {
                val lastMessageId = loaded.optJSONObject(loaded.length() - 1)?.optString("id").orEmpty()
                if (lastMessageId.isNotBlank()) runCatching {
                    TGMXApi.markConversationRead(token, chat.id ?: "", lastMessageId)
                }
            }
            error = null
        } catch (e: Exception) { error = e.message ?: "دریافت پیام‌ها ناموفق بود" }
    }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().background(SurfaceOne).padding(horizontal = 8.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.Filled.ArrowForward, "بازگشت", tint = MainText) }
            Column(Modifier.weight(1f)) {
                Text(chat.name, color = MainText, fontWeight = FontWeight.Bold)
                Text("گفتگوی ذخیره‌شده روی سرور ZXERGRAM", color = MutedText, fontSize = 11.sp)
            }
            IconButton(onClick = { refresh++ }) { Icon(Icons.Filled.Refresh, "تازه‌سازی", tint = Cyan) }
        }
        if (error != null) Text(error!!, color = Color(0xFFFF8B8B), modifier = Modifier.padding(12.dp))
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.Bottom) {
            val rows = messages
            if (rows == null || rows.length() == 0) Text("شروع گفتگو", color = MutedText, modifier = Modifier.align(Alignment.CenterHorizontally))
            else for (i in 0 until rows.length()) {
                val row = rows.optJSONObject(i) ?: continue
                val messageId = row.optString("id")
                val mine = row.optString("sender_id") == userId
                val body = row.optString("body")
                Column(Modifier.fillMaxWidth()) {
                    MessageBubble(body + if (row.optString("edited_at").isNotBlank()) "  · ویرایش‌شده" else "", mine)
                    val reactions = row.optJSONArray("reactions")
                    if (reactions != null && reactions.length() > 0) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = if (mine) Arrangement.Start else Arrangement.End) {
                            for (r in 0 until reactions.length()) {
                                val reaction = reactions.optJSONObject(r) ?: continue
                                Text(reaction.optString("emoji") + " " + reaction.optInt("count"), color = Cyan, fontSize = 11.sp, modifier = Modifier.padding(horizontal = 4.dp))
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (mine) Arrangement.Start else Arrangement.End) {
                        listOf("👍", "❤️", "😂", "🔥").forEach { emoji ->
                            TextButton(
                                onClick = {
                                    scope.launch {
                                        try { TGMXApi.addReaction(token, messageId, emoji); refresh++ }
                                        catch (e: Exception) { error = e.message ?: "ثبت واکنش ناموفق بود" }
                                    }
                                },
                                contentPadding = PaddingValues(horizontal = 5.dp, vertical = 0.dp)
                            ) { Text(emoji, fontSize = 13.sp) }
                        }
                        if (mine) {
                            TextButton(
                                onClick = { editingMessageId = messageId; editDraft = body },
                                contentPadding = PaddingValues(horizontal = 5.dp, vertical = 0.dp)
                            ) { Text("ویرایش", fontSize = 11.sp, color = MutedText) }
                            TextButton(
                                onClick = { deletingMessageId = messageId },
                                contentPadding = PaddingValues(horizontal = 5.dp, vertical = 0.dp)
                            ) { Text("حذف", fontSize = 11.sp, color = Color(0xFFFF8B8B)) }
                        }
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().background(SurfaceOne).padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(value = draft, onValueChange = { draft = it.take(4096) }, modifier = Modifier.weight(1f), placeholder = { Text("پیام بنویس…", color = MutedText) }, shape = RoundedCornerShape(24.dp), singleLine = true)
            IconButton(enabled = draft.isNotBlank() && !sending && chat.id != null, onClick = {
                val body = draft.trim()
                if (body.isNotEmpty()) {
                    sending = true
                    scope.launch {
                        try {
                            TGMXApi.sendMessage(token, chat.id!!, body)
                            draft = ""
                            refresh++
                        } catch (e: Exception) { error = e.message ?: "ارسال پیام ناموفق بود" }
                        finally { sending = false }
                    }
                }
            }) { Icon(Icons.Filled.Send, "ارسال", tint = if (draft.isNotBlank()) Cyan else MutedText) }
        }
    }

    editingMessageId?.let { messageId ->
        AlertDialog(
            onDismissRequest = { if (!actionBusy) editingMessageId = null },
            title = { Text("ویرایش پیام") },
            text = {
                OutlinedTextField(value = editDraft, onValueChange = { editDraft = it.take(4096) }, modifier = Modifier.fillMaxWidth(), minLines = 2)
            },
            confirmButton = {
                TextButton(enabled = editDraft.isNotBlank() && !actionBusy, onClick = {
                    actionBusy = true
                    scope.launch {
                        try { TGMXApi.editMessage(token, messageId, editDraft.trim()); editingMessageId = null; refresh++ }
                        catch (e: Exception) { error = e.message ?: "ویرایش پیام ناموفق بود" }
                        finally { actionBusy = false }
                    }
                }) { Text("ذخیره") }
            },
            dismissButton = { TextButton(onClick = { editingMessageId = null }, enabled = !actionBusy) { Text("انصراف") } }
        )
    }

    deletingMessageId?.let { messageId ->
        AlertDialog(
            onDismissRequest = { if (!actionBusy) deletingMessageId = null },
            title = { Text("حذف پیام؟") },
            text = { Text("این پیام از گفتگو حذف می‌شود.") },
            confirmButton = {
                TextButton(enabled = !actionBusy, onClick = {
                    actionBusy = true
                    scope.launch {
                        try { TGMXApi.deleteMessage(token, messageId); deletingMessageId = null; refresh++ }
                        catch (e: Exception) { error = e.message ?: "حذف پیام ناموفق بود" }
                        finally { actionBusy = false }
                    }
                }) { Text("حذف", color = Color(0xFFFF8B8B)) }
            },
            dismissButton = { TextButton(onClick = { deletingMessageId = null }, enabled = !actionBusy) { Text("انصراف") } }
        )
    }
}

@Composable
private fun MessageBubble(text: String, mine: Boolean) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (mine) Arrangement.Start else Arrangement.End) {
        Surface(
            color = if (mine) Color(0xFF153B50) else SurfaceTwo,
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier.widthIn(max = 300.dp).padding(vertical = 5.dp)
        ) { Text(text, color = MainText, modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp), fontSize = 14.sp) }
    }
}

@Composable
private fun StorePage(token: String) {
    var assets by remember { mutableStateOf<org.json.JSONArray?>(null) }
    var plans by remember { mutableStateOf<org.json.JSONArray?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var busyAsset by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(token) {
        try {
            assets = TGMXApi.marketplaceAssets(token)
            plans = TGMXApi.premiumPlans(token)
        } catch (e: Exception) { message = e.message ?: "دریافت فروشگاه ناموفق بود" }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp)) {
        TopHeader("ویترین ZXERGRAM", "امکانات و دارایی‌های اختصاصی")
        Surface(color = SurfaceTwo, shape = RoundedCornerShape(22.dp), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(20.dp)) {
                Text("ZXERGRAM PREMIUM", color = Violet, fontWeight = FontWeight.ExtraBold, letterSpacing = 2.sp)
                Text("تجربه‌ای فراتر از پیام‌رسانی", color = MainText, fontSize = 21.sp, fontWeight = FontWeight.Bold)
                Text("پلن‌های فعال از سرور دریافت می‌شوند.", color = MutedText, fontSize = 13.sp)
            }
        }
        Spacer(Modifier.height(18.dp))
        Text("پلن‌های پریمیوم", color = MainText, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        if (plans == null) Text("در حال دریافت پلن‌ها…", color = MutedText, fontSize = 12.sp)
        else if (plans!!.length() == 0) Text("فعلاً پلن فعالی تعریف نشده است.", color = MutedText, fontSize = 12.sp)
        else for (i in 0 until plans!!.length()) {
            val plan = plans!!.optJSONObject(i) ?: continue
            Surface(color = SurfaceOne, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
                Column(Modifier.padding(14.dp)) {
                    Text(plan.optString("title"), color = MainText, fontWeight = FontWeight.Bold)
                    Text(plan.optString("description"), color = MutedText, fontSize = 11.sp)
                    Text(plan.optString("duration_days") + " روز • " + plan.optString("price_minor") + " " + plan.optString("currency"), color = Violet, fontSize = 12.sp)
                    Text("خرید آنلاین هنوز فعال نیست؛ فعال‌سازی فعلاً از طریق مدیر انجام می‌شود.", color = MutedText, fontSize = 10.sp)
                }
            }
        }
        Spacer(Modifier.height(18.dp))
        Text("دارایی‌های قابل سفارش", color = MainText, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        if (assets == null) Text("در حال دریافت ویترین…", color = MutedText, fontSize = 12.sp)
        else if (assets!!.length() == 0) Text("هنوز آیتمی برای فروش ثبت نشده است.", color = MutedText, fontSize = 12.sp)
        else for (i in 0 until assets!!.length()) {
            val asset = assets!!.optJSONObject(i) ?: continue
            val id = asset.optString("id")
            Surface(color = SurfaceOne, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
                Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(asset.optString("title"), color = MainText, fontWeight = FontWeight.SemiBold)
                        Text(asset.optString("description"), color = MutedText, fontSize = 11.sp)
                        Text(asset.optString("price_minor") + " " + asset.optString("currency"), color = Cyan, fontSize = 12.sp)
                    }
                    Button(onClick = {
                        busyAsset = id
                        scope.launch {
                            try {
                                val order = TGMXApi.createOrder(token, id)
                                message = "درخواست سفارش ثبت شد. شناسه: " + order.optString("orderId") + " • وضعیت: بررسی مدیر"
                                assets = TGMXApi.marketplaceAssets(token)
                            } catch (e: Exception) { message = e.message ?: "ثبت سفارش ناموفق بود" }
                            finally { busyAsset = null }
                        }
                    }, enabled = busyAsset == null) {
                        Text(if (busyAsset == id) "…" else "درخواست")
                    }
                }
            }
        }
        message?.let { Text(it, color = Mint, fontSize = 11.sp, modifier = Modifier.padding(top = 12.dp)) }
        Text("سفارش‌ها در وضعیت بررسی مدیر قرار می‌گیرند؛ پرداخت واقعی در این نسخه فعال نشده است.", color = MutedText, fontSize = 11.sp, modifier = Modifier.padding(top = 14.dp))
    }
}

@Composable
private fun StoreTile(title: String, subtitle: String, icon: androidx.compose.ui.graphics.vector.ImageVector) {
    Surface(color = SurfaceOne, shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, tint = Cyan, modifier = Modifier.size(26.dp))
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(title, color = MainText, fontWeight = FontWeight.SemiBold)
                Text(subtitle, color = MutedText, fontSize = 11.sp)
            }
            Icon(Icons.Filled.ChevronLeft, null, tint = MutedText)
        }
    }
}

@Composable
private fun ProfilePage(onAdmin: () -> Unit, onLogout: () -> Unit, isAdmin: Boolean, token: String) {
    var account by remember { mutableStateOf<org.json.JSONObject?>(null) }
    var premium by remember { mutableStateOf<org.json.JSONObject?>(null) }
    var ownedGifts by remember { mutableStateOf<org.json.JSONArray?>(null) }
    var showEditProfile by remember { mutableStateOf(false) }
    var editName by remember { mutableStateOf("") }
    var editUsername by remember { mutableStateOf("") }
    var profileError by remember { mutableStateOf<String?>(null) }
    var profileBusy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(token) {
        try {
            account = TGMXApi.me(token)
            editName = account?.optString("displayName").orEmpty()
            editUsername = account?.optString("username").orEmpty()
            premium = TGMXApi.myPremium(token)
            ownedGifts = TGMXApi.myGifts(token)
        } catch (_: Exception) { }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp)) {
        TopHeader("پروفایل", "مدیریت هویت و حریم خصوصی")
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.size(88.dp).clip(CircleShape).background(SurfaceTwo), contentAlignment = Alignment.Center) {
                    Text("T", color = Cyan, fontSize = 36.sp, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.height(12.dp))
                Text(account?.optString("displayName")?.ifBlank { "کاربر ZXERGRAM" } ?: "در حال دریافت حساب…", color = MainText, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Text(account?.optString("phone") ?: "", color = Cyan, fontSize = 13.sp)
                Text(if (account?.optString("role") == "admin") "مدیر ZXERGRAM" else "حساب مستقل ZXERGRAM", color = MutedText, fontSize = 11.sp)
            }
        }
        Spacer(Modifier.height(18.dp))
        OutlinedButton(onClick = { showEditProfile = true; profileError = null }, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Filled.Edit, null)
            Spacer(Modifier.width(8.dp))
            Text("ویرایش پروفایل")
        }
        Spacer(Modifier.height(8.dp))
        Text(account?.optString("username")?.takeIf { it.isNotBlank() }?.let { "@$it" } ?: "برای حسابت یوزرنیم انتخاب کن", color = Cyan, fontSize = 12.sp)
        Spacer(Modifier.height(12.dp))
        var starsBalance by remember { mutableStateOf("…") }
        var starsError by remember { mutableStateOf<String?>(null) }
        var starsRefresh by remember { mutableIntStateOf(0) }
        LaunchedEffect(token, starsRefresh) {
            try { starsBalance = TGMXApi.getStars(token).optString("balance", "0"); starsError = null }
            catch (e: Exception) { starsError = e.message ?: "خطا در دریافت موجودی" }
        }
        Surface(color = SurfaceTwo, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().padding(top = 18.dp)) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Stars, null, tint = Violet, modifier = Modifier.size(28.dp))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("موجودی ZXERGRAM Stars", color = MainText, fontWeight = FontWeight.SemiBold)
                    Text(starsError ?: (starsBalance + " Stars"), color = if (starsError == null) Cyan else Color(0xFFFF8B8B), fontSize = 12.sp)
                }
                IconButton(onClick = { starsRefresh++ }) { Icon(Icons.Filled.Refresh, "تازه‌سازی", tint = Cyan) }
            }
        }
        Surface(color = SurfaceOne, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().padding(top = 14.dp)) {
            Column(Modifier.padding(14.dp)) {
                Text("وضعیت پریمیوم", color = Violet, fontWeight = FontWeight.Bold)
                val subscription = premium?.optJSONObject("subscription")
                Text(if (subscription == null) "اشتراک فعالی نداری" else subscription.optString("title") + " • تا " + subscription.optString("ends_at").take(10),
                    color = MainText, fontSize = 12.sp)
            }
        }
        Surface(color = SurfaceOne, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().padding(top = 10.dp)) {
            Column(Modifier.padding(14.dp)) {
                Text("گیفت‌های من", color = MainText, fontWeight = FontWeight.Bold)
                val list = ownedGifts
                if (list == null || list.length() == 0) Text("هنوز گیفتی به حسابت اختصاص داده نشده.", color = MutedText, fontSize = 11.sp)
                else for (i in 0 until list.length()) {
                    val gift = list.optJSONObject(i) ?: continue
                    Text(gift.optString("title") + " • " + gift.optString("code"), color = Cyan, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
                }
            }
        }
        StoreTile("حریم خصوصی", "شماره، آخرین بازدید و کنترل‌های حساب", Icons.Filled.Lock)
        StoreTile("دستگاه‌ها و نشست‌ها", "مدیریت ورودهای فعال", Icons.Filled.Devices)
        Spacer(Modifier.height(12.dp))
        if (isAdmin) OutlinedButton(onClick = onAdmin, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.outlinedButtonColors(contentColor = Violet)) {
            Icon(Icons.Filled.AdminPanelSettings, null)
            Spacer(Modifier.width(8.dp))
            Text("ورود به پنل مدیریت")
        }
        Spacer(Modifier.height(10.dp))
        OutlinedButton(onClick = onLogout, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFFF8B8B))) {
            Icon(Icons.Filled.Logout, null)
            Spacer(Modifier.width(8.dp))
            Text("خروج از حساب")
        }
    }
    if (showEditProfile) {
        AlertDialog(
            onDismissRequest = { if (!profileBusy) showEditProfile = false },
            title = { Text("ویرایش پروفایل") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = editName, onValueChange = { editName = it.take(60) }, label = { Text("نام نمایشی") }, singleLine = true)
                    OutlinedTextField(value = editUsername, onValueChange = { editUsername = it.filter { ch -> ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' || ch == '_' }.take(32) }, label = { Text("یوزرنیم (بدون @)") }, supportingText = { Text("۴ تا ۳۲ حرف انگلیسی، عدد یا _") }, singleLine = true)
                    profileError?.let { Text(it, color = Color(0xFFFF8B8B), fontSize = 12.sp) }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !profileBusy && editName.isNotBlank() && (editUsername.isBlank() || editUsername.length in 4..32),
                    onClick = {
                        profileBusy = true
                        scope.launch {
                            try {
                                TGMXApi.updateProfile(token, editName, editUsername)
                                account = TGMXApi.me(token)
                                showEditProfile = false
                                profileError = null
                            } catch (e: Exception) { profileError = e.message ?: "ذخیره پروفایل ناموفق بود" }
                            finally { profileBusy = false }
                        }
                    }
                ) { Text("ذخیره") }
            },
            dismissButton = { TextButton(enabled = !profileBusy, onClick = { showEditProfile = false }) { Text("انصراف") } }
        )
    }
}

@Composable
private fun AdminDashboard(token: String, onBack: () -> Unit) {
    var overview by remember { mutableStateOf<org.json.JSONObject?>(null) }
    var query by remember { mutableStateOf("") }
    var newPhone by remember { mutableStateOf("+") }
    var newDisplayName by remember { mutableStateOf("") }
    var newActivationCode by remember { mutableStateOf<String?>(null) }
    var giftCode by remember { mutableStateOf("") }
    var giftTitle by remember { mutableStateOf("") }
    var giftPrice by remember { mutableStateOf("0") }
    var gifts by remember { mutableStateOf<org.json.JSONArray?>(null) }
    var planCode by remember { mutableStateOf("") }
    var planTitle by remember { mutableStateOf("") }
    var planPrice by remember { mutableStateOf("0") }
    var planDays by remember { mutableStateOf("30") }
    var premiumPlans by remember { mutableStateOf<org.json.JSONArray?>(null) }
    var selectedPlanId by remember { mutableStateOf<String?>(null) }
    var assetType by remember { mutableStateOf("username") }
    var assetCode by remember { mutableStateOf("") }
    var assetTitle by remember { mutableStateOf("") }
    var assetPrice by remember { mutableStateOf("0") }
    var orders by remember { mutableStateOf<org.json.JSONArray?>(null) }
    var users by remember { mutableStateOf<org.json.JSONArray?>(null) }
    var selectedUserId by remember { mutableStateOf<String?>(null) }
    var selectedUserLabel by remember { mutableStateOf("") }
    var delta by remember { mutableStateOf("") }
    var reason by remember { mutableStateOf("") }
    var actionMessage by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var history by remember { mutableStateOf<org.json.JSONArray?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(token) { try { overview = TGMXApi.adminOverview(token); gifts = TGMXApi.adminGifts(token); premiumPlans = TGMXApi.premiumPlans(token); orders = TGMXApi.adminOrders(token) } catch (e: Exception) { actionMessage = e.message ?: "دریافت داشبورد ناموفق بود" } }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(18.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.Filled.ArrowForward, "بازگشت", tint = MainText) }
            Column {
                Text("مرکز مدیریت", color = MainText, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                Text("ZXERGRAM CONTROL CENTER", color = Cyan, fontSize = 10.sp, letterSpacing = 2.sp)
            }
        }
        Spacer(Modifier.height(18.dp))
        Surface(color = SurfaceTwo, shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(18.dp)) {
                Text("نمای کلی سرویس", color = MainText, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                Text(if (overview == null) "در حال دریافت اطلاعات سرور…" else "اطلاعات زنده از سرور", color = MutedText, fontSize = 11.sp)
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    AdminStat("کاربران", overview?.optJSONObject("users")?.optString("total", "—") ?: "—", "کل حساب‌ها", Modifier.weight(1f))
                    AdminStat("کاربران فعال", overview?.optJSONObject("users")?.optString("active", "—") ?: "—", "فعال", Modifier.weight(1f))
                }
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    AdminStat("در انتظار", overview?.optJSONObject("users")?.optString("pending_activation", "—") ?: "—", "فعال‌سازی", Modifier.weight(1f))
                    AdminStat("سفارش‌ها", overview?.optJSONObject("marketplace")?.optString("pending", "—") ?: "—", "بازار", Modifier.weight(1f))
                }
            }
        }
        Spacer(Modifier.height(20.dp))
        Text("مدیریت پلتفرم", color = MainText, fontWeight = FontWeight.Bold, fontSize = 16.sp)
        AdminAction("حساب‌ها و کاربران", "ساخت حساب، فعال‌سازی، تعلیق و نقش‌ها", Icons.Filled.People)
        AdminAction("بازار یوزرنیم و شماره", "شناسه‌های کوتاه، شماره‌های خاص و سفارش‌ها", Icons.Filled.Storefront)
        AdminAction("پریمیوم و گیفت‌ها", "پلن‌ها، کاتالوگ، انقضا و مالکیت", Icons.Filled.CardGiftcard)
        AdminAction("ZXERGRAM Stars", "موجودی کاربران، شارژ و کسر مدیریتی، تاریخچه تراکنش‌ها", Icons.Filled.Stars)
        AdminAction("گزارش‌ها و نظارت", "رسیدگی به گزارش‌ها و رویدادهای امنیتی", Icons.Filled.Gavel)
        AdminAction("سلامت و تنظیمات", "وضعیت API، دیتابیس و تنظیمات سرویس", Icons.Filled.Settings)
        Spacer(Modifier.height(14.dp))
        Spacer(Modifier.height(20.dp))
        Text("ساخت حساب جدید", color = MainText, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        OutlinedTextField(value = newPhone, onValueChange = { newPhone = it.filter { ch -> ch.isDigit() || ch.code == 43 }.take(16) }, label = { Text("شماره بین‌المللی") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
        OutlinedTextField(value = newDisplayName, onValueChange = { newDisplayName = it.take(60) }, label = { Text("نام نمایشی") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
        Button(onClick = {
            busy = true
            scope.launch {
                try {
                    val created = TGMXApi.createUser(token, newPhone.trim(), newDisplayName.trim())
                    newActivationCode = created.optString("activationCode")
                    actionMessage = "حساب ساخته شد؛ کد فعال‌سازی فقط همین بار نمایش داده می‌شود."
                    users = TGMXApi.searchUsers(token, newPhone.trim())
                } catch (e: Exception) { actionMessage = e.message ?: "ساخت حساب ناموفق بود" }
                finally { busy = false }
            }
        }, enabled = !busy && newPhone.startsWith("+") && newPhone.length in 9..16 && newPhone.drop(1).all { it.isDigit() }, modifier = Modifier.fillMaxWidth()) { Text("ساخت حساب و تولید کد فعال‌سازی") }
        newActivationCode?.let { code ->
            Surface(color = SurfaceTwo, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    Text("کد فعال‌سازی یک‌بارنمایش", color = Mint, fontWeight = FontWeight.Bold)
                    Text(code, color = MainText, fontSize = 13.sp)
                    Text("اعتبار: ۲۴ ساعت • این کد را امن به صاحب حساب بده.", color = MutedText, fontSize = 10.sp)
                }
            }
        }
        Spacer(Modifier.height(22.dp))
        Text("مدیریت ZXERGRAM Stars", color = MainText, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        Text("موجودی کل کاربران: " + (overview?.optJSONObject("stars")?.optString("outstanding", "—") ?: "—") + " Stars", color = Cyan, fontSize = 12.sp)
        OutlinedTextField(value = query, onValueChange = { query = it }, label = { Text("جستجوی کاربر با شماره یا نام") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
        Button(onClick = {
            busy = true
            scope.launch {
                try { users = TGMXApi.searchUsers(token, query); selectedUserId = null; selectedUserLabel = ""; history = null; actionMessage = "جستجو انجام شد" }
                catch (e: Exception) { actionMessage = e.message ?: "جستجو ناموفق بود" }
                finally { busy = false }
            }
        }, enabled = !busy && query.trim().length >= 2, modifier = Modifier.fillMaxWidth()) { Text(if (busy) "در حال جستجو…" else "جستجوی کاربر") }
        users?.let { results ->
            for (i in 0 until results.length()) {
                val user = results.optJSONObject(i) ?: continue
                val id = user.optString("id")
                val label = user.optString("display_name", "بدون نام") + " · " + user.optString("phone_e164")
                Surface(color = if (selectedUserId == id) SurfaceTwo else SurfaceOne, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp).clickable {
                    selectedUserId = id; selectedUserLabel = label
                    scope.launch {
                        try { history = TGMXApi.getStarHistory(token, id).optJSONArray("transactions") }
                        catch (e: Exception) { actionMessage = e.message ?: "دریافت تاریخچه ناموفق بود" }
                    }
                }) {
                    Column(Modifier.padding(12.dp)) {
                        Text(label, color = MainText, fontSize = 12.sp)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(user.optString("status"), color = MutedText, fontSize = 10.sp, modifier = Modifier.weight(1f))
                            if (user.optString("status") == "active" || user.optString("status") == "suspended") {
                                TextButton(onClick = {
                                    scope.launch {
                                        try {
                                            TGMXApi.setUserStatus(token, id, if (user.optString("status") == "active") "suspended" else "active")
                                            users = TGMXApi.searchUsers(token, query)
                                            actionMessage = "وضعیت حساب به‌روزرسانی شد."
                                        } catch (e: Exception) { actionMessage = e.message ?: "تغییر وضعیت حساب ناموفق بود" }
                                    }
                                }, enabled = !busy) { Text(if (user.optString("status") == "active") "تعلیق" else "فعال‌سازی") }
                            }
                        }
                    }
                }
            }
        }
        if (selectedUserId != null) {
            Text("کاربر انتخاب‌شده: " + selectedUserLabel, color = Mint, fontSize = 11.sp)
            history?.let { entries ->
                Text("تاریخچه تراکنش‌ها", color = MainText, fontWeight = FontWeight.SemiBold)
                for (i in 0 until minOf(entries.length(), 8)) {
                    val entry = entries.optJSONObject(i) ?: continue
                    Text(entry.optString("delta") + " Stars • " + entry.optString("reason"), color = MutedText, fontSize = 10.sp, modifier = Modifier.padding(vertical = 2.dp))
                }
            }
            OutlinedTextField(value = delta, onValueChange = { value -> delta = value.filterIndexed { index, c -> c.isDigit() || (index == 0 && c == '-') }.take(11) }, label = { Text("مقدار تغییر؛ مثبت شارژ، منفی کسر") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            OutlinedTextField(value = reason, onValueChange = { reason = it.take(240) }, label = { Text("دلیل عملیات (اجباری)") }, modifier = Modifier.fillMaxWidth())
            Button(onClick = {
                val target = selectedUserId ?: return@Button
                val amount = delta.toIntOrNull() ?: return@Button
                busy = true
                scope.launch {
                    try {
                        val response = TGMXApi.adjustStars(token, target, amount, reason.trim())
                        actionMessage = "ثبت شد؛ موجودی جدید: " + response.optString("balance") + " Stars"
                        history = TGMXApi.getStarHistory(token, target).optJSONArray("transactions")
                        overview = TGMXApi.adminOverview(token)
                        delta = ""; reason = ""
                    } catch (e: Exception) { actionMessage = e.message ?: "عملیات ناموفق بود" }
                    finally { busy = false }
                }
            }, enabled = !busy && delta.toIntOrNull()?.let { it != 0 } == true && reason.trim().length >= 3, modifier = Modifier.fillMaxWidth()) {
                Text(if (busy) "در حال ثبت…" else "ثبت تغییر موجودی")
            }
        }
        Spacer(Modifier.height(22.dp))
        Text("بازار یوزرنیم و شماره‌های خاص", color = MainText, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        OutlinedTextField(value = assetType, onValueChange = { assetType = it.take(20) }, label = { Text("نوع: username یا vanity_number") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
        OutlinedTextField(value = assetCode, onValueChange = { assetCode = it.take(32) }, label = { Text("کد یوزرنیم یا شماره") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
        OutlinedTextField(value = assetTitle, onValueChange = { assetTitle = it.take(80) }, label = { Text("عنوان نمایشی") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
        OutlinedTextField(value = assetPrice, onValueChange = { assetPrice = it.filter { c -> c.isDigit() }.take(9) }, label = { Text("قیمت (واحد کوچک ارز)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
        Button(onClick = {
            busy = true
            scope.launch {
                try { TGMXApi.createAsset(token, assetType.trim(), assetCode.trim(), assetTitle.trim(), assetPrice.toInt()); actionMessage = "آیتم بازار ساخته شد."; assetCode = ""; assetTitle = "" }
                catch (e: Exception) { actionMessage = e.message ?: "ساخت آیتم ناموفق بود" }
                finally { busy = false }
            }
        }, enabled = !busy && (assetType == "username" || assetType == "vanity_number") && assetCode.length >= 3 && assetTitle.isNotBlank() && assetPrice.toIntOrNull() != null, modifier = Modifier.fillMaxWidth()) { Text("ثبت آیتم در بازار") }
        Spacer(Modifier.height(14.dp))
        Text("بررسی سفارش‌های بازار", color = MainText, fontSize = 17.sp, fontWeight = FontWeight.Bold)
        orders?.let { list ->
            for (i in 0 until list.length()) {
                val order = list.optJSONObject(i) ?: continue
                val orderId = order.optString("id")
                Surface(color = SurfaceOne, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                    Column(Modifier.padding(12.dp)) {
                        Text(order.optString("title") + " • " + order.optString("asset_code"), color = MainText, fontWeight = FontWeight.SemiBold)
                        Text(order.optString("phone_e164") + " • " + order.optString("amount_minor") + " " + order.optString("currency"), color = MutedText, fontSize = 10.sp)
                        Text("وضعیت: " + order.optString("status"), color = Cyan, fontSize = 10.sp)
                        if (order.optString("status") == "pending_review") {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(onClick = { scope.launch { try { TGMXApi.reviewOrder(token, orderId, "approve"); orders = TGMXApi.adminOrders(token); actionMessage = "سفارش تأیید شد." } catch (e: Exception) { actionMessage = e.message ?: "تأیید ناموفق بود" } } }, enabled = !busy) { Text("تأیید") }
                                OutlinedButton(onClick = { scope.launch { try { TGMXApi.reviewOrder(token, orderId, "reject"); orders = TGMXApi.adminOrders(token); actionMessage = "سفارش رد شد." } catch (e: Exception) { actionMessage = e.message ?: "رد سفارش ناموفق بود" } } }, enabled = !busy) { Text("رد") }
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(22.dp))
        Text("مدیریت گیفت‌ها", color = MainText, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        OutlinedTextField(value = giftCode, onValueChange = { giftCode = it.take(40) }, label = { Text("کد یکتای گیفت") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
        OutlinedTextField(value = giftTitle, onValueChange = { giftTitle = it.take(80) }, label = { Text("عنوان گیفت") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
        OutlinedTextField(value = giftPrice, onValueChange = { giftPrice = it.filter { c -> c.isDigit() }.take(9) }, label = { Text("قیمت (واحد کوچک ارز)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
        Button(onClick = {
            busy = true
            scope.launch {
                try { TGMXApi.createGift(token, giftCode.trim(), giftTitle.trim(), giftPrice.toInt(), null); gifts = TGMXApi.adminGifts(token); giftCode = ""; giftTitle = ""; actionMessage = "گیفت ساخته شد." }
                catch (e: Exception) { actionMessage = e.message ?: "ساخت گیفت ناموفق بود" }
                finally { busy = false }
            }
        }, enabled = !busy && giftCode.length >= 2 && giftTitle.isNotBlank() && giftPrice.toIntOrNull() != null, modifier = Modifier.fillMaxWidth()) { Text("افزودن گیفت") }
        gifts?.let { list ->
            for (i in 0 until list.length()) {
                val gift = list.optJSONObject(i) ?: continue
                Text(gift.optString("title") + " • " + if (gift.optBoolean("is_active")) "فعال" else "غیرفعال", color = MutedText, fontSize = 11.sp)
            }
        }
        Spacer(Modifier.height(22.dp))
        Text("مدیریت پلن‌های پریمیوم", color = MainText, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        OutlinedTextField(value = planCode, onValueChange = { planCode = it.lowercase().filter { c -> c.isLetterOrDigit() || c == '-' || c == '_' }.take(32) }, label = { Text("کد پلن") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
        OutlinedTextField(value = planTitle, onValueChange = { planTitle = it.take(80) }, label = { Text("عنوان پلن") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
        OutlinedTextField(value = planPrice, onValueChange = { planPrice = it.filter { c -> c.isDigit() }.take(9) }, label = { Text("قیمت (واحد کوچک ارز)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
        OutlinedTextField(value = planDays, onValueChange = { planDays = it.filter { c -> c.isDigit() }.take(4) }, label = { Text("مدت به روز") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
        Button(onClick = {
            busy = true
            scope.launch {
                try { TGMXApi.createPremiumPlan(token, planCode, planTitle.trim(), planPrice.toInt(), planDays.toInt()); premiumPlans = TGMXApi.premiumPlans(token); planCode = ""; planTitle = ""; actionMessage = "پلن پریمیوم ساخته شد." }
                catch (e: Exception) { actionMessage = e.message ?: "ساخت پلن ناموفق بود" }
                finally { busy = false }
            }
        }, enabled = !busy && planCode.length >= 2 && planTitle.isNotBlank() && planPrice.toIntOrNull() != null && (planDays.toIntOrNull() ?: 0) > 0, modifier = Modifier.fillMaxWidth()) { Text("ساخت پلن پریمیوم") }
        premiumPlans?.let { list ->
            for (i in 0 until list.length()) {
                val plan = list.optJSONObject(i) ?: continue
                val id = plan.optString("id")
                TextButton(onClick = { selectedPlanId = id }) { Text((if (selectedPlanId == id) "✓ " else "") + plan.optString("title") + " • " + plan.optString("duration_days") + " روز", color = if (selectedPlanId == id) Mint else Cyan) }
            }
        }
        Button(onClick = {
            val target = selectedUserId ?: return@Button
            val plan = selectedPlanId ?: return@Button
            busy = true
            scope.launch {
                try { TGMXApi.grantPremium(token, target, plan); actionMessage = "پریمیوم برای کاربر انتخاب‌شده فعال شد." }
                catch (e: Exception) { actionMessage = e.message ?: "اعطای پریمیوم ناموفق بود" }
                finally { busy = false }
            }
        }, enabled = !busy && selectedUserId != null && selectedPlanId != null, modifier = Modifier.fillMaxWidth()) { Text("اعطای پلن به کاربر انتخاب‌شده") }
        actionMessage?.let { Text(it, color = Mint, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp)) }
        Spacer(Modifier.height(14.dp))
        Text("تغییرات موجودی با تراکنش و گزارش مدیریتی در سرور ثبت می‌شوند. خرید Stars هنوز فعال نیست.", color = MutedText, fontSize = 11.sp)
    }
}

@Composable
private fun AdminStat(label: String, value: String, hint: String, modifier: Modifier = Modifier) {
    Surface(modifier, color = SurfaceOne, shape = RoundedCornerShape(16.dp)) {
        Column(Modifier.padding(14.dp)) {
            Text(label, color = MutedText, fontSize = 11.sp)
            Text(value, color = MainText, fontSize = 23.sp, fontWeight = FontWeight.Bold)
            Text(hint, color = Mint, fontSize = 10.sp)
        }
    }
}

@Composable
private fun AdminAction(title: String, subtitle: String, icon: androidx.compose.ui.graphics.vector.ImageVector) {
    Surface(color = SurfaceOne, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Row(Modifier.padding(15.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(42.dp).clip(RoundedCornerShape(13.dp)).background(SurfaceTwo), contentAlignment = Alignment.Center) {
                Icon(icon, null, tint = Cyan)
            }
            Spacer(Modifier.width(13.dp))
            Column(Modifier.weight(1f)) {
                Text(title, color = MainText, fontWeight = FontWeight.SemiBold)
                Text(subtitle, color = MutedText, fontSize = 11.sp)
            }
            Icon(Icons.Filled.ChevronLeft, null, tint = MutedText)
        }
    }
}

@Composable
private fun SimplePage(title: String, description: String) {
    Column(Modifier.fillMaxSize().padding(20.dp)) {
        TopHeader(title)
        Surface(color = SurfaceOne, shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
            Text(description, color = MutedText, modifier = Modifier.padding(18.dp))
        }
    }
}
