package com.zxergram.adapter.auth

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import java.util.concurrent.Executors

/**
 * Standalone ZXERGRAM phone + administrator-issued activation-code entry.
 *
 * This activity intentionally does not launch Telegram LoginActivity or
 * LaunchActivity: doing so would create a Telegram/MTProto account lifecycle.
 * A native ZXERGRAM screen host must consume the successful result separately.
 */
class ZxergramLoginActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private lateinit var phone: EditText
    private lateinit var code: EditText
    private lateinit var displayName: EditText
    private lateinit var submit: Button
    private lateinit var progress: ProgressBar
    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.rgb(10, 12, 18)
        window.navigationBarColor = Color.rgb(10, 12, 18)
        window.decorView.layoutDirection = View.LAYOUT_DIRECTION_RTL
        setContentView(buildContent())
    }

    private fun buildContent(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(28), dp(28), dp(28), dp(28))
            setBackgroundColor(Color.rgb(10, 12, 18))
        }
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(30), dp(24), dp(26))
            background = rounded(Color.rgb(21, 25, 35), dp(22))
        }
        val brand = TextView(this).apply {
            text = "ZXERGRAM"
            textSize = 27f
            letterSpacing = .12f
            setTextColor(Color.WHITE)
            typeface = Typeface.create("sans-serif-black", Typeface.BOLD)
            gravity = Gravity.CENTER
        }
        val subtitle = TextView(this).apply {
            text = "ورود به حساب کاربری"
            textSize = 16f
            setTextColor(Color.rgb(190, 198, 214))
            gravity = Gravity.CENTER
            setPadding(0, dp(9), 0, dp(24))
        }
        phone = field("شماره تلفن با کد کشور", InputType.TYPE_CLASS_PHONE)
        code = field("کد فعال‌سازی ۸ رقمی", InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD)
        displayName = field("نام نمایشی (اختیاری)", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS)
        status = TextView(this).apply {
            textSize = 13f
            setTextColor(Color.rgb(255, 135, 135))
            gravity = Gravity.CENTER
            setPadding(0, dp(10), 0, dp(4))
        }
        progress = ProgressBar(this).apply { visibility = View.GONE }
        submit = Button(this).apply {
            text = "ورود"
            isAllCaps = false
            textSize = 15f
            setTextColor(Color.WHITE)
            background = rounded(Color.rgb(42, 105, 235), dp(14))
            setOnClickListener { signIn() }
        }
        val hint = TextView(this).apply {
            text = "کد ورود توسط مدیر سامانه در اختیار شما قرار می‌گیرد."
            textSize = 12f
            setTextColor(Color.rgb(135, 145, 165))
            gravity = Gravity.CENTER
            setPadding(0, dp(18), 0, 0)
        }
        panel.addView(brand, matchWrap())
        panel.addView(subtitle, matchWrap())
        panel.addView(phone, matchWrap(bottom = 12))
        panel.addView(code, matchWrap(bottom = 12))
        panel.addView(displayName, matchWrap(bottom = 16))
        panel.addView(submit, matchWrap(height = 50))
        panel.addView(progress, matchWrap(top = 12))
        panel.addView(status, matchWrap())
        panel.addView(hint, matchWrap())
        root.addView(panel, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        return root
    }

    private fun field(hintText: String, input: Int) = EditText(this).apply {
        hint = hintText
        inputType = input
        textSize = 15f
        singleLine = true
        setTextColor(Color.WHITE)
        setHintTextColor(Color.rgb(130, 140, 160))
        setPadding(dp(14), 0, dp(14), 0)
        background = rounded(Color.rgb(32, 38, 51), dp(12))
    }

    private fun signIn() {
        val phoneValue = phone.text.toString().trim()
        val codeValue = code.text.toString().trim()
        if (!phoneValue.matches(Regex("^\\+[1-9][0-9]{7,14}$"))) {
            status.text = "شماره را با + و کد کشور وارد کنید."
            return
        }
        if (!codeValue.matches(Regex("^[0-9]{8}$"))) {
            status.text = "کد فعال‌سازی باید دقیقاً ۸ رقم باشد."
            return
        }
        val baseUrl = intent.getStringExtra(EXTRA_API_BASE_URL)
            ?: applicationInfo.metaData?.getString(META_API_BASE_URL)
        if (baseUrl.isNullOrBlank() || !baseUrl.startsWith("https://", true)) {
            status.text = "نشانی امن سرور ZXERGRAM پیکربندی نشده است."
            return
        }
        // Snapshot every view value on the main thread before dispatching I/O.
        val displayNameValue = displayName.text.toString().trim()
        setBusy(true)
        status.text = ""
        worker.execute {
            try {
                val store = AndroidKeystoreSessionStore(applicationContext)
                val gateway = ZxergramAuthGateway(baseUrl, store)
                val session = ZxergramSessionCoordinator(gateway, store)
                    .signIn(phoneValue, codeValue, displayNameValue)
                main.post {
                    setBusy(false)
                    setResult(RESULT_OK, android.content.Intent().apply {
                        putExtra(RESULT_ACCOUNT_ID, session.account.id)
                        putExtra(RESULT_PHONE, session.account.phoneE164)
                        putExtra(RESULT_DISPLAY_NAME, session.account.displayName)
                        putExtra(RESULT_ROLE, session.account.role)
                    })
                    finish()
                }
            } catch (error: Exception) {
                main.post {
                    setBusy(false)
                    status.text = error.message?.take(180) ?: "ورود انجام نشد؛ اتصال سرور را بررسی کنید."
                }
            }
        }
    }

    private fun setBusy(busy: Boolean) {
        submit.isEnabled = !busy
        submit.alpha = if (busy) .55f else 1f
        progress.visibility = if (busy) View.VISIBLE else View.GONE
        phone.isEnabled = !busy
        code.isEnabled = !busy
        displayName.isEnabled = !busy
    }

    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radius.toFloat()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun matchWrap(top: Int = 0, bottom: Int = 0, height: Int = ViewGroup.LayoutParams.WRAP_CONTENT) =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height).apply {
            topMargin = dp(top)
            bottomMargin = dp(bottom)
        }

    override fun onDestroy() {
        worker.shutdownNow()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_API_BASE_URL = "com.zxergram.adapter.API_BASE_URL"
        const val META_API_BASE_URL = "com.zxergram.adapter.API_BASE_URL"
        const val RESULT_ACCOUNT_ID = "com.zxergram.adapter.ACCOUNT_ID"
        const val RESULT_PHONE = "com.zxergram.adapter.PHONE"
        const val RESULT_DISPLAY_NAME = "com.zxergram.adapter.DISPLAY_NAME"
        const val RESULT_ROLE = "com.zxergram.adapter.ROLE"
    }
}
