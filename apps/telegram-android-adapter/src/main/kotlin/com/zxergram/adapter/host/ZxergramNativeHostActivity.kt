package com.zxergram.adapter.host

import android.app.Activity
import android.app.DownloadManager
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Build
import android.content.pm.PackageManager
import android.media.MediaRecorder
import android.media.MediaPlayer
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.text.Editable
import android.text.TextWatcher
import android.widget.FrameLayout
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.zxergram.adapter.auth.AndroidKeystoreSessionStore
import org.telegram.ui.ActionBar.ActionBar
import org.telegram.messenger.R
import org.telegram.ui.ActionBar.Theme
import com.zxergram.adapter.auth.ZxergramAuthGateway
import com.zxergram.adapter.auth.ZxergramLoginActivity
import com.zxergram.adapter.auth.ZxergramSessionCoordinator
import com.zxergram.adapter.auth.ZxergramSessionManagementGateway
import com.zxergram.adapter.messaging.ZxergramMessagingGateway
import com.zxergram.adapter.messaging.ZxergramMediaGateway
import com.zxergram.adapter.messaging.ZxergramAttachment
import com.zxergram.adapter.messaging.ZxergramRealtimeGateway
import com.zxergram.adapter.profile.ZxergramProfileGateway
import com.zxergram.adapter.notifications.ZxergramNotificationGateway
import com.zxergram.adapter.events.ZxergramEventGateway
import com.zxergram.adapter.wallet.ZxergramWalletGateway
import com.zxergram.adapter.moderation.ZxergramModerationGateway
import okhttp3.WebSocket
import org.json.JSONObject
import org.telegram.ui.Cells.DialogCell
import org.telegram.ui.Components.RecyclerListView
import org.telegram.ui.Components.EditTextBoldCursor
import org.telegram.ui.Components.RLottieDrawable
import org.telegram.ui.Components.RLottieImageView
import java.util.concurrent.Executors

/**
 * ZXERGRAM-owned native host. It intentionally never launches Telegram's
 * LoginActivity/LaunchActivity and never creates a Telegram/MTProto account.
 *
 * This is a safe integration milestone for the independent API/session.
 * It is not a replacement for the preserved Telegram UI yet.
 */
class ZxergramNativeHostActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    private val reactionWorker = Executors.newFixedThreadPool(3)
    private val main = Handler(Looper.getMainLooper())
    private lateinit var sessions: ZxergramSessionCoordinator
    private lateinit var sessionManagementGateway: ZxergramSessionManagementGateway
    private lateinit var gateway: ZxergramMessagingGateway
    private lateinit var mediaGateway: ZxergramMediaGateway
    private lateinit var realtimeGateway: ZxergramRealtimeGateway
    private lateinit var stickerGateway: com.zxergram.adapter.messaging.ZxergramStickerGateway
    private lateinit var profileGateway: ZxergramProfileGateway
    private lateinit var notificationGateway: ZxergramNotificationGateway
    private lateinit var eventGateway: ZxergramEventGateway
    private lateinit var walletGateway: ZxergramWalletGateway
    private lateinit var moderationGateway: ZxergramModerationGateway
    private var stickerUploadPackId: String? = null
    private var voiceRecorder: MediaRecorder? = null
    private var audioPlayer: MediaPlayer? = null
    private var voiceRecordingFile: File? = null
    private var voiceRecordingConversationId: String? = null
    private var pendingVoiceConversationId: String? = null
    private var realtimeSocket: WebSocket? = null
    private var realtimeConnecting = false
    private var realtimeReconnectAttempt = 0
    private var realtimeReconnectScheduled = false
    private val realtimeReconnect = Runnable {
        realtimeReconnectScheduled = false
        ensureRealtimeConnected()
    }
    private lateinit var root: LinearLayout
    private var activeConversationId: String? = null
    private var activeConversationTitle: String = "گفتگو"
    private var accountId: String = ""
    private var serverBaseUrl: String = ""
    private var activeMessageAdapter: MessageAdapter? = null
    private var activeMessageList: RecyclerListView? = null
    private var activeReplyTarget: com.zxergram.adapter.messaging.ZxergramMessage? = null
    private var activePinnedMessageId: String? = null
    private var activePinnedBanner: TextView? = null
    private var activeReplyPreview: TextView? = null
    private var activeTypingIndicator: TextView? = null
    private val typingUsers = mutableSetOf<String>()
    private var typingConversationId: String? = null
    private var typingActive = false
    private val typingStopRunnable = Runnable {
        val conversationId = typingConversationId
        val socket = realtimeSocket
        if (conversationId != null && socket != null && ::realtimeGateway.isInitialized) {
            runCatching { realtimeGateway.sendTypingStop(socket, conversationId) }
        }
        typingConversationId = null
        typingActive = false
    }
    private var inboxLoadGeneration: Long = 0L
    private var auxiliaryScreenGeneration: Long = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.rgb(10, 12, 18)
        window.navigationBarColor = Color.rgb(10, 12, 18)
        window.decorView.layoutDirection = View.LAYOUT_DIRECTION_RTL
        val configured = applicationInfo.metaData?.getString(ZxergramLoginActivity.META_API_BASE_URL)
            ?: intent.getStringExtra(ZxergramLoginActivity.EXTRA_API_BASE_URL)
            ?: getSharedPreferences(CONFIG_PREFS, MODE_PRIVATE).getString(CONFIG_API_URL, null)
        serverBaseUrl = configured.orEmpty().trim().trimEnd('/')
        if (!isValidApiBaseUrl(serverBaseUrl)) {
            showServerSetup()
            return
        }
        initializeGateways(serverBaseUrl)
    }

    override fun onResume() {
        super.onResume()
        if (::sessions.isInitialized && accountId.isNotBlank()) ensureRealtimeConnected()
    }

    private fun initializeGateways(baseUrl: String) {
        val store = AndroidKeystoreSessionStore(applicationContext)
        sessions = ZxergramSessionCoordinator(ZxergramAuthGateway(baseUrl, store), store)
        sessionManagementGateway = ZxergramSessionManagementGateway(baseUrl)
        gateway = ZxergramMessagingGateway(baseUrl)
        mediaGateway = ZxergramMediaGateway(baseUrl)
        realtimeGateway = ZxergramRealtimeGateway(baseUrl)
        stickerGateway = com.zxergram.adapter.messaging.ZxergramStickerGateway(baseUrl)
        profileGateway = ZxergramProfileGateway(baseUrl)
        notificationGateway = ZxergramNotificationGateway(baseUrl)
        eventGateway = ZxergramEventGateway(baseUrl)
        walletGateway = ZxergramWalletGateway(baseUrl)
        moderationGateway = ZxergramModerationGateway(baseUrl)
        val account = sessions.currentAccount()
        if (account == null) openLogin() else {
            accountId = account.id
            showInbox()
        }
    }

    private fun openLogin() {
        startActivityForResult(
            Intent(this, ZxergramLoginActivity::class.java)
                .putExtra(ZxergramLoginActivity.EXTRA_API_BASE_URL, serverBaseUrl),
            LOGIN_REQUEST
        )
    }

    private fun isValidApiBaseUrl(value: String): Boolean = runCatching {
        val uri = android.net.Uri.parse(value)
        uri.scheme.equals("https", true) && !uri.host.isNullOrBlank() &&
            uri.query == null && uri.fragment == null && uri.userInfo == null
    }.getOrDefault(false)

    private fun showServerSetup() {
        root = baseRoot()
        root.addView(telegramActionBar("اتصال به سرور ZXERGRAM"), matchWrap(height = dp(56), bottom = 16))
        root.addView(label("برای ورود، نشانی HTTPS سرور اختصاصی ZXERGRAM را وارد کنید.", 14f, false, MUTED), matchWrap(bottom = 12))
        val url = EditText(this).apply {
            hint = "https://api.example.com"
            setSingleLine(true)
            setTextColor(Color.WHITE)
            setHintTextColor(MUTED)
            setPadding(dp(12), 0, dp(12), 0)
            background = rounded(CARD, 14)
            setText(serverBaseUrl)
        }
        root.addView(url, matchWrap(height = 52, bottom = 12))
        root.addView(action("ذخیره و ادامه") {
            val candidate = url.text.toString().trim().trimEnd('/')
            if (!isValidApiBaseUrl(candidate)) {
                showMessage("نشانی نامعتبر", "آدرس باید HTTPS معتبر باشد و شامل مسیر، پارامتر یا اطلاعات ورود نباشد.")
            } else {
                serverBaseUrl = candidate
                getSharedPreferences(CONFIG_PREFS, MODE_PRIVATE).edit()
                    .putString(CONFIG_API_URL, candidate).apply()
                initializeGateways(candidate)
            }
        }, matchWrap(height = 50))
        setContentView(root)
    }

    @Deprecated("Legacy activity result is retained for compatibility with the pinned Android baseline")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == LOGIN_REQUEST) {
            if (resultCode == RESULT_OK) {
                accountId = data?.getStringExtra(ZxergramLoginActivity.RESULT_ACCOUNT_ID).orEmpty()
                showInbox()
            } else finish()
        } else if (requestCode == MEDIA_REQUEST && resultCode == RESULT_OK) {
            val uri = data?.data ?: return
            val conversationId = activeConversationId ?: return
            uploadSelectedAttachment(conversationId, uri)
        } else if (requestCode == STICKER_REQUEST && resultCode == RESULT_OK) {
            val uri = data?.data ?: return
            val packId = stickerUploadPackId ?: return
            uploadSelectedTgs(packId, uri)
        }
    }

    private fun baseRoot(): LinearLayout = LinearLayout(this).also {
        it.orientation = LinearLayout.VERTICAL
        it.setBackgroundColor(BG)
        it.layoutDirection = View.LAYOUT_DIRECTION_RTL
        it.setPadding(dp(16), dp(12), dp(16), dp(10))
    }

    private fun showInbox() {
        auxiliaryScreenGeneration++
        val loadGeneration = ++inboxLoadGeneration
        stopTyping()
        typingUsers.clear()
        activeTypingIndicator = null
        activeMessageAdapter = null
        activeMessageList = null
        activePinnedBanner = null
        activePinnedMessageId = null
        activeReplyTarget = null
        activeReplyPreview = null
        root = baseRoot().apply { setPadding(0, 0, 0, 0) }

        val searchField = EditText(this).apply {
            hint = "جست‌وجوی گفتگوها"
            setSingleLine(true)
            textSize = 15f
            setTextColor(Color.WHITE)
            setHintTextColor(MUTED)
            setPadding(dp(14), 0, dp(14), 0)
            background = rounded(CARD, 14)
            visibility = View.GONE
        }
        val list = RecyclerListView(this).apply {
            layoutManager = LinearLayoutManager(this@ZxergramNativeHostActivity)
            isVerticalScrollBarEnabled = true
            setPadding(0, dp(4), 0, dp(4))
            clipToPadding = false
        }
        val adapter = ConversationAdapter()
        list.adapter = adapter
        var allConversations: List<com.zxergram.adapter.messaging.ZxergramConversation> = emptyList()
        fun applyConversationFilter(query: String) {
            val value = query.trim().lowercase()
            if (value.isEmpty()) {
                adapter.submit(allConversations)
                return
            }
            adapter.submit(allConversations.filter { conversation ->
                val searchable = buildString {
                    append(conversation.title.orEmpty()).append(' ')
                    append(conversation.lastMessage?.body.orEmpty()).append(' ')
                    conversation.members.forEach { member ->
                        append(member.displayName).append(' ')
                        append(member.username.orEmpty()).append(' ')
                    }
                }
                searchable.lowercase().contains(value)
            })
        }
        searchField.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                applyConversationFilter(s?.toString().orEmpty())
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })
        val bar = telegramActionBar("ZXERGRAM")
        val menu = bar.createMenu()
        menu.addItem(1, "جست‌وجو")
        menu.addItem(2, "جدید")
        menu.addItem(3, "استیکر")
        menu.addItem(4, "خروج")
        menu.addItem(5, "حساب کاربری")
        menu.addItem(6, "اعلان‌ها")
        menu.addItem(7, "رویدادها")
        menu.addItem(8, "کیف پول و پرمیوم")
        menu.addItem(9, "بازارچه")
        bar.setActionBarMenuOnItemClick(object : ActionBar.ActionBarMenuOnItemClick() {
            override fun onItemClick(id: Int) {
                when (id) {
                    1 -> {
                        searchField.visibility = if (searchField.visibility == View.VISIBLE) View.GONE else View.VISIBLE
                        if (searchField.visibility == View.VISIBLE) {
                            searchField.requestFocus()
                            val input = getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
                            input.showSoftInput(searchField, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
                        } else {
                            searchField.setText("")
                            val input = getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
                            input.hideSoftInputFromWindow(searchField.windowToken, 0)
                        }
                    }
                    2 -> showNewConversation()
                    3 -> showStickerPacks()
                    4 -> logout()
                    5 -> showProfile()
                    6 -> showNotifications()
                    7 -> showEvents()
                    8 -> showWallet()
                    9 -> showMarketplace()
                }
            }
        })
        root.addView(bar, matchWrap(height = dp(56)))
        root.addView(searchField, matchWrap(top = 8, bottom = 8, height = dp(46)).apply {
            marginStart = dp(12)
            marginEnd = dp(12)
        })
        list.setOnItemClickListener(object : RecyclerListView.OnItemClickListener {
            override fun onItemClick(view: View, position: Int) {
                adapter.items.getOrNull(position)?.let { conversation ->
                    val title = conversation.title
                        ?: conversation.members.firstOrNull { it.id != accountId }?.displayName
                        ?: "گفتگو"
                    openChat(conversation.id, title)
                }
            }
        })
        root.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        activeConversationId = null
        ensureRealtimeConnected()
        worker.execute {
            runCatching { gateway.conversations(sessions.validAccessToken() ?: error("نشست معتبر نیست")) }
                .onSuccess { conversations ->
                    main.post {
                        if (loadGeneration != inboxLoadGeneration || activeConversationId != null || isFinishing || isDestroyed) {
                            return@post
                        }
                        allConversations = conversations
                        applyConversationFilter(searchField.text.toString())
                    }
                }
                .onFailure { error ->
                    main.post {
                        if (loadGeneration != inboxLoadGeneration || activeConversationId != null || isFinishing || isDestroyed) {
                            return@post
                        }
                        adapter.submit(emptyList())
                        android.widget.Toast.makeText(
                            this@ZxergramNativeHostActivity,
                            error.message ?: "خطا در دریافت گفتگوها",
                            android.widget.Toast.LENGTH_LONG
                        ).show()
                    }
                }
        }
    }

    /**
     * Uses Telegram's RecyclerListView (the same scrolling/selector foundation
     * used by native Telegram screens) while binding only ZXERGRAM API models.
     * No DialogCell, TLRPC object, or Telegram account state is fabricated.
     */
    /**
     * Uses Telegram's actual DialogCell renderer with its documented CustomDialog
     * input. This keeps the ZXERGRAM API model independent: no TLRPC.Dialog,
     * fabricated Telegram user/chat, MessagesController cache, or MTProto session.
     */
    private inner class ConversationAdapter : RecyclerListView.SelectionAdapter() {
        var items: List<com.zxergram.adapter.messaging.ZxergramConversation> = emptyList()
            private set

        fun submit(next: List<com.zxergram.adapter.messaging.ZxergramConversation>) {
            items = next.toList()
            notifyDataSetChanged()
        }

        override fun getItemCount(): Int = if (items.isEmpty()) 1 else items.size

        override fun isEnabled(holder: RecyclerView.ViewHolder): Boolean = items.isNotEmpty()

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val cell = DialogCell(
                null,
                this@ZxergramNativeHostActivity,
                false,
                false
            ).apply {
                layoutDirection = View.LAYOUT_DIRECTION_RTL
                setWillNotDraw(false)
            }
            return object : RecyclerView.ViewHolder(cell) {}
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val cell = holder.itemView as DialogCell
            if (items.isEmpty()) {
                cell.visibility = View.INVISIBLE
                cell.layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    dp(70)
                )
                return
            }

            cell.visibility = View.VISIBLE
            val conversation = items[position]
            val title = conversation.title
                ?: conversation.members.firstOrNull { it.id != accountId }?.displayName
                ?: "گفتگو"
            val preview = conversation.lastMessage?.body ?: "شروع گفتگو"

            // DialogCell.CustomDialog is Telegram's supported custom-content path;
            // it renders Telegram's native row without requiring a Telegram dialog.
            val dialog = DialogCell.CustomDialog().apply {
                name = title
                message = if (conversation.isBlocked) "گفتگوی مستقیم مسدود شده" else preview
                id = conversation.id.hashCode()
                unread_count = conversation.unreadCount.coerceAtLeast(0)
                date = telegramDialogDate(conversation.lastMessage?.createdAt)
                type = 0
                pinned = false
                muted = false
                verified = false
                isMedia = false
                sent = -1
            }
            cell.useSeparator = position < items.lastIndex
            cell.setDialog(dialog)
            cell.layoutParams = RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(72)
            )
        }
    }

    private fun telegramDialogDate(value: String?): Int {
        if (value.isNullOrBlank()) return 0
        return runCatching {
            val parser = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", java.util.Locale.US)
            parser.timeZone = java.util.TimeZone.getTimeZone("UTC")
            ((parser.parse(value)?.time ?: 0L) / 1000L).toInt()
        }.getOrDefault(0)
    }

    private fun openChat(conversationId: String, title: String) {
        auxiliaryScreenGeneration++
        stopTyping()
        typingUsers.clear()
        activeTypingIndicator = null
        activeConversationId = conversationId
        activeConversationTitle = title
        root = baseRoot().apply { setPadding(0, 0, 0, 0) }
        val chatBar = telegramActionBar(title) { showInbox() }
        root.addView(chatBar, matchWrap(height = dp(56)))
        val typingIndicator = label("", 12f, false, MUTED).apply {
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setPadding(dp(14), 0, dp(14), 0)
        }
        activeTypingIndicator = typingIndicator
        root.addView(typingIndicator, matchWrap(height = dp(24)))
        val pinnedBanner = label("", 12f, true, BLUE).apply {
            visibility = View.GONE
            setPadding(dp(14), dp(7), dp(14), dp(7))
            background = rounded(CARD, 10)
        }
        activePinnedBanner = pinnedBanner
        activePinnedMessageId = null
        root.addView(pinnedBanner, matchWrap(bottom = 4))
        worker.execute {
            runCatching { gateway.pinnedMessage(sessions.validAccessToken() ?: error("نشست معتبر نیست"), conversationId) }
                .onSuccess { pin ->
                    main.post {
                        if (activeConversationId != conversationId || activePinnedBanner !== pinnedBanner || isFinishing || isDestroyed) return@post
                        activePinnedMessageId = pin?.messageId
                        pinnedBanner.text = pin?.let { "📌 پیام سنجاق‌شده: ${it.body.take(110)}" }.orEmpty()
                        pinnedBanner.visibility = if (pin == null) View.GONE else View.VISIBLE
                    }
                }
        }
        val messages = RecyclerListView(this).apply {
            id = CHAT_LIST_ID
            layoutManager = LinearLayoutManager(this@ZxergramNativeHostActivity).apply {
                stackFromEnd = true
            }
            isVerticalScrollBarEnabled = true
            setPadding(0, dp(4), 0, dp(4))
            clipToPadding = false
        }
        val adapter = MessageAdapter()
        messages.adapter = adapter
        activeMessageAdapter = adapter
        activeMessageList = messages
        val chatMenu = chatBar.createMenu()
        chatMenu.addItem(1, "جست‌وجو در گفتگو")
        chatBar.setActionBarMenuOnItemClick(object : ActionBar.ActionBarMenuOnItemClick() {
            override fun onItemClick(id: Int) {
                if (id == 1) {
                    val queryField = EditText(this@ZxergramNativeHostActivity).apply {
                        hint = "عبارت مورد جست‌وجو"
                        setSingleLine(true)
                        setTextColor(Color.WHITE)
                        setHintTextColor(MUTED)
                    }
                    android.app.AlertDialog.Builder(this@ZxergramNativeHostActivity)
                        .setTitle("جست‌وجو در پیام‌های دریافت‌شده")
                        .setView(queryField)
                        .setNegativeButton("بستن", null)
                        .setPositiveButton("جست‌وجو") { _, _ ->
                            val query = queryField.text.toString().trim()
                            if (query.isNotEmpty()) {
                                val found = adapter.items.indexOfLast { it.body.contains(query, ignoreCase = true) }
                                if (found >= 0) messages.scrollToPosition(found)
                                else android.widget.Toast.makeText(
                                    this@ZxergramNativeHostActivity,
                                    "در پیام‌های بارگذاری‌شده نتیجه‌ای پیدا نشد.",
                                    android.widget.Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                        .show()
                }
            }
        })
        messages.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                val manager = recyclerView.layoutManager as? LinearLayoutManager ?: return
                val first = manager.findFirstVisibleItemPosition()
                if (first <= 2 && adapter.hasMore && !adapter.loadingOlder && adapter.items.isNotEmpty()) {
                    loadOlderMessages(conversationId, adapter, messages)
                }
            }
        })
        messages.setOnItemLongClickListener(object : RecyclerListView.OnItemLongClickListener {
            override fun onItemClick(view: View, position: Int): Boolean {
                adapter.items.getOrNull(position)?.let { showMessageActions(conversationId, it, adapter, view) }
                return true
            }
        })
        root.addView(messages, LinearLayout.LayoutParams(-1, 0, 1f))
        activeReplyTarget = null
        val replyPreview = TextView(this).apply {
            visibility = View.GONE
            setTextColor(MUTED)
            textSize = 13f
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = rounded(CARD, 10)
        }
        activeReplyPreview = replyPreview
        replyPreview.isClickable = true
        replyPreview.setOnClickListener {
            activeReplyTarget = null
            replyPreview.visibility = View.GONE
        }
        root.addView(replyPreview, matchWrap(top = 6, bottom = 4))
        val composer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val input = EditTextBoldCursor(this).apply {
            hint = "پیام…"
            setTextColor(Color.WHITE)
            setHintTextColor(MUTED)
            setHintColor(MUTED)
            setCursorColor(BLUE)
            setPadding(dp(12), 0, dp(12), 0)
            background = rounded(CARD, 18)
        }
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                if (!s.isNullOrBlank()) scheduleTyping(conversationId) else stopTyping(conversationId)
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })
        composer.addView(input, LinearLayout.LayoutParams(0, dp(48), 1f))
        composer.addView(action("🎙 ضبط") { toggleVoiceRecording(conversationId) }, LinearLayout.LayoutParams(dp(76), dp(48)))
        composer.addView(action("پیوست") {
            val picker = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
            }
            startActivityForResult(picker, MEDIA_REQUEST)
        }, LinearLayout.LayoutParams(dp(64), dp(48)))
        composer.addView(action("استیکر") {
            showStickerPicker(conversationId, adapter, messages)
        }, LinearLayout.LayoutParams(dp(68), dp(48)))
        composer.addView(action("ارسال") {
            val body = input.text.toString().trim()
            if (body.isNotEmpty()) {
                stopTyping(conversationId)
                val replyToId = activeReplyTarget?.id
                worker.execute {
                    runCatching {
                        gateway.sendMessage(
                            sessions.validAccessToken() ?: error("نشست معتبر نیست"),
                            conversationId,
                            body,
                            replyToId
                        )
                    }.onSuccess { sentMessage ->
                        main.post {
                            if (activeConversationId != conversationId ||
                                activeMessageAdapter !== adapter ||
                                activeMessageList !== messages ||
                                isFinishing || isDestroyed
                            ) return@post
                            if (input.text.toString() == body) input.setText("")
                            if (activeReplyTarget?.id == replyToId) {
                                activeReplyTarget = null
                                activeReplyPreview?.visibility = View.GONE
                            }
                            adapter.upsertRealtime(sentMessage)
                            messages.scrollToPosition(adapter.itemCount - 1)
                        }
                    }.onFailure { error ->
                        main.post {
                            android.widget.Toast.makeText(
                                this@ZxergramNativeHostActivity,
                                error.message ?: "ارسال ناموفق بود",
                                android.widget.Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                }
            }
        }, LinearLayout.LayoutParams(dp(76), dp(48)))
        root.addView(composer, matchWrap(top = 8))
        setContentView(root)
        renderMessages(conversationId, adapter, messages)
    }

    /**
     * Telegram's RecyclerListView now backs both inbox and chat history.
     * Rows bind ZXERGRAM DTOs directly; no Telegram TL messages are fabricated.
     */
    private inner class MessageAdapter : RecyclerListView.SelectionAdapter() {
        var items: List<com.zxergram.adapter.messaging.ZxergramMessage> = emptyList()
            private set
        var hasMore: Boolean = false
            private set
        var before: String? = null
            private set
        var beforeId: String? = null
            private set
        var loadingOlder: Boolean = false
        private val reactionsLoaded = mutableSetOf<String>()
        private val reactionsByMessage = mutableMapOf<String, List<com.zxergram.adapter.messaging.ZxergramReaction>>()

        fun updateReactions(messageId: String, reactions: List<com.zxergram.adapter.messaging.ZxergramReaction>) {
            reactionsLoaded.add(messageId)
            reactionsByMessage[messageId] = reactions
            val index = items.indexOfFirst { it.id == messageId }
            if (index >= 0) notifyItemChanged(index)
        }

        private fun loadReactions(messageId: String) {
            if (!reactionsLoaded.add(messageId)) return
            reactionWorker.execute {
                runCatching {
                    gateway.reactions(sessions.validAccessToken() ?: error("نشست معتبر نیست"), messageId)
                }.onSuccess { reactions ->
                    main.post {
                        if (activeMessageAdapter === this && items.any { it.id == messageId } &&
                            activeConversationId == items.firstOrNull { it.id == messageId }?.conversationId &&
                            !isFinishing && !isDestroyed
                        ) updateReactions(messageId, reactions)
                    }
                }.onFailure {
                    reactionsLoaded.remove(messageId)
                }
            }
        }

        fun submitInitial(page: com.zxergram.adapter.messaging.ZxergramMessagePage) {
            items = page.messages.toList()
            hasMore = page.hasMore
            before = items.firstOrNull()?.createdAt
            beforeId = items.firstOrNull()?.id
            loadingOlder = false
            notifyDataSetChanged()
        }

        fun prependOlder(page: com.zxergram.adapter.messaging.ZxergramMessagePage) {
            // A realtime delivery can race with the history request. Merge by
            // server message ID so the same message is never rendered twice.
            items = (page.messages + items)
                .distinctBy { it.id }
                .sortedWith(compareBy<com.zxergram.adapter.messaging.ZxergramMessage> { it.createdAt }.thenBy { it.id })
            hasMore = page.hasMore
            before = items.firstOrNull()?.createdAt
            beforeId = items.firstOrNull()?.id
            loadingOlder = false
            notifyDataSetChanged()
        }

        fun upsertRealtime(message: com.zxergram.adapter.messaging.ZxergramMessage) {
            items = (items.filterNot { it.id == message.id } + message)
                .sortedWith(compareBy<com.zxergram.adapter.messaging.ZxergramMessage> { it.createdAt }.thenBy { it.id })
            before = items.firstOrNull()?.createdAt
            beforeId = items.firstOrNull()?.id
            notifyDataSetChanged()
        }

        fun removeRealtime(messageId: String) {
            val updated = items.filterNot { it.id == messageId }
            if (updated.size == items.size) return
            items = updated
            before = items.firstOrNull()?.createdAt
            beforeId = items.firstOrNull()?.id
            notifyDataSetChanged()
        }

        fun updateReadCounts(serverMessages: List<com.zxergram.adapter.messaging.ZxergramMessage>) {
            val counts = serverMessages.associate { it.id to it.readByCount }
            if (counts.isEmpty()) return
            items = items.map { current ->
                val count = counts[current.id] ?: return@map current
                if (count == current.readByCount) current else current.copy(readByCount = count)
            }
            notifyDataSetChanged()
        }

        override fun getItemCount(): Int = if (items.isEmpty()) 1 else items.size

        override fun isEnabled(holder: RecyclerView.ViewHolder): Boolean = items.isNotEmpty()

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            return object : RecyclerView.ViewHolder(FrameLayout(this@ZxergramNativeHostActivity)) {}
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val frame = holder.itemView as FrameLayout
            frame.removeAllViews()
            if (items.isEmpty()) {
                frame.addView(
                    label("هنوز پیامی وجود ندارد.", 14f, false, MUTED).apply {
                        gravity = Gravity.CENTER
                    },
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        dp(68)
                    )
                )
                return
            }
            val message = items[position]
            loadReactions(message.id)
            val mine = message.senderId == accountId
            val line = LinearLayout(this@ZxergramNativeHostActivity).apply {
                gravity = if (mine) Gravity.END else Gravity.START
                setPadding(dp(8), dp(4), dp(8), dp(4))
            }
            val stickerMatch = STICKER_MESSAGE.matchEntire(message.body)
            if (stickerMatch != null) {
                val stickerId = stickerMatch.groupValues[1]
                val stickerFrame = FrameLayout(this@ZxergramNativeHostActivity).apply {
                    background = GradientDrawable().apply {
                        setColor(if (mine) BLUE_DARK else CARD)
                        cornerRadius = dp(16).toFloat()
                    }
                    foreground = Theme.createSelectorDrawable(0x20FFFFFF)
                    contentDescription = "استیکر متحرک ZXERGRAM"
                }
                val animation = RLottieImageView(this@ZxergramNativeHostActivity).apply {
                    setAutoRepeat(true)
                    tag = stickerId
                    contentDescription = "استیکر متحرک"
                }
                stickerFrame.addView(
                    animation,
                    FrameLayout.LayoutParams(dp(160), dp(160), Gravity.CENTER)
                )
                line.addView(
                    stickerFrame,
                    LinearLayout.LayoutParams(dp(176), dp(176))
                )
                loadStickerAnimation(stickerId, animation)
            } else {
                val bubble = LinearLayout(this@ZxergramNativeHostActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(12), dp(9), dp(12), dp(6))
                    background = GradientDrawable().apply {
                        setColor(if (mine) BLUE_DARK else CARD)
                        cornerRadius = dp(16).toFloat()
                    }
                    foreground = Theme.createSelectorDrawable(0x20FFFFFF)
                    val content = TextView(this@ZxergramNativeHostActivity).apply {
                        text = buildString {
                            append(message.body)
                            message.attachments.forEach { append("\n📎 ").append(it.filename) }
                        }
                        textSize = 15f
                        setTextColor(Color.WHITE)
                        maxWidth = (resources.displayMetrics.widthPixels * 0.76f).toInt()
                        setLineSpacing(dp(1).toFloat(), 1.0f)
                    }
                    addView(content, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
                    val footer = TextView(this@ZxergramNativeHostActivity).apply {
                        val time = Regex("T(\\d{2}:\\d{2})").find(message.createdAt)
                            ?.groupValues?.getOrNull(1).orEmpty()
                        text = if (mine) "$time  ${if (message.readByCount > 0) "✓✓" else "✓"}" else time
                        textSize = 11f
                        setTextColor(0xFFB9C8D8.toInt())
                        gravity = Gravity.END
                        setPadding(dp(18), dp(2), 0, 0)
                    }
                    addView(footer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
                    val reactions = reactionsByMessage[message.id].orEmpty()
                    if (reactions.isNotEmpty()) {
                        val reactionSummary = TextView(this@ZxergramNativeHostActivity).apply {
                            text = reactions.joinToString("   ") { reaction ->
                                "${reaction.emoji} ${reaction.count}"
                            }
                            textSize = 12f
                            setTextColor(0xFFE5EDF8.toInt())
                            setPadding(dp(6), dp(4), dp(6), 0)
                            isClickable = true
                            setOnClickListener {
                                val mineReaction = reactions.firstOrNull { it.reactedByMe }
                                if (mineReaction != null) worker.execute {
                                    runCatching {
                                        val token = sessions.validAccessToken() ?: error("نشست معتبر نیست")
                                        gateway.removeReaction(token, message.id, mineReaction.emoji)
                                        gateway.reactions(token, message.id)
                                    }.onSuccess { updated ->
                                        main.post {
                                            if (activeMessageAdapter === this@MessageAdapter) updateReactions(message.id, updated)
                                        }
                                    }
                                }
                            }
                        }
                        addView(reactionSummary, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
                    }
                    val audioAttachment = message.attachments.firstOrNull { it.contentType.startsWith("audio/") }
                    if (audioAttachment != null) {
                        addView(action("▶  پخش پیام صوتی") {
                            playAudioAttachment(message.conversationId, audioAttachment)
                        }, LayoutParams(LayoutParams.WRAP_CONTENT, dp(42)))
                    } else if (message.attachments.isNotEmpty()) {
                        isClickable = true
                        setOnClickListener {
                            openAttachment(message.conversationId, message.attachments.first())
                        }
                    }
                }
                line.addView(
                    bubble,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                )
            }
            frame.addView(
                line,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }
    }

    private fun toggleVoiceRecording(conversationId: String) {
        if (voiceRecorder != null) {
            if (voiceRecordingConversationId == conversationId) stopVoiceRecording()
            else showMessage("ضبط فعال است", "ابتدا ضبط پیام صوتی فعلی را تمام کن.")
            return
        }
        if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            pendingVoiceConversationId = conversationId
            requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), VOICE_PERMISSION_REQUEST)
            return
        }
        startVoiceRecording(conversationId)
    }

    private fun startVoiceRecording(conversationId: String) {
        val file = File(cacheDir, "zxergram-voice-${java.util.UUID.randomUUID()}.m4a")
        val recorder = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(this) else MediaRecorder()
        try {
            recorder.setAudioSource(MediaRecorder.AudioSource.MIC)
            recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            recorder.setAudioEncodingBitRate(96000)
            recorder.setAudioSamplingRate(44100)
            recorder.setOutputFile(file.absolutePath)
            recorder.prepare()
            recorder.start()
            voiceRecorder = recorder
            voiceRecordingFile = file
            voiceRecordingConversationId = conversationId
            android.widget.Toast.makeText(this, "در حال ضبط… برای پایان دوباره «🎙 ضبط» را بزن", android.widget.Toast.LENGTH_LONG).show()
        } catch (error: Exception) {
            runCatching { recorder.release() }
            file.delete()
            showMessage("شروع ضبط ناموفق بود", error.message ?: "دسترسی میکروفون در دسترس نیست")
        }
    }

    private fun stopVoiceRecording() {
        val recorder = voiceRecorder ?: return
        val file = voiceRecordingFile
        val conversationId = voiceRecordingConversationId
        voiceRecorder = null
        voiceRecordingFile = null
        voiceRecordingConversationId = null
        val stopped = runCatching { recorder.stop() }.isSuccess
        runCatching { recorder.reset() }
        runCatching { recorder.release() }
        if (!stopped || file == null || conversationId.isNullOrBlank() || !file.isFile || file.length() < 512L) {
            file?.delete()
            showMessage("ضبط ذخیره نشد", "صدای ضبط‌شده معتبر نبود؛ دوباره امتحان کن.")
            return
        }
        worker.execute {
            runCatching {
                val token = sessions.validAccessToken() ?: error("نشست معتبر نیست")
                val uploaded = mediaGateway.uploadFile(token, conversationId, file, "voice-message.m4a", "audio/mp4")
                val message = gateway.sendMessage(token, conversationId, "🎙 پیام صوتی")
                mediaGateway.attachToMessage(token, conversationId, message.id, uploaded.id)
            }.onSuccess {
                main.post {
                    if (activeConversationId == conversationId) {
                        val adapter = activeMessageAdapter
                        val list = activeMessageList
                        if (adapter != null && list != null) renderMessages(conversationId, adapter, list)
                    }
                    android.widget.Toast.makeText(this@ZxergramNativeHostActivity, "پیام صوتی ارسال شد", android.widget.Toast.LENGTH_SHORT).show()
                    file.delete()
                }
            }.onFailure { error ->
                main.post {
                    showMessage("ارسال پیام صوتی ناموفق بود", error.message ?: "خطای ناشناخته")
                    file.delete()
                }
            }
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == VOICE_PERMISSION_REQUEST) {
            val conversationId = pendingVoiceConversationId
            pendingVoiceConversationId = null
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED && !conversationId.isNullOrBlank()) {
                startVoiceRecording(conversationId)
            } else showMessage("مجوز میکروفون لازم است", "برای ضبط پیام صوتی، دسترسی میکروفون را فعال کن.")
        }
    }

    private fun uploadSelectedAttachment(conversationId: String, uri: android.net.Uri) {
        worker.execute {
            runCatching {
                val token = sessions.validAccessToken() ?: error("نشست معتبر نیست")
                val uploaded = mediaGateway.upload(
                    token,
                    conversationId,
                    contentResolver,
                    uri
                )
                val message = gateway.sendMessage(
                    token,
                    conversationId,
                    "📎 ${uploaded.filename}"
                )
                mediaGateway.attachToMessage(token, conversationId, message.id, uploaded.id)
                uploaded
            }.onSuccess {
                main.post {
                    val adapter = activeMessageAdapter
                    val list = activeMessageList
                    if (activeConversationId == conversationId && adapter != null && list != null) {
                        renderMessages(conversationId, adapter, list)
                    }
                    android.widget.Toast.makeText(
                        this@ZxergramNativeHostActivity,
                        "فایل ارسال شد",
                        android.widget.Toast.LENGTH_SHORT
                    ).show()
                }
            }.onFailure { error ->
                main.post {
                    android.widget.Toast.makeText(
                        this@ZxergramNativeHostActivity,
                        error.message ?: "ارسال فایل ناموفق بود",
                        android.widget.Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    private fun playAudioAttachment(conversationId: String, attachment: ZxergramAttachment) {
        audioPlayer?.let { previous ->
            runCatching { previous.stop() }
            runCatching { previous.release() }
            audioPlayer = null
        }
        worker.execute {
            runCatching {
                mediaGateway.downloadUrl(sessions.validAccessToken() ?: error("نشست معتبر نیست"), conversationId, attachment.id)
            }.onSuccess { download ->
                main.post {
                    if (isFinishing || isDestroyed) return@post
                    runCatching {
                        val player = MediaPlayer()
                        audioPlayer = player
                        player.setOnPreparedListener {
                            if (audioPlayer === it && !isFinishing && !isDestroyed) {
                                it.start()
                                android.widget.Toast.makeText(this@ZxergramNativeHostActivity, "در حال پخش پیام صوتی", android.widget.Toast.LENGTH_SHORT).show()
                            }
                        }
                        player.setOnCompletionListener {
                            it.release()
                            if (audioPlayer === it) audioPlayer = null
                        }
                        player.setOnErrorListener { failed, _, _ ->
                            failed.release()
                            if (audioPlayer === failed) audioPlayer = null
                            android.widget.Toast.makeText(this@ZxergramNativeHostActivity, "پخش پیام صوتی ناموفق بود", android.widget.Toast.LENGTH_LONG).show()
                            true
                        }
                        player.setDataSource(download.url)
                        player.prepareAsync()
                    }.onFailure { error ->
                        audioPlayer?.release()
                        audioPlayer = null
                        showMessage("پخش پیام صوتی ناموفق بود", error.message ?: "خطای ناشناخته")
                    }
                }
            }.onFailure { error ->
                main.post { showMessage("دریافت پیام صوتی ناموفق بود", error.message ?: "خطای ناشناخته") }
            }
        }
    }

    private fun openAttachment(
        conversationId: String,
        attachment: ZxergramAttachment
    ) {
        worker.execute {
            runCatching {
                mediaGateway.downloadUrl(
                    sessions.validAccessToken() ?: error("نشست معتبر نیست"),
                    conversationId,
                    attachment.id
                )
            }.onSuccess { download ->
                main.post {
                    runCatching {
                        val filename = download.filename
                            .replace(Regex("[\\\\/\\u0000-\\u001f]"), "_")
                            .take(180)
                            .ifBlank { attachment.filename }
                        val request = DownloadManager.Request(android.net.Uri.parse(download.url))
                            .setTitle(filename)
                            .setDescription("دریافت فایل از ZXERGRAM")
                            .setMimeType(download.contentType.ifBlank { attachment.contentType })
                            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                            .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, filename)
                            .setAllowedOverMetered(true)
                            .setAllowedOverRoaming(false)
                        val manager = getSystemService(DOWNLOAD_SERVICE) as DownloadManager
                        manager.enqueue(request)
                        android.widget.Toast.makeText(
                            this@ZxergramNativeHostActivity,
                            "دریافت فایل آغاز شد",
                            android.widget.Toast.LENGTH_SHORT
                        ).show()
                    }.onFailure { error ->
                        android.widget.Toast.makeText(
                            this@ZxergramNativeHostActivity,
                            error.message ?: "دریافت فایل ناموفق بود",
                            android.widget.Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }.onFailure { error ->
                main.post {
                    android.widget.Toast.makeText(
                        this@ZxergramNativeHostActivity,
                        error.message ?: "دریافت لینک فایل ناموفق بود",
                        android.widget.Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    private fun renderMessages(
        conversationId: String,
        adapter: MessageAdapter,
        list: RecyclerListView
    ) {
        worker.execute {
            runCatching {
                gateway.messages(
                    sessions.validAccessToken() ?: error("نشست معتبر نیست"),
                    conversationId,
                    null,
                    50
                )
            }.onSuccess { page ->
                main.post {
                    if (activeConversationId != conversationId ||
                        activeMessageAdapter !== adapter ||
                        activeMessageList !== list ||
                        isFinishing || isDestroyed
                    ) return@post
                    adapter.submitInitial(page)
                    if (adapter.itemCount > 0) list.scrollToPosition(adapter.itemCount - 1)
                    worker.execute {
                        runCatching {
                            val token = sessions.validAccessToken()
                            if (token != null) gateway.markConversationRead(token, conversationId)
                        }
                    }
                }
            }.onFailure { error ->
                main.post {
                    if (activeConversationId != conversationId ||
                        activeMessageAdapter !== adapter ||
                        activeMessageList !== list ||
                        isFinishing || isDestroyed
                    ) return@post
                    android.widget.Toast.makeText(
                        this@ZxergramNativeHostActivity,
                        error.message ?: "خطا در دریافت پیام‌ها",
                        android.widget.Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    private fun markConversationReadAsync(conversationId: String) {
        worker.execute {
            runCatching {
                val token = sessions.validAccessToken()
                if (token != null) gateway.markConversationRead(token, conversationId)
            }
        }
    }

    private fun refreshReadReceipts(
        conversationId: String,
        adapter: MessageAdapter,
        list: RecyclerListView
    ) {
        worker.execute {
            runCatching {
                gateway.messages(
                    sessions.validAccessToken() ?: error("نشست معتبر نیست"),
                    conversationId,
                    null,
                    50
                )
            }.onSuccess { page ->
                main.post {
                    if (activeConversationId != conversationId ||
                        activeMessageAdapter !== adapter ||
                        activeMessageList !== list ||
                        isFinishing || isDestroyed
                    ) return@post
                    adapter.updateReadCounts(page.messages)
                }
            }
        }
    }

    private fun loadOlderMessages(
        conversationId: String,
        adapter: MessageAdapter,
        list: RecyclerListView
    ) {
        val cursor = adapter.before ?: return
        val cursorId = adapter.beforeId ?: return
        val manager = list.layoutManager as? LinearLayoutManager ?: return
        val firstVisible = manager.findFirstVisibleItemPosition().coerceAtLeast(0)
        val firstView = manager.findViewByPosition(firstVisible)
        val topOffset = firstView?.top ?: 0
        adapter.loadingOlder = true
        worker.execute {
            runCatching {
                gateway.messages(
                    sessions.validAccessToken() ?: error("نشست معتبر نیست"),
                    conversationId,
                    cursor,
                    50,
                    cursorId
                )
            }.onSuccess { page ->
                main.post {
                    if (activeConversationId != conversationId ||
                        activeMessageAdapter !== adapter ||
                        activeMessageList !== list ||
                        isFinishing || isDestroyed
                    ) return@post
                    val added = page.messages.size
                    adapter.prependOlder(page)
                    if (added > 0) {
                        manager.scrollToPositionWithOffset(firstVisible + added, topOffset)
                    }
                }
            }.onFailure { error ->
                main.post {
                    if (activeConversationId != conversationId ||
                        activeMessageAdapter !== adapter ||
                        activeMessageList !== list ||
                        isFinishing || isDestroyed
                    ) return@post
                    adapter.loadingOlder = false
                    android.widget.Toast.makeText(
                        this@ZxergramNativeHostActivity,
                        error.message ?: "دریافت پیام‌های قدیمی‌تر ناموفق بود",
                        android.widget.Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    private fun showMessageActions(
        conversationId: String,
        message: com.zxergram.adapter.messaging.ZxergramMessage,
        adapter: MessageAdapter,
        anchor: View
    ) {
        val menu = android.widget.PopupMenu(this, anchor)
        REACTION_OPTIONS.forEachIndexed { index, emoji ->
            menu.menu.add(0, REACTION_MENU_BASE + index, index, "واکنش ${emoji}")
        }
        menu.menu.add(0, 4, 20, "پاسخ")
        menu.menu.add(0, 5, 2, "فوروارد")
        menu.menu.add(0, 6, 3, if (activePinnedMessageId == message.id) "برداشتن سنجاق" else "سنجاق کردن")
        val mine = message.senderId == accountId
        if (mine) {
            menu.menu.add(0, 2, 1, "ویرایش پیام")
            menu.menu.add(0, 3, 2, "حذف پیام")
        }
        menu.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                4 -> {
                    activeReplyTarget = message
                    activeReplyPreview?.apply {
                        text = "پاسخ به: ${message.body.take(90)}"
                        visibility = View.VISIBLE
                    }
                }
                6 -> worker.execute {
                    val removing = activePinnedMessageId == message.id
                    runCatching {
                        val token = sessions.validAccessToken() ?: error("نشست معتبر نیست")
                        if (removing) gateway.unpinMessage(token, conversationId)
                        else gateway.pinMessage(token, conversationId, message.id)
                    }.onSuccess {
                        main.post {
                            if (activeConversationId != conversationId || isFinishing || isDestroyed) return@post
                            activePinnedMessageId = if (removing) null else message.id
                            activePinnedBanner?.apply {
                                text = if (removing) "" else "📌 پیام سنجاق‌شده: ${message.body.take(110)}"
                                visibility = if (removing) View.GONE else View.VISIBLE
                            }
                            android.widget.Toast.makeText(
                                this@ZxergramNativeHostActivity,
                                if (removing) "سنجاق برداشته شد" else "پیام سنجاق شد",
                                android.widget.Toast.LENGTH_SHORT
                            ).show()
                        }
                    }.onFailure { error ->
                        main.post {
                            android.widget.Toast.makeText(this@ZxergramNativeHostActivity, error.message ?: "تغییر پیام سنجاق‌شده ناموفق بود", android.widget.Toast.LENGTH_LONG).show()
                        }
                    }
                }
                5 -> worker.execute {
                    runCatching {
                        gateway.conversations(sessions.validAccessToken() ?: error("نشست معتبر نیست"))
                            .filter { it.id != conversationId }
                    }.onSuccess { destinations ->
                        main.post {
                            if (isFinishing || isDestroyed) return@post
                            if (destinations.isEmpty()) {
                                android.widget.Toast.makeText(this, "برای فوروارد، ابتدا یک گفتگوی دیگر بسازید.", android.widget.Toast.LENGTH_LONG).show()
                            } else {
                                val labels = destinations.map { target ->
                                    target.title ?: target.members.firstOrNull { it.id != accountId }?.displayName ?: "گفتگو"
                                }.toTypedArray()
                                android.app.AlertDialog.Builder(this)
                                    .setTitle("فوروارد پیام به")
                                    .setItems(labels) { _, index ->
                                        val target = destinations[index]
                                        worker.execute {
                                            runCatching {
                                                gateway.forwardMessage(
                                                    sessions.validAccessToken() ?: error("نشست معتبر نیست"),
                                                    conversationId,
                                                    message.id,
                                                    target.id
                                                )
                                            }.onSuccess {
                                                main.post {
                                                    android.widget.Toast.makeText(this, "پیام فوروارد شد", android.widget.Toast.LENGTH_SHORT).show()
                                                }
                                            }.onFailure { error ->
                                                main.post {
                                                    android.widget.Toast.makeText(this, error.message ?: "فوروارد ناموفق بود", android.widget.Toast.LENGTH_LONG).show()
                                                }
                                            }
                                        }
                                    }
                                    .setNegativeButton("لغو", null)
                                    .show()
                            }
                        }
                    }.onFailure { error ->
                        main.post {
                            android.widget.Toast.makeText(this, error.message ?: "دریافت گفتگوها ناموفق بود", android.widget.Toast.LENGTH_LONG).show()
                        }
                    }
                }
                in REACTION_MENU_BASE until (REACTION_MENU_BASE + REACTION_OPTIONS.size) -> {
                    val emoji = REACTION_OPTIONS[item.itemId - REACTION_MENU_BASE]
                    worker.execute {
                        runCatching {
                            val token = sessions.validAccessToken() ?: error("نشست معتبر نیست")
                            gateway.addReaction(token, message.id, emoji)
                            gateway.reactions(token, message.id)
                        }.onSuccess { reactions ->
                            main.post {
                                if (activeConversationId == conversationId &&
                                    activeMessageAdapter === adapter &&
                                    !isFinishing && !isDestroyed
                                ) adapter.updateReactions(message.id, reactions)
                            }
                        }.onFailure { error -> main.post {
                            android.widget.Toast.makeText(this, error.message ?: "ثبت واکنش ناموفق بود", android.widget.Toast.LENGTH_LONG).show()
                        } }
                    }
                }
                2 -> {
                    val editor = EditText(this).apply {
                        setText(message.body)
                        setTextColor(Color.WHITE)
                        setPadding(dp(12), dp(8), dp(12), dp(8))
                    }
                    android.app.AlertDialog.Builder(this)
                        .setTitle("ویرایش پیام")
                        .setView(editor)
                        .setNegativeButton("لغو", null)
                        .setPositiveButton("ذخیره") { _, _ ->
                            val updated = editor.text.toString().trim()
                            if (updated.isNotEmpty()) worker.execute {
                                runCatching {
                                    gateway.editMessage(
                                        sessions.validAccessToken() ?: error("نشست معتبر نیست"),
                                        conversationId,
                                        message.id,
                                        updated
                                    )
                                }.onSuccess { updatedMessage -> main.post {
                                    if (activeConversationId == conversationId &&
                                        activeMessageAdapter === adapter &&
                                        !isFinishing && !isDestroyed
                                    ) adapter.upsertRealtime(updatedMessage)
                                } }.onFailure { error -> main.post {
                                    android.widget.Toast.makeText(this, error.message ?: "ویرایش پیام ناموفق بود", android.widget.Toast.LENGTH_LONG).show()
                                } }
                            }
                        }
                        .show()
                }
                3 -> android.app.AlertDialog.Builder(this)
                    .setTitle("حذف پیام")
                    .setMessage("این پیام حذف شود؟")
                    .setNegativeButton("لغو", null)
                    .setPositiveButton("حذف") { _, _ ->
                        worker.execute {
                            runCatching {
                                gateway.deleteMessage(
                                    sessions.validAccessToken() ?: error("نشست معتبر نیست"),
                                    conversationId,
                                    message.id
                                )
                            }.onSuccess { main.post {
                                if (activeConversationId == conversationId &&
                                    activeMessageAdapter === adapter &&
                                    !isFinishing && !isDestroyed
                                ) adapter.removeRealtime(message.id)
                            } }.onFailure { error -> main.post {
                                android.widget.Toast.makeText(this, error.message ?: "حذف پیام ناموفق بود", android.widget.Toast.LENGTH_LONG).show()
                            } }
                        }
                    }
                    .show()
            }
            true
        }
        menu.show()
    }

    private fun showStickerPicker(conversationId: String, adapter: MessageAdapter, list: RecyclerListView) {
        worker.execute {
            runCatching {
                val token = sessions.validAccessToken() ?: error("نشست معتبر نیست")
                val availablePacks = (
                    stickerGateway.installedPacks(token) + stickerGateway.myPacks(token)
                ).distinctBy { it.id }
                availablePacks.flatMap { pack ->
                    stickerGateway.pack(token, pack.id).stickers.map { sticker -> pack to sticker }
                }
            }.onSuccess { choices ->
                main.post {
                    if (choices.isEmpty()) {
                        showMessage("استیکری پیدا نشد", "ابتدا یک پک عمومی را نصب کنید یا از بخش مدیریت استیکرها پک بسازید.")
                        return@post
                    }
                    val labels = choices.map { (pack, sticker) -> "${pack.title} · ${sticker.filename}" }.toTypedArray()
                    android.app.AlertDialog.Builder(this).setTitle("انتخاب استیکر")
                        .setItems(labels) { _, index ->
                            val selected = choices[index].second
                            worker.execute {
                                runCatching { gateway.sendSticker(sessions.validAccessToken() ?: error("نشست معتبر نیست"), conversationId, selected.id) }
                                    .onSuccess { main.post { if (activeConversationId == conversationId) renderMessages(conversationId, adapter, list) } }
                                    .onFailure { error -> main.post { showMessage("ارسال استیکر ناموفق", error.message ?: "خطا") } }
                            }
                        }.setNegativeButton("بستن", null).show()
                }
            }.onFailure { error -> main.post { showMessage("دریافت استیکرها ناموفق", error.message ?: "خطا") } }
        }
    }

    private fun stickerCacheDirectory(ownerId: String): File {
        val accountDigest = MessageDigest.getInstance("SHA-256")
            .digest(ownerId.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return File(File(cacheDir, "zxergram-stickers"), accountDigest)
    }

    private fun pruneStickerCache(directory: File, keep: File) {
        val files = directory.listFiles()?.filter { it.isFile && it != keep }
            ?.sortedBy { it.lastModified() } ?: return
        var total = (directory.listFiles()?.filter { it.isFile }?.sumOf { it.length() } ?: 0L)
        for (file in files) {
            if (total <= MAX_STICKER_CACHE_BYTES) break
            val length = file.length()
            if (file.delete()) total -= length
        }
    }

    /**
     * Renders TGS stickers with Telegram Android's native RLottie engine.
     * The API validates the uploaded document; the client still bounds gzip
     * expansion and keeps the decoded JSON in the app-private cache.
     */
    private fun loadStickerAnimation(stickerId: String, image: RLottieImageView) {
        worker.execute {
            runCatching {
                val cacheDir = stickerCacheDirectory(accountId).apply { mkdirs() }
                val digest = MessageDigest.getInstance("SHA-256")
                    .digest(stickerId.toByteArray(Charsets.UTF_8))
                    .joinToString("") { "%02x".format(it) }
                val jsonFile = File(cacheDir, "$digest.json")
                if (!jsonFile.isFile || jsonFile.length() == 0L) {
                    val token = sessions.validAccessToken() ?: throw IOException("نشست معتبر نیست")
                    val url = stickerGateway.stickerDownloadUrl(token, stickerId)
                    val compressed = stickerGateway.downloadTgs(url)
                    val jsonBytes = GZIPInputStream(ByteArrayInputStream(compressed)).use { input ->
                        val output = ByteArrayOutputStream()
                        val buffer = ByteArray(8192)
                        var total = 0
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            total += count
                            if (total > MAX_TGS_JSON_BYTES) throw IOException("TGS document expands beyond the 2 MB limit")
                            output.write(buffer, 0, count)
                        }
                        output.toByteArray()
                    }
                    val json = String(jsonBytes, Charsets.UTF_8)
                    val document = JSONObject(json)
                    val width = document.optInt("w")
                    val height = document.optInt("h")
                    val frameRate = document.optDouble("fr")
                    val firstFrame = document.optDouble("ip")
                    val lastFrame = document.optDouble("op")
                    if (width != 512 || height != 512 || frameRate <= 0.0 ||
                        lastFrame <= firstFrame || lastFrame - firstFrame > 1800.0 ||
                        !document.optJSONArray("layers").let { it != null && it.length() <= 100 }
                    ) {
                        throw IOException("TGS animation metadata is invalid")
                    }
                    val temporary = File(cacheDir, "$digest.tmp")
                    temporary.writeText(json, Charsets.UTF_8)
                    if (!temporary.renameTo(jsonFile)) {
                        temporary.delete()
                        throw IOException("Could not cache the sticker animation")
                    }
                    pruneStickerCache(cacheDir, jsonFile)
                }
                jsonFile.setLastModified(System.currentTimeMillis())
                runCatching {
                    RLottieDrawable(jsonFile, null, dp(160), dp(160), null, false, null, 0, false)
                }.getOrElse { error ->
                    jsonFile.delete()
                    throw error
                }
            }.onSuccess { drawable ->
                main.post {
                    if (image.tag == stickerId && !isFinishing && !isDestroyed) {
                        image.setAnimation(drawable)
                        image.playAnimation()
                    } else {
                        drawable.recycle(false)
                    }
                }
            }.onFailure { error ->
                main.post {
                    if (image.tag == stickerId && !isFinishing && !isDestroyed) {
                        image.contentDescription = "استیکر بارگذاری نشد"
                        android.widget.Toast.makeText(
                            this@ZxergramNativeHostActivity,
                            error.message ?: "بارگذاری استیکر ناموفق بود",
                            android.widget.Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
        }
    }

    /** Native management surface for ZXERGRAM-owned sticker packs. */
    private fun showStickerPacks() {
        root = baseRoot()
        root.addView(telegramActionBar("مدیریت استیکرها"), matchWrap(height = dp(56), bottom = 8))
        root.addView(action("‹  بازگشت") { showInbox() }, matchWrap(height = 44, bottom = 8))
        root.addView(action("پک‌های عمومی و نصب استیکر") { showPublicStickerPacks() }, matchWrap(height = 48, bottom = 8))
        root.addView(action("ساخت پک جدید") { promptCreateStickerPack() }, matchWrap(height = 48, bottom = 8))
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply { addView(list) }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        list.addView(label("در حال دریافت پک‌ها…", 14f, false, MUTED), matchWrap(top = 16))
        worker.execute {
            runCatching { stickerGateway.myPacks(sessions.validAccessToken() ?: error("نشست معتبر نیست")) }
                .onSuccess { packs -> main.post {
                    list.removeAllViews()
                    if (packs.isEmpty()) list.addView(label("هنوز پکی نساخته‌اید.", 14f, false, MUTED), matchWrap(top = 16))
                    packs.forEach { pack ->
                        val card = LinearLayout(this).apply {
                            orientation = LinearLayout.VERTICAL
                            setPadding(dp(12), dp(10), dp(12), dp(10))
                            background = rounded(CARD, 14)
                        }
                        card.addView(label(pack.title, 16f, true, Color.WHITE), matchWrap(bottom = 4))
                        card.addView(label("@${pack.shortName} · ${pack.stickerCount} استیکر · ${if (pack.published) "منتشرشده" else "پیش‌نویس"}", 12f, false, MUTED), matchWrap(bottom = 8))
                        val controls = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                        controls.addView(action("افزودن TGS") {
                            stickerUploadPackId = pack.id
                            val picker = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                                addCategory(Intent.CATEGORY_OPENABLE)
                                type = "*/*"
                            }
                            startActivityForResult(picker, STICKER_REQUEST)
                        }, LinearLayout.LayoutParams(0, dp(42), 1f))
                        if (!pack.published) controls.addView(action("انتشار") {
                            worker.execute {
                                runCatching { stickerGateway.publish(sessions.validAccessToken() ?: error("نشست معتبر نیست"), pack.id) }
                                    .onSuccess { main.post { showStickerPacks() } }
                                    .onFailure { error -> main.post { showMessage("انتشار ناموفق", error.message ?: "خطا") } }
                            }
                        }, LinearLayout.LayoutParams(0, dp(42), 1f))
                        card.addView(controls, matchWrap())
                        list.addView(card, matchWrap(bottom = 8))
                    }
                } }
                .onFailure { error -> main.post { list.removeAllViews(); list.addView(label(error.message ?: "خطا در دریافت پک‌ها", 14f, false, ERROR), matchWrap(top = 16)) } }
        }
    }

    private fun showPublicStickerPacks() {
        root = baseRoot()
        root.addView(telegramActionBar("پک‌های عمومی استیکر"), matchWrap(height = dp(56), bottom = 8))
        root.addView(action("‹  بازگشت به مدیریت استیکرها") { showStickerPacks() }, matchWrap(height = 44, bottom = 8))
        val query = EditText(this).apply {
            hint = "جست‌وجوی نام پک یا شناسه"
            setTextColor(Color.WHITE)
            setHintTextColor(MUTED)
            setPadding(dp(12), 0, dp(12), 0)
            background = rounded(CARD, 12)
        }
        root.addView(query, matchWrap(height = 48, bottom = 8))
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply { addView(list) }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(action("جست‌وجو") { loadPublicStickerPacks(query.text.toString(), list) }, matchWrap(height = 46, top = 8))
        setContentView(root)
        loadPublicStickerPacks("", list)
    }

    private fun loadPublicStickerPacks(query: String, list: LinearLayout) {
        list.removeAllViews()
        list.addView(label("در حال دریافت پک‌های عمومی…", 13f, false, MUTED), matchWrap(top = 12))
        worker.execute {
            runCatching {
                val token = sessions.validAccessToken() ?: error("نشست معتبر نیست")
                val packs = stickerGateway.search(token, query)
                val installed = stickerGateway.installedPacks(token).map { it.id }.toSet()
                packs to installed
            }.onSuccess { (packs, installed) ->
                main.post {
                    list.removeAllViews()
                    if (packs.isEmpty()) {
                        list.addView(label("پک عمومی‌ای پیدا نشد.", 13f, false, MUTED), matchWrap(top = 12))
                    }
                    packs.forEach { pack ->
                        val card = LinearLayout(this).apply {
                            orientation = LinearLayout.VERTICAL
                            setPadding(dp(12), dp(10), dp(12), dp(10))
                            background = rounded(CARD, 14)
                        }
                        card.addView(label(pack.title, 15f, true, Color.WHITE), matchWrap(bottom = 4))
                        card.addView(label("@${pack.shortName} · ${pack.stickerCount} استیکر", 12f, false, MUTED), matchWrap(bottom = 8))
                        card.addView(action(if (pack.id in installed) "حذف از استیکرهای من" else "نصب پک") {
                            worker.execute {
                                runCatching {
                                    val token = sessions.validAccessToken() ?: error("نشست معتبر نیست")
                                    if (pack.id in installed) stickerGateway.uninstall(token, pack.id)
                                    else stickerGateway.install(token, pack.id)
                                }.onSuccess { main.post { loadPublicStickerPacks(query, list) } }
                                    .onFailure { error -> main.post { showMessage("تغییر پک ناموفق", error.message ?: "خطا") } }
                            }
                        }, matchWrap(height = 42))
                        list.addView(card, matchWrap(bottom = 8))
                    }
                }
            }.onFailure { error ->
                main.post {
                    list.removeAllViews()
                    list.addView(label(error.message ?: "دریافت پک‌ها ناموفق بود", 13f, false, ERROR), matchWrap(top = 12))
                }
            }
        }
    }

    private fun promptCreateStickerPack() {
        val fields = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        val title = EditText(this).apply { hint = "نام پک"; setTextColor(Color.WHITE) }
        val shortName = EditText(this).apply { hint = "شناسه انگلیسی، مانند zxergram_fun"; setTextColor(Color.WHITE) }
        fields.addView(title, matchWrap(bottom = 8))
        fields.addView(shortName, matchWrap())
        android.app.AlertDialog.Builder(this)
            .setTitle("ساخت پک استیکر")
            .setView(fields)
            .setNegativeButton("لغو", null)
            .setPositiveButton("ساخت") { _, _ ->
                val packTitle = title.text.toString().trim()
                val packShortName = shortName.text.toString().trim().lowercase()
                if (packTitle.isBlank() || !Regex("^[a-z0-9_]{4,40}$").matches(packShortName)) {
                    showMessage("اطلاعات نامعتبر", "نام پک و شناسه ۴ تا ۴۰ حرفی انگلیسی وارد کنید.")
                } else worker.execute {
                    runCatching {
                        stickerGateway.createPack(
                            sessions.validAccessToken() ?: error("نشست معتبر نیست"),
                            packTitle,
                            packShortName
                        )
                    }.onSuccess { main.post { showStickerPacks() } }
                        .onFailure { error -> main.post { showMessage("ساخت پک ناموفق", error.message ?: "خطا") } }
                }
            }
            .show()
    }

    private fun uploadSelectedTgs(packId: String, uri: android.net.Uri) {
        worker.execute {
            runCatching {
                stickerGateway.uploadTgs(
                    sessions.validAccessToken() ?: error("نشست معتبر نیست"),
                    packId,
                    contentResolver,
                    uri
                )
            }.onSuccess { main.post {
                android.widget.Toast.makeText(this, "استیکر بارگذاری شد", android.widget.Toast.LENGTH_SHORT).show()
                showStickerPacks()
            } }.onFailure { error -> main.post {
                showMessage("بارگذاری استیکر ناموفق", error.message ?: "فایل TGS معتبر نیست.")
            } }
        }
    }

    private fun showNewConversation() {
        val screenGeneration = ++auxiliaryScreenGeneration
        root = baseRoot()
        root.addView(telegramActionBar("گفتگوی جدید"), matchWrap(height = dp(56), bottom = 8))
        root.addView(action("‹  بازگشت") { showInbox() }, matchWrap(bottom = 8, height = 44))
        val query = EditText(this).apply { hint = "نام کاربری یا نام شخص"; setTextColor(Color.WHITE); setHintTextColor(MUTED); background = rounded(CARD, 14); setPadding(dp(12), 0, dp(12), 0) }
        root.addView(query, matchWrap(height = 50, bottom = 8))
        val groupTitle = EditText(this).apply {
            hint = "نام گروه (اختیاری)"
            setTextColor(Color.WHITE)
            setHintTextColor(MUTED)
            background = rounded(CARD, 14)
            setPadding(dp(12), 0, dp(12), 0)
        }
        root.addView(groupTitle, matchWrap(height = 48, bottom = 8))
        val selectedIds = linkedSetOf<String>()
        val results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(results, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(action("جست‌وجو") {
            val value = query.text.toString().trim()
            if (value.length >= 2) worker.execute {
                runCatching { gateway.searchUsers(sessions.validAccessToken() ?: error("نشست معتبر نیست"), value) }
                    .onSuccess { users -> main.post {
                        if (screenGeneration != auxiliaryScreenGeneration || isFinishing || isDestroyed) return@post
                        results.removeAllViews()
                        selectedIds.clear()
                        users.filter { it.id != accountId }.forEach { user ->
                            val check = CheckBox(this).apply {
                                text = user.displayName + (user.username?.let { "  @$it" } ?: "")
                                setTextColor(Color.WHITE)
                                buttonTintList = android.content.res.ColorStateList.valueOf(BLUE)
                                setPadding(dp(8), dp(6), dp(8), dp(6))
                                setOnCheckedChangeListener { _, checked ->
                                    if (checked) selectedIds.add(user.id) else selectedIds.remove(user.id)
                                }
                                setOnLongClickListener {
                                    val popup = android.widget.PopupMenu(this@ZxergramNativeHostActivity, this)
                                    popup.menu.add("مسدودکردن کاربر")
                                    popup.menu.add("گزارش تخلف")
                                    popup.setOnMenuItemClickListener { item ->
                                        when (item.title.toString()) {
                                            "مسدودکردن کاربر" -> android.app.AlertDialog.Builder(this@ZxergramNativeHostActivity)
                                                .setTitle("مسدودکردن ${user.displayName}")
                                                .setMessage("این کاربر دیگر نمی‌تواند در گفتگوی مستقیم به تو پیام بدهد.")
                                                .setNegativeButton("انصراف", null)
                                                .setPositiveButton("مسدودکردن") { _, _ ->
                                                    worker.execute {
                                                        runCatching { moderationGateway.block(sessions.validAccessToken() ?: error("نشست معتبر نیست"), user.id) }
                                                            .onSuccess { main.post { android.widget.Toast.makeText(this@ZxergramNativeHostActivity, "کاربر مسدود شد", android.widget.Toast.LENGTH_SHORT).show() } }
                                                            .onFailure { error -> main.post { showMessage("خطا", error.message ?: "مسدودسازی ناموفق بود") } }
                                                    }
                                                }.show()
                                            "گزارش تخلف" -> {
                                                val reasons = arrayOf("هرزنامه", "مزاحمت", "جعل هویت", "کلاهبرداری", "سایر")
                                                val values = arrayOf("spam", "harassment", "impersonation", "scam", "other")
                                                android.app.AlertDialog.Builder(this@ZxergramNativeHostActivity)
                                                    .setTitle("گزارش ${user.displayName}")
                                                    .setItems(reasons) { _, which ->
                                                        worker.execute {
                                                            runCatching {
                                                                moderationGateway.report(sessions.validAccessToken() ?: error("نشست معتبر نیست"), user.id, values[which])
                                                            }.onSuccess { main.post { android.widget.Toast.makeText(this@ZxergramNativeHostActivity, "گزارش برای بررسی ارسال شد", android.widget.Toast.LENGTH_SHORT).show() } }
                                                                .onFailure { error -> main.post { showMessage("خطا", error.message ?: "ارسال گزارش ناموفق بود") } }
                                                        }
                                                    }.show()
                                            }
                                        }
                                        true
                                    }
                                    popup.show()
                                    true
                                }
                            }
                            results.addView(check, matchWrap(bottom = 4, height = 54))
                        }
                        if (users.isEmpty()) results.addView(label("کاربری پیدا نشد.", 13f, false, MUTED), matchWrap())
                    } }
                    .onFailure { e -> main.post { if (screenGeneration == auxiliaryScreenGeneration && !isFinishing && !isDestroyed) results.addView(label(e.message ?: "جست‌وجو ناموفق بود", 13f, false, ERROR), matchWrap()) } }
            }
        }, matchWrap(height = 48, bottom = 8))
        root.addView(action("شروع گفتگوی خصوصی با یک نفر") {
            val member = selectedIds.singleOrNull()
            if (member == null) {
                results.addView(label("برای گفتگوی خصوصی دقیقاً یک نفر انتخاب کنید.", 12f, false, ERROR), matchWrap())
            } else {
                val selectedName = "گفتگوی خصوصی"
worker.execute {
                    runCatching {
                        gateway.createConversation(
                            sessions.validAccessToken() ?: error("نشست معتبر نیست"),
                            listOf(member),
                            "direct"
                        )
                    }.onSuccess { created ->
                        main.post { if (screenGeneration == auxiliaryScreenGeneration && !isFinishing && !isDestroyed) openChat(created.id, selectedName) }
                    }.onFailure { error ->
                        main.post { if (screenGeneration == auxiliaryScreenGeneration && !isFinishing && !isDestroyed) results.addView(label(error.message ?: "ساخت گفتگو ناموفق بود", 12f, false, ERROR), matchWrap()) }
                    }
                }
            }
        }, matchWrap(height = 48, bottom = 8))
        root.addView(action("ساخت گروه با افراد انتخاب‌شده") {
            val members = selectedIds.toList()
            if (members.isEmpty()) {
                results.addView(label("حداقل یک عضو انتخاب کنید.", 12f, false, ERROR), matchWrap())
            } else {
                val title = groupTitle.text.toString().trim().takeIf { it.isNotBlank() }
                worker.execute {
                    runCatching {
                        gateway.createConversation(
                            sessions.validAccessToken() ?: error("نشست معتبر نیست"),
                            members,
                            "group",
                            title
                        )
                    }.onSuccess { created ->
                        main.post { if (screenGeneration == auxiliaryScreenGeneration && !isFinishing && !isDestroyed) openChat(created.id, title ?: "گروه جدید") }
                    }.onFailure { error ->
                        main.post { if (screenGeneration == auxiliaryScreenGeneration && !isFinishing && !isDestroyed) results.addView(label(error.message ?: "ساخت گروه ناموفق بود", 12f, false, ERROR), matchWrap()) }
                    }
                }
            }
        }, matchWrap(height = 48))
        setContentView(root)
    }

    private fun ensureRealtimeConnected() {
        if (!::realtimeGateway.isInitialized || realtimeSocket != null || realtimeConnecting || accountId.isBlank()) return
        realtimeConnecting = true
        worker.execute {
            runCatching {
                val token = sessions.validAccessToken() ?: error("نشست معتبر نیست")
                realtimeGateway.connect(token, object : ZxergramRealtimeGateway.Listener {
                    override fun onConnected() {
                        main.post {
                            realtimeReconnectAttempt = 0
                            realtimeReconnectScheduled = false
                            main.removeCallbacks(realtimeReconnect)
                        }
                    }
                    override fun onEvent(event: JSONObject) {
                        main.post { handleRealtimeEvent(event) }
                    }
                    override fun onClosed(code: Int, reason: String) {
                        main.post {
                            realtimeSocket = null
                            realtimeConnecting = false
                            scheduleRealtimeReconnect()
                        }
                    }
                    override fun onFailure(error: Throwable, httpStatus: Int?) {
                        main.post {
                            realtimeSocket = null
                            realtimeConnecting = false
                            scheduleRealtimeReconnect()
                        }
                    }
                })
            }.onSuccess { socket ->
                main.post {
                    if (isFinishing || isDestroyed) {
                        socket.close(1000, "host_destroyed")
                        realtimeConnecting = false
                    } else {
                        realtimeSocket = socket
                        realtimeConnecting = false
                    }
                }
            }.onFailure {
                main.post {
                    realtimeConnecting = false
                    scheduleRealtimeReconnect()
                }
            }
        }
    }

    /** Reconnect with bounded exponential backoff; never spin on a failed network. */
    private fun scheduleRealtimeReconnect() {
        if (accountId.isBlank() || isFinishing || isDestroyed || realtimeReconnectScheduled) return
        val delayMs = minOf(60_000L, 1_000L shl minOf(realtimeReconnectAttempt, 6))
        realtimeReconnectAttempt = (realtimeReconnectAttempt + 1).coerceAtMost(6)
        realtimeReconnectScheduled = true
        main.postDelayed(realtimeReconnect, delayMs)
    }

    private fun handleRealtimeEvent(event: JSONObject) {
        if (isFinishing || isDestroyed) return
        val type = event.optString("type")
        val message = event.optJSONObject("message")
        if (type == "typing.start" || type == "typing.stop") {
            val conversationId = event.optString("conversationId")
            val userId = event.optString("userId")
            if (conversationId == activeConversationId && userId.isNotBlank()) {
                if (type == "typing.start") typingUsers.add(userId) else typingUsers.remove(userId)
                updateTypingIndicator()
            }
            return
        }
        val conversationId = event.optString("conversationId").takeIf { it.isNotBlank() }
            ?: message?.optString("conversation_id")?.takeIf { it.isNotBlank() }
        when (type) {
            "message.new", "message.updated", "message.deleted" -> {
                if (conversationId != null && conversationId == activeConversationId) {
                    val adapter = activeMessageAdapter
                    val list = activeMessageList
                    if (adapter != null && list != null) {
                        when (type) {
                            "message.new", "message.updated" -> {
                                val parsed = message?.let { runCatching { gateway.parseRealtimeMessage(it) }.getOrNull() }
                                if (parsed != null) {
                                    val layout = list.layoutManager as? LinearLayoutManager
                                    val wasNearBottom = layout == null ||
                                        layout.findLastVisibleItemPosition() >= adapter.itemCount - 3
                                    adapter.upsertRealtime(parsed)
                                    if (type == "message.new") markConversationReadAsync(conversationId)
                                    if (type == "message.new" && wasNearBottom) {
                                        list.scrollToPosition(adapter.itemCount - 1)
                                    }
                                } else {
                                    renderMessages(conversationId, adapter, list)
                                }
                            }
                            "message.deleted" -> {
                                val messageId = event.optString("messageId")
                                if (messageId.isNotBlank()) adapter.removeRealtime(messageId)
                                else renderMessages(conversationId, adapter, list)
                            }
                        }
                    }
                } else if (activeConversationId == null) {
                    showInbox()
                }
            }
            "message.pinned", "message.unpinned" -> {
                if (conversationId != null && conversationId == activeConversationId) {
                    worker.execute {
                        runCatching { gateway.pinnedMessage(sessions.validAccessToken() ?: error("نشست معتبر نیست"), conversationId) }
                            .onSuccess { pin ->
                                main.post {
                                    if (activeConversationId != conversationId || isFinishing || isDestroyed) return@post
                                    activePinnedMessageId = pin?.messageId
                                    activePinnedBanner?.apply {
                                        text = pin?.let { "📌 پیام سنجاق‌شده: ${it.body.take(110)}" }.orEmpty()
                                        visibility = if (pin == null) View.GONE else View.VISIBLE
                                    }
                                }
                            }
                    }
                }
            }
            "conversation.read" -> {
                if (conversationId != null && conversationId == activeConversationId) {
                    val adapter = activeMessageAdapter
                    val list = activeMessageList
                    if (adapter != null && list != null) refreshReadReceipts(conversationId, adapter, list)
                } else if (activeConversationId == null) {
                    showInbox()
                }
            }
        }
    }

    private fun scheduleTyping(conversationId: String) {
        val socket = realtimeSocket ?: return
        if (typingConversationId != conversationId || !typingActive) {
            if (typingActive) stopTyping()
            if (runCatching { realtimeGateway.sendTypingStart(socket, conversationId) }.getOrDefault(false)) {
                typingConversationId = conversationId
                typingActive = true
            }
        }
        main.removeCallbacks(typingStopRunnable)
        if (typingActive) main.postDelayed(typingStopRunnable, 2_000L)
    }

    private fun stopTyping(conversationId: String? = null) {
        if (conversationId != null && typingConversationId != conversationId) return
        main.removeCallbacks(typingStopRunnable)
        typingStopRunnable.run()
    }

    private fun updateTypingIndicator() {
        val indicator = activeTypingIndicator ?: return
        val visible = typingUsers.isNotEmpty()
        indicator.text = if (typingUsers.size > 1) "چند نفر در حال نوشتن…" else "در حال نوشتن…"
        indicator.visibility = if (visible) View.VISIBLE else View.GONE
    }

    private fun showMarketplace() {
        val screenGeneration = ++auxiliaryScreenGeneration
        root = baseRoot()
        root.addView(telegramActionBar("بازارچه ZXERGRAM", ::showInbox), matchWrap(height = dp(56), bottom = 8))
        root.addView(label("در حال دریافت شناسه‌ها و هدایا…", 14f, false, MUTED), matchWrap())
        setContentView(root)
        worker.execute {
            runCatching {
                walletGateway.marketplaceAssets(sessions.validAccessToken() ?: error("نشست معتبر نیست"))
            }.onSuccess { assets ->
                main.post {
                    if (screenGeneration != auxiliaryScreenGeneration || isFinishing || isDestroyed) return@post
                    root = baseRoot()
                    root.addView(telegramActionBar("بازارچه ZXERGRAM", ::showInbox), matchWrap(height = dp(56), bottom = 8))
                    val scroll = ScrollView(this).apply { isFillViewport = true }
                    val content = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        layoutDirection = View.LAYOUT_DIRECTION_RTL
                    }
                    scroll.addView(content)
                    root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
                    content.addView(label("شناسه‌های ویژه، نام‌های کاربری و هدایا", 13f, false, MUTED), matchWrap(bottom = 10))
                    if (assets.isEmpty()) {
                        content.addView(label("در حال حاضر مورد قابل‌عرضه‌ای وجود ندارد.", 14f, false, MUTED), matchWrap())
                    }
                    assets.forEach { asset ->
                        val card = LinearLayout(this).apply {
                            orientation = LinearLayout.VERTICAL
                            setPadding(dp(14), dp(12), dp(14), dp(12))
                            background = rounded(CARD, 14)
                        }
                        val type = when (asset.type) {
                            "username" -> "نام کاربری"
                            "vanity_number" -> "شناسه عددی ویژه"
                            "gift" -> "هدیه"
                            else -> "دارایی"
                        }
                        card.addView(label(type, 11f, true, BLUE), matchWrap(bottom = 3))
                        card.addView(label(asset.title, 16f, true), matchWrap(bottom = 4))
                        if (asset.code.isNotBlank()) card.addView(label(asset.code, 13f, false, MUTED), matchWrap(bottom = 4))
                        if (asset.description.isNotBlank()) card.addView(label(asset.description, 12f, false, MUTED), matchWrap(bottom = 6))
                        val amount = String.format(java.util.Locale.US, "%.2f", asset.priceMinor / 100.0)
                        card.addView(label("$amount ${asset.currency}", 14f, true), matchWrap(bottom = 8))
                        card.addView(action("ثبت درخواست و بررسی توسط مدیر") {
                            android.app.AlertDialog.Builder(this)
                                .setTitle("درخواست رزرو")
                                .setMessage("برای «${asset.title}» درخواست ثبت شود؟ پرداخت در این مرحله انجام نمی‌شود و سفارش باید توسط مدیر بررسی شود.")
                                .setNegativeButton("انصراف", null)
                                .setPositiveButton("ثبت درخواست") { _, _ ->
                                    worker.execute {
                                        runCatching {
                                            walletGateway.requestMarketplaceOrder(
                                                sessions.validAccessToken() ?: error("نشست معتبر نیست"),
                                                asset.id
                                            )
                                        }.onSuccess { order ->
                                            main.post {
                                                if (screenGeneration == auxiliaryScreenGeneration && !isFinishing && !isDestroyed) {
                                                    showMessage(
                                                        "درخواست ثبت شد",
                                                        "کد سفارش: ${order.id}\nوضعیت: ${order.status}\nمبلغ: ${String.format(java.util.Locale.US, "%.2f", order.amountMinor / 100.0)} ${order.currency}\nدر انتظار بررسی مدیر است؛ هنوز پرداخت یا واگذاری انجام نشده است."
                                                    )
                                                }
                                            }
                                        }.onFailure { error ->
                                            main.post {
                                                if (screenGeneration == auxiliaryScreenGeneration && !isFinishing && !isDestroyed) {
                                                    android.widget.Toast.makeText(this, error.message ?: "ثبت درخواست ناموفق بود", android.widget.Toast.LENGTH_LONG).show()
                                                }
                                            }
                                        }
                                    }
                                }.show()
                        }, matchWrap(height = 44))
                        content.addView(card, matchWrap(bottom = 10))
                    }
                    setContentView(root)
                }
            }.onFailure { error ->
                main.post {
                    if (screenGeneration == auxiliaryScreenGeneration && !isFinishing && !isDestroyed) {
                        showMessage("خطا در بازارچه", error.message ?: "دریافت فهرست بازارچه ناموفق بود")
                    }
                }
            }
        }
    }

    private fun showWallet() {
        val screenGeneration = ++auxiliaryScreenGeneration
        root = baseRoot()
        root.addView(telegramActionBar("کیف پول و امکانات", ::showInbox), matchWrap(height = dp(56), bottom = 8))
        root.addView(label("در حال دریافت موجودی و اشتراک‌ها…", 14f, false, MUTED), matchWrap())
        setContentView(root)
        worker.execute {
            runCatching {
                walletGateway.snapshot(sessions.validAccessToken() ?: error("نشست معتبر نیست"))
            }.onSuccess { wallet ->
                main.post {
                    if (screenGeneration != auxiliaryScreenGeneration || isFinishing || isDestroyed) return@post
                    root = baseRoot()
                    root.addView(telegramActionBar("کیف پول و امکانات", ::showInbox), matchWrap(height = dp(56), bottom = 10))
                    val content = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        layoutDirection = View.LAYOUT_DIRECTION_RTL
                        setPadding(0, 0, 0, dp(12))
                    }
                    val scroll = ScrollView(this).apply { isFillViewport = true }
                    scroll.addView(content)
                    root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
                    val starsCard = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(dp(14), dp(12), dp(14), dp(12))
                        background = rounded(CARD, 14)
                    }
                    starsCard.addView(label("⭐ موجودی استارز", 14f, true, MUTED), matchWrap(bottom = 4))
                    starsCard.addView(label(wallet.starBalance(), 26f, true, Color.WHITE), matchWrap(bottom = 4))
                    starsCard.addView(label("واحد اختصاصی: ZXERGRAM STARS", 11f, false, MUTED), matchWrap(bottom = 8))
                    val canPurchase = wallet.canPurchase()
                    val packageArray = wallet.starPackages.optJSONArray("packages")
                    if (packageArray == null || packageArray.length() == 0) {
                        starsCard.addView(label("بسته‌ای برای استارز تعریف نشده است.", 12f, false, MUTED), matchWrap(bottom = 6))
                    } else for (index in 0 until packageArray.length()) {
                        val pack = packageArray.optJSONObject(index) ?: continue
                        val packageId = pack.optString("id")
                        val amount = pack.optLong("amount")
                        val priceMinor = pack.optLong("price_minor")
                        val currency = pack.optString("currency", "USD")
                        val priceLabel = if (currency == "USD") "$" + (priceMinor / 100) + "." + (priceMinor % 100).toString().padStart(2, '0') + " USD" else "$priceMinor $currency"
                        starsCard.addView(action(
                            if (canPurchase) "$amount ⭐ · $priceLabel · دریافت فوری" else "$amount ⭐ · $priceLabel · خرید غیرفعال"
                        ) {
                            if (!canPurchase || packageId.isBlank()) return@action
                            worker.execute {
                                runCatching {
                                    val token = sessions.validAccessToken() ?: error("نشست معتبر نیست")
                                    walletGateway.purchaseStars(token, packageId, java.util.UUID.randomUUID().toString())
                                }.onSuccess {
                                    main.post {
                                        if (screenGeneration != auxiliaryScreenGeneration || isFinishing || isDestroyed) return@post
                                        android.widget.Toast.makeText(this@ZxergramNativeHostActivity, "$amount استارز اضافه شد", android.widget.Toast.LENGTH_SHORT).show()
                                        showWallet()
                                    }
                                }.onFailure { error ->
                                    main.post { android.widget.Toast.makeText(this@ZxergramNativeHostActivity, error.message ?: "دریافت استارز ناموفق بود", android.widget.Toast.LENGTH_LONG).show() }
                                }
                            }
                        }.also { it.isEnabled = canPurchase }, matchWrap(top = 5))
                    }
                    content.addView(starsCard, matchWrap(bottom = 10))

                    val premiumCard = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(dp(14), dp(12), dp(14), dp(12))
                        background = rounded(CARD, 14)
                    }
                    premiumCard.addView(label("💎 وضعیت پرمیوم", 14f, true, MUTED), matchWrap(bottom = 4))
                    premiumCard.addView(label(wallet.premiumTitle(), 18f, true, Color.WHITE), matchWrap(bottom = 4))
                    wallet.premiumExpiry().takeIf { it.isNotBlank() }?.let {
                        premiumCard.addView(label(it, 12f, false, MUTED), matchWrap())
                    }
                    content.addView(premiumCard, matchWrap(bottom = 10))

                    content.addView(label("🎁 هدایا", 16f, true), matchWrap(bottom = 5))
                    val gifts = wallet.giftItems()
                    if (gifts.isEmpty()) content.addView(label("هدیه فعالی در حساب شما نیست.", 12f, false, MUTED), matchWrap(bottom = 10))
                    else gifts.forEach { content.addView(label(it, 13f, false), matchWrap(bottom = 4)) }

                    content.addView(label("💎 طرح‌های پرمیوم", 16f, true), matchWrap(top = 8, bottom = 5))
                    val planArray = wallet.plans.optJSONArray("plans")
                    if (planArray == null || planArray.length() == 0) content.addView(label("در حال حاضر طرح فعالی منتشر نشده است.", 12f, false, MUTED), matchWrap(bottom = 8))
                    else for (index in 0 until planArray.length()) {
                        val plan = planArray.optJSONObject(index) ?: continue
                        val planId = plan.optString("id")
                        val title = plan.optString("title")
                        val days = plan.optInt("duration_days")
                        val priceMinor = plan.optLong("price_minor")
                        val currency = plan.optString("currency", "USD")
                        val priceLabel = if (currency == "USD") "$" + (priceMinor / 100) + "." + (priceMinor % 100).toString().padStart(2, '0') + " USD" else "$priceMinor $currency"
                        content.addView(label("$title · $days روز · $priceLabel", 13f, false, MUTED), matchWrap(bottom = 4))
                        content.addView(action(
                            if (canPurchase) "فعال‌سازی فوری برای حساب مدیریتی" else "خرید برای اعضا غیرفعال است"
                        ) {
                            if (!canPurchase || planId.isBlank()) return@action
                            worker.execute {
                                runCatching {
                                    val token = sessions.validAccessToken() ?: error("نشست معتبر نیست")
                                    walletGateway.purchasePremium(token, planId, java.util.UUID.randomUUID().toString())
                                }.onSuccess {
                                    main.post {
                                        if (screenGeneration != auxiliaryScreenGeneration || isFinishing || isDestroyed) return@post
                                        android.widget.Toast.makeText(this@ZxergramNativeHostActivity, "پرمیوم فعال شد", android.widget.Toast.LENGTH_SHORT).show()
                                        showWallet()
                                    }
                                }.onFailure { error ->
                                    main.post { android.widget.Toast.makeText(this@ZxergramNativeHostActivity, error.message ?: "فعال‌سازی پرمیوم ناموفق بود", android.widget.Toast.LENGTH_LONG).show() }
                                }
                            }
                        }.also { it.isEnabled = canPurchase }, matchWrap(bottom = 8))
                    }

                    content.addView(label("تراکنش‌های اخیر استارز", 16f, true), matchWrap(top = 8, bottom = 5))
                    val transactions = wallet.recentTransactions()
                    if (transactions.isEmpty()) content.addView(label("هنوز تراکنشی ثبت نشده است.", 12f, false, MUTED), matchWrap())
                    else transactions.forEach { transaction ->
                        content.addView(label(transaction, 12f, false, MUTED), matchWrap(bottom = 5))
                    }
                    content.addView(label(if (canPurchase) "خرید استارز و فعال‌سازی پرمیوم برای حساب مالک/ادمین، بدون پرداخت خارجی انجام می‌شود." else "اعضای عادی فقط کاتالوگ و قیمت‌ها را می‌بینند؛ خرید برای این حساب غیرفعال است.", 11f, false, MUTED), matchWrap(top = 12))
                    setContentView(root)
                }
            }.onFailure { error ->
                main.post {
                    if (screenGeneration == auxiliaryScreenGeneration && !isFinishing && !isDestroyed) {
                        showMessage("خطا در کیف پول", error.message ?: "دریافت اطلاعات کیف پول ممکن نشد")
                    }
                }
            }
        }
    }

    private fun showEvents() {
        val screenGeneration = ++auxiliaryScreenGeneration
        root = baseRoot()
        root.addView(telegramActionBar("رویدادها", ::showInbox), matchWrap(height = dp(56), bottom = 8))
        root.addView(label("در حال دریافت رویدادها…", 14f, false, MUTED), matchWrap())
        setContentView(root)
        worker.execute {
            runCatching { eventGateway.list(sessions.validAccessToken() ?: error("نشست معتبر نیست")) }
                .onSuccess { events ->
                    main.post {
                        if (screenGeneration != auxiliaryScreenGeneration || isFinishing || isDestroyed) return@post
                        root = baseRoot()
                        root.addView(telegramActionBar("رویدادها", ::showInbox), matchWrap(height = dp(56), bottom = 8))
                        if (events.isEmpty()) {
                            root.addView(label("فعلاً رویداد فعالی وجود ندارد.", 14f, false, MUTED), matchWrap())
                        } else {
                            val scroll = ScrollView(this)
                            val column = LinearLayout(this).apply {
                                orientation = LinearLayout.VERTICAL
                                layoutDirection = View.LAYOUT_DIRECTION_RTL
                            }
                            events.forEach { event ->
                                val card = LinearLayout(this).apply {
                                    orientation = LinearLayout.VERTICAL
                                    setPadding(dp(14), dp(12), dp(14), dp(12))
                                    background = rounded(CARD, 14)
                                }
                                card.addView(label(event.title, 16f, true), matchWrap(bottom = 5))
                                if (event.body.isNotBlank()) card.addView(label(event.body, 13f, false, MUTED), matchWrap(bottom = 5))
                                card.addView(label("شروع: " + event.startsAt.replace("T", " ").take(16), 12f, false, MUTED), matchWrap(bottom = 8))
                                card.addView(action(
                                    if (event.reminderSet) "حذف یادآوری" else "یادآوری برای شروع رویداد"
                                ) {
                                    worker.execute {
                                        runCatching {
                                            val token = sessions.validAccessToken() ?: error("نشست معتبر نیست")
                                            if (event.reminderSet) eventGateway.removeReminder(token, event.id)
                                            else eventGateway.setReminder(token, event.id)
                                        }.onSuccess {
                                            main.post {
                                                android.widget.Toast.makeText(
                                                    this@ZxergramNativeHostActivity,
                                                    if (event.reminderSet) "یادآوری حذف شد" else "یادآوری ثبت شد",
                                                    android.widget.Toast.LENGTH_SHORT
                                                ).show()
                                                if (screenGeneration == auxiliaryScreenGeneration && !isFinishing && !isDestroyed) showEvents()
                                            }
                                        }.onFailure { error ->
                                            main.post {
                                                android.widget.Toast.makeText(this@ZxergramNativeHostActivity, error.message ?: "ثبت یادآوری ناموفق بود", android.widget.Toast.LENGTH_LONG).show()
                                            }
                                        }
                                    }
                                }, matchWrap(height = 44))
                                column.addView(card, matchWrap(bottom = 10))
                            }
                            scroll.addView(column)
                            root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
                        }
                        setContentView(root)
                    }
                }
                .onFailure { error ->
                    main.post {
                        if (!isFinishing && !isDestroyed) showMessage("خطا در رویدادها", error.message ?: "دریافت رویدادها ممکن نشد")
                    }
                }
        }
    }

    private fun showNotifications() {
        val screenGeneration = ++auxiliaryScreenGeneration
        root = baseRoot()
        root.addView(telegramActionBar("اعلان‌ها", ::showInbox), matchWrap(height = dp(56), bottom = 8))
        root.addView(label("در حال دریافت اعلان‌ها…", 14f, false, MUTED), matchWrap())
        setContentView(root)
        worker.execute {
            runCatching { notificationGateway.list(sessions.validAccessToken() ?: error("نشست معتبر نیست")) }
                .onSuccess { notifications ->
                    main.post {
                        if (screenGeneration != auxiliaryScreenGeneration || isFinishing || isDestroyed) return@post
                        root = baseRoot()
                        root.addView(telegramActionBar("اعلان‌ها", ::showInbox), matchWrap(height = dp(56), bottom = 8))
                        val unread = notifications.count { it.readAt == null }
                        root.addView(label("همه: ${notifications.size}   •   خوانده‌نشده: $unread", 13f, false, MUTED), matchWrap(bottom = 10))
                        if (unread > 0) {
                            root.addView(action("خوانده‌شدن همه اعلان‌ها") {
                                worker.execute {
                                    runCatching {
                                        notificationGateway.markAllRead(
                                            sessions.validAccessToken() ?: error("نشست معتبر نیست")
                                        )
                                    }.onSuccess { marked ->
                                        main.post {
                                            if (screenGeneration == auxiliaryScreenGeneration && !isFinishing && !isDestroyed) {
                                                android.widget.Toast.makeText(
                                                    this@ZxergramNativeHostActivity,
                                                    "$marked اعلان خوانده‌شده علامت خورد",
                                                    android.widget.Toast.LENGTH_SHORT
                                                ).show()
                                                showNotifications()
                                            }
                                        }
                                    }.onFailure { error ->
                                        main.post {
                                            if (screenGeneration == auxiliaryScreenGeneration && !isFinishing && !isDestroyed) {
                                                android.widget.Toast.makeText(
                                                    this@ZxergramNativeHostActivity,
                                                    error.message ?: "علامت‌گذاری اعلان‌ها ناموفق بود",
                                                    android.widget.Toast.LENGTH_LONG
                                                ).show()
                                            }
                                        }
                                    }
                                }
                            }, matchWrap(height = 46, bottom = 10))
                        }
                        if (notifications.isEmpty()) {
                            root.addView(label("هنوز اعلانی ندارید.", 14f, false, MUTED), matchWrap())
                        } else {
                            val scroll = ScrollView(this)
                            val column = LinearLayout(this).apply {
                                orientation = LinearLayout.VERTICAL
                                layoutDirection = View.LAYOUT_DIRECTION_RTL
                            }
                            notifications.forEach { item ->
                                val row = LinearLayout(this).apply {
                                    orientation = LinearLayout.VERTICAL
                                    setPadding(dp(14), dp(12), dp(14), dp(12))
                                    background = rounded(if (item.readAt == null) 0xFF202B3A.toInt() else CARD, 14)
                                    isClickable = item.readAt == null
                                    if (item.readAt == null) setOnClickListener {
                                        worker.execute {
                                            runCatching {
                                                notificationGateway.markRead(
                                                    sessions.validAccessToken() ?: error("نشست معتبر نیست"),
                                                    item.id
                                                )
                                            }.onSuccess { main.post { if (!isFinishing && !isDestroyed) showNotifications() } }
                                                .onFailure { error ->
                                                    main.post {
                                                        android.widget.Toast.makeText(this@ZxergramNativeHostActivity, error.message ?: "علامت‌گذاری اعلان ناموفق بود", android.widget.Toast.LENGTH_LONG).show()
                                                    }
                                                }
                                        }
                                    }
                                }
                                row.addView(label(
                                    (if (item.readAt == null) "●  " else "") + item.title,
                                    15f, item.readAt == null
                                ), matchWrap(bottom = 5))
                                if (item.body.isNotBlank()) row.addView(label(item.body, 13f, false, MUTED), matchWrap(bottom = 4))
                                row.addView(label(item.createdAt.replace("T", " ").take(16), 11f, false, MUTED), matchWrap())
                                column.addView(row, matchWrap(bottom = 8))
                            }
                            scroll.addView(column)
                            root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
                        }
                        setContentView(root)
                    }
                }
                .onFailure { error ->
                    main.post {
                        if (screenGeneration == auxiliaryScreenGeneration && !isFinishing && !isDestroyed) {
                            showMessage("خطا در اعلان‌ها", error.message ?: "دریافت اعلان‌ها ممکن نشد")
                        }
                    }
                }
        }
    }

    private fun showProfile() {
        val screenGeneration = ++auxiliaryScreenGeneration
        root = baseRoot()
        root.addView(telegramActionBar("حساب کاربری", ::showInbox), matchWrap(height = dp(56), bottom = 10))
        root.addView(label("در حال دریافت اطلاعات حساب…", 14f, false, MUTED), matchWrap())
        setContentView(root)
        worker.execute {
            runCatching {
                val token = sessions.validAccessToken() ?: error("نشست معتبر نیست")
                profileGateway.get(token) to profileGateway.progression(token)
            }
                .onSuccess { result ->
                    val profile = result.first
                    val progression = result.second
                    main.post {
                        if (screenGeneration != auxiliaryScreenGeneration || isFinishing || isDestroyed) return@post
                        root = baseRoot()
                        root.addView(telegramActionBar("حساب کاربری", ::showInbox), matchWrap(height = dp(56), bottom = 12))
                        root.addView(label("سطح ${profile.level}  •  شناسه: ${profile.id.take(8)}", 13f, false, MUTED), matchWrap(bottom = 8))
                        progression?.let { progress ->
                            val mode = if (progress.levelLocked) "سطح دستی" else "سطح خودکار"
                            root.addView(
                                label(
                                    "XP کل: ${progress.totalXp}  •  ${mode}  •  تا سطح بعد: ${progress.xpRemaining}",
                                    12f, false, MUTED
                                ),
                                matchWrap(bottom = 10)
                            )
                        }
                        val badges = listOf(
                            "تأییدشده" to profile.verified,
                            "شاخص" to profile.major,
                            "رسمی" to profile.official,
                            "سازنده" to profile.creator
                        ).filter { it.second }.joinToString("  •  ") { it.first }
                        if (badges.isNotBlank()) root.addView(label(badges, 13f, true, BLUE), matchWrap(bottom = 12))
                        root.addView(label("نام نمایشی", 13f, true, MUTED), matchWrap(bottom = 4))
                        val displayName = EditText(this).apply {
                            setSingleLine(true); setTextColor(Color.WHITE); setHintTextColor(MUTED)
                            hint = "نام نمایشی"; setText(profile.displayName)
                            background = rounded(CARD, 12); setPadding(dp(12), 0, dp(12), 0)
                        }
                        root.addView(displayName, matchWrap(height = 52, bottom = 12))
                        root.addView(label("نام کاربری", 13f, true, MUTED), matchWrap(bottom = 4))
                        val username = EditText(this).apply {
                            setSingleLine(true); setTextColor(Color.WHITE); setHintTextColor(MUTED)
                            hint = "username (۴ تا ۳۲ نویسه)"; setText(profile.username)
                            background = rounded(CARD, 12); setPadding(dp(12), 0, dp(12), 0)
                        }
                        root.addView(username, matchWrap(height = 52, bottom = 8))
                        root.addView(label("نام کاربری عمومی است و باید یکتا باشد.", 12f, false, MUTED), matchWrap(bottom = 16))
                        root.addView(action("ذخیره تغییرات") {
                            val newName = displayName.text.toString()
                            val newUsername = username.text.toString()
                            worker.execute {
                                runCatching {
                                    profileGateway.update(
                                        sessions.validAccessToken() ?: error("نشست معتبر نیست"),
                                        newName, newUsername
                                    )
                                }.onSuccess {
                                    main.post {
                                        if (screenGeneration == auxiliaryScreenGeneration && !isFinishing && !isDestroyed) {
                                            android.widget.Toast.makeText(this, "پروفایل ذخیره شد", android.widget.Toast.LENGTH_SHORT).show()
                                            showProfile()
                                        }
                                    }
                                }.onFailure { error ->
                                    main.post {
                                        if (!isFinishing && !isDestroyed) {
                                            showMessage("خطا در ذخیره پروفایل", error.message ?: "امکان ذخیره تغییرات وجود ندارد")
                                        }
                                    }
                                }
                            }
                        }, matchWrap(height = 50))
                        root.addView(action("مدیریت نشست‌های فعال") { showSessions() }, matchWrap(height = dp(50), top = 8))
                        root.addView(action("کاربران مسدودشده") { showBlockedUsers() }, matchWrap(height = dp(50), top = 8))
                        setContentView(root)
                    }
                }
                .onFailure { error ->
                    main.post {
                        if (!isFinishing && !isDestroyed) {
                            showMessage("خطا در دریافت پروفایل", error.message ?: "امکان دریافت اطلاعات حساب وجود ندارد")
                        }
                    }
                }
        }
    }

    private fun showSessions() {
        val screenGeneration = ++auxiliaryScreenGeneration
        root = baseRoot()
        root.addView(telegramActionBar("نشست‌های فعال", ::showProfile), matchWrap(height = dp(56), bottom = 10))
        root.addView(label("دستگاه‌هایی که با حساب تو وارد شده‌اند", 13f, false, MUTED), matchWrap(bottom = 8))
        root.addView(label("در صورت مشاهدهٔ دستگاه ناشناس، می‌توانی همان نشست یا همهٔ نشست‌ها را باطل کنی.", 12f, false, MUTED), matchWrap(bottom = 8))
        root.addView(label("باطل‌کردن نشست، دسترسی API آن دستگاه را فوراً لغو و اتصال زنده‌اش را قطع می‌کند؛ برای استفادهٔ دوباره باید مجدداً وارد حساب شود.", 11f, false, MUTED), matchWrap(bottom = 12))
        root.addView(action("خروج از همهٔ دستگاه‌ها") {
            android.app.AlertDialog.Builder(this)
                .setTitle("باطل‌کردن همهٔ نشست‌ها")
                .setMessage("همهٔ نشست‌های ورود این حساب باطل می‌شوند و این دستگاه نیز از حساب خارج خواهد شد.")
                .setNegativeButton("انصراف", null)
                .setPositiveButton("تأیید") { _, _ ->
                    worker.execute {
                        runCatching {
                            val token = sessions.validAccessToken() ?: error("نشست معتبر نیست")
                            sessionManagementGateway.revokeAll(token)
                        }.onSuccess {
                            main.post { if (!isFinishing && !isDestroyed) logout() }
                        }.onFailure { error ->
                            main.post {
                                if (!isFinishing && !isDestroyed) showMessage("خطا", error.message ?: "باطل‌کردن نشست‌ها ناموفق بود")
                            }
                        }
                    }
                }.show()
        }, matchWrap(height = dp(48), bottom = 14))
        root.addView(label("در حال دریافت نشست‌ها…", 13f, false, MUTED), matchWrap())
        setContentView(root)
        worker.execute {
            runCatching {
                sessionManagementGateway.list(sessions.validAccessToken() ?: error("نشست معتبر نیست"))
            }.onSuccess { devices ->
                main.post {
                    if (screenGeneration != auxiliaryScreenGeneration || isFinishing || isDestroyed) return@post
                    root = baseRoot()
                    root.addView(telegramActionBar("نشست‌های فعال", ::showProfile), matchWrap(height = dp(56), bottom = 10))
                    root.addView(label("نشست‌های ثبت‌شده: ${devices.size}", 13f, true, MUTED), matchWrap(bottom = 10))
                    devices.forEach { device ->
                        val card = LinearLayout(this).apply {
                            orientation = LinearLayout.VERTICAL
                            background = rounded(CARD, 14)
                            setPadding(dp(12), dp(8), dp(12), dp(8))
                        }
                        val deviceName = device.userAgent.ifBlank { "دستگاه نامشخص" }.take(140)
                        card.addView(label(if (device.isCurrent) "$deviceName · این دستگاه" else deviceName, 13f, true), matchWrap())
                        val details = listOf(device.ipAddress, device.createdAt, "انقضا: ${device.expiresAt}").filter { it.isNotBlank() }.joinToString("  •  ")
                        card.addView(label(details, 11f, false, MUTED), matchWrap(bottom = 6))
                        card.addView(action("باطل‌کردن این نشست") {
                            worker.execute {
                                runCatching {
                                    sessionManagementGateway.revoke(
                                        sessions.validAccessToken() ?: error("نشست معتبر نیست"), device.id
                                    )
                                }.onSuccess {
                                    main.post {
                                        if (screenGeneration == auxiliaryScreenGeneration && !isFinishing && !isDestroyed) {
                                            if (device.isCurrent) logout() else showSessions()
                                        }
                                    }
                                }.onFailure { error ->
                                    main.post { if (!isFinishing && !isDestroyed) showMessage("خطا", error.message ?: "باطل‌کردن نشست ناموفق بود") }
                                }
                            }
                        }, matchWrap(height = dp(42), top = 6))
                        root.addView(card, matchWrap(bottom = 10))
                    }
                    setContentView(root)
                }
            }.onFailure { error ->
                main.post {
                    if (screenGeneration == auxiliaryScreenGeneration && !isFinishing && !isDestroyed) {
                        showMessage("خطا در دریافت نشست‌ها", error.message ?: "امکان دریافت نشست‌ها وجود ندارد")
                    }
                }
            }
        }
    }

    private fun showBlockedUsers() {
        val generation = ++auxiliaryScreenGeneration
        root = baseRoot()
        root.addView(telegramActionBar("کاربران مسدودشده", ::showProfile), matchWrap(height = dp(56), bottom = 10))
        root.addView(label("درخواست‌های پیام مستقیم این کاربران مسدود است.", 12f, false, MUTED), matchWrap(bottom = 10))
        root.addView(label("در حال دریافت فهرست…", 13f, false, MUTED), matchWrap())
        setContentView(root)
        worker.execute {
            runCatching { moderationGateway.blockedUsers(sessions.validAccessToken() ?: error("نشست معتبر نیست")) }
                .onSuccess { users ->
                    main.post {
                        if (generation != auxiliaryScreenGeneration || isFinishing || isDestroyed) return@post
                        root = baseRoot()
                        root.addView(telegramActionBar("کاربران مسدودشده", ::showProfile), matchWrap(height = dp(56), bottom = 10))
                        if (users.isEmpty()) root.addView(label("فهرست مسدودی خالی است.", 14f, false, MUTED), matchWrap())
                        users.forEach { user ->
                            val card = LinearLayout(this).apply {
                                orientation = LinearLayout.HORIZONTAL
                                gravity = Gravity.CENTER_VERTICAL
                                background = rounded(CARD, 14)
                                setPadding(dp(12), dp(8), dp(12), dp(8))
                            }
                            val name = user.displayName.ifBlank { "کاربر ZXERGRAM" } + user.username.takeIf { it.isNotBlank() }?.let { "  @$it" }.orEmpty()
                            card.addView(label(name, 13f, true), LinearLayout.LayoutParams(0, -2, 1f))
                            card.addView(action("رفع مسدودی") {
                                worker.execute {
                                    runCatching { moderationGateway.unblock(sessions.validAccessToken() ?: error("نشست معتبر نیست"), user.id) }
                                        .onSuccess { main.post { if (generation == auxiliaryScreenGeneration && !isFinishing && !isDestroyed) showBlockedUsers() } }
                                        .onFailure { error -> main.post { showMessage("خطا", error.message ?: "رفع مسدودی ناموفق بود") } }
                                }
                            }, matchWrap(height = dp(42)))
                            root.addView(card, matchWrap(bottom = 8))
                        }
                        setContentView(root)
                    }
                }
                .onFailure { error -> main.post { if (generation == auxiliaryScreenGeneration && !isFinishing && !isDestroyed) showMessage("خطا", error.message ?: "دریافت فهرست ناموفق بود") } }
        }
    }

    private fun logout() {
        auxiliaryScreenGeneration++
        stopTyping()
        typingUsers.clear()
        realtimeSocket?.close(1000, "logout")
        realtimeSocket = null
        realtimeConnecting = false
        main.removeCallbacks(realtimeReconnect)
        runCatching { voiceRecorder?.stop() }
        runCatching { voiceRecorder?.release() }
        voiceRecorder = null
        runCatching { audioPlayer?.stop() }
        runCatching { audioPlayer?.release() }
        audioPlayer = null
        voiceRecordingFile?.delete()
        voiceRecordingFile = null
        realtimeReconnectScheduled = false
        val previousAccountId = accountId
        accountId = ""
        worker.execute {
            runCatching { sessions.logout() }
            if (previousAccountId.isNotBlank()) {
                runCatching { stickerCacheDirectory(previousAccountId).deleteRecursively() }
            }
            main.post { accountId = ""; openLogin() }
        }
    }

    private fun showMessage(title: String, message: String) {
        root = baseRoot()
        root.addView(telegramActionBar(title), matchWrap(height = dp(56), bottom = 8))
        root.addView(label(message, 14f, false, MUTED), matchWrap())
        setContentView(root)
    }


    /**
     * Uses Telegram Android's own ActionBar widget and theme-compatible sizing.
     * This is the first shared native UI component in the ZXERGRAM screen host;
     * data and navigation remain owned by ZXERGRAM rather than Telegram.
     */
    private fun telegramActionBar(title: String, onBack: (() -> Unit)? = null): ActionBar = ActionBar(this, null).apply {
        setTitle(title)
        setTitleColor(Theme.getColor(Theme.key_actionBarDefaultTitle))
        setBackgroundColor(Theme.getColor(Theme.key_actionBarDefault))
        setItemsColor(Theme.getColor(Theme.key_actionBarDefaultIcon), false)
        if (onBack == null) {
            setBackButtonImage(0)
        } else {
            setBackButtonImage(R.drawable.ic_ab_back)
            getBackButton()?.setOnClickListener { onBack() }
        }
    }

    private fun label(text: String, size: Float, bold: Boolean, color: Int = Color.WHITE) = TextView(this).apply {
        this.text = text; textSize = size; setTextColor(color)
        if (bold) typeface = Typeface.create("sans-serif", Typeface.BOLD)
        setPadding(dp(4), dp(5), dp(4), dp(5))
    }

    private fun action(text: String, click: () -> Unit) = Button(this).apply {
        this.text = text; isAllCaps = false; textSize = 14f; setTextColor(Color.WHITE)
        gravity = Gravity.CENTER_VERTICAL or Gravity.START
        background = rounded(CARD, 14); setPadding(dp(14), 0, dp(14), 0)
        setOnClickListener { click() }
    }

    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(radius).toFloat() }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private fun matchWrap(top: Int = 0, bottom: Int = 0, height: Int = ViewGroup.LayoutParams.WRAP_CONTENT) =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height).apply { topMargin = dp(top); bottomMargin = dp(bottom) }

    override fun onDestroy() {
        stopTyping()
        main.removeCallbacks(typingStopRunnable)
        main.removeCallbacks(realtimeReconnect)
        realtimeReconnectScheduled = false
        realtimeSocket?.close(1000, "host_destroyed")
        realtimeSocket = null
        runCatching { voiceRecorder?.stop() }
        runCatching { voiceRecorder?.release() }
        voiceRecorder = null
        runCatching { audioPlayer?.stop() }
        runCatching { audioPlayer?.release() }
        audioPlayer = null
        voiceRecordingFile?.delete()
        voiceRecordingFile = null
        voiceRecordingConversationId = null
        pendingVoiceConversationId = null
        worker.shutdownNow()
        reactionWorker.shutdownNow()
        super.onDestroy()
    }

    companion object {
        private val STICKER_MESSAGE = Regex("^\\[\\[ZXERGRAM_STICKER:([0-9a-fA-F-]{36})]]$")
        private val REACTION_OPTIONS = listOf("👍", "❤️", "😂", "😮", "😢", "🔥", "👏", "🎉")
        private const val REACTION_MENU_BASE = 20
        private const val LOGIN_REQUEST = 701
        private const val MEDIA_REQUEST = 702
        private const val STICKER_REQUEST = 703
        private const val VOICE_PERMISSION_REQUEST = 704
        private const val MAX_TGS_JSON_BYTES = 2 * 1024 * 1024
        private const val MAX_STICKER_CACHE_BYTES = 64L * 1024 * 1024
        private const val CONFIG_PREFS = "zxergram_connection"
        private const val CONFIG_API_URL = "api_base_url"
        private const val CHAT_LIST_ID = 0x5A455801
        private const val BG = 0xFF0A0C12.toInt()
        private const val CARD = 0xFF171B26.toInt()
        private const val BLUE_DARK = 0xFF244D88.toInt()
        private const val BLUE = 0xFF3478E5.toInt()
        private const val MUTED = 0xFF929DB1.toInt()
        private const val ERROR = 0xFFFF8585.toInt()
    }
}
