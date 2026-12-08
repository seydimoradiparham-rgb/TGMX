package com.zxergram.adapter.host

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.Components.AvatarDrawable

/**
 * ZXERGRAM conversation row using Telegram's avatar drawable and selector.
 * This is a ZXERGRAM-backed row, not Telegram DialogCell: no TLRPC or
 * Telegram account/controller state is fabricated.
 */
internal class ZxergramDialogRow(
    context: Context,
    title: String,
    preview: String,
    stableId: String,
    lastMessageAt: String? = null
) : LinearLayout(context) {

    init {
        orientation = HORIZONTAL
        layoutDirection = LAYOUT_DIRECTION_RTL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(12), dp(6), dp(12), dp(6))
        isClickable = true
        isFocusable = true
        background = Theme.createSelectorDrawable(0x22FFFFFF)

        val avatar = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER
            val parts = title.trim().split(Regex("\\s+"), limit = 2)
            val first = parts.firstOrNull().orEmpty().ifBlank { "ZXERGRAM" }
            val last = parts.getOrNull(1).orEmpty()
            val drawable = AvatarDrawable()
            drawable.setInfo(stableId.hashCode().toLong(), first, last)
            setImageDrawable(drawable)
        }
        addView(avatar, LayoutParams(dp(54), dp(54)).apply {
            marginStart = dp(2)
            marginEnd = dp(12)
        })

        val texts = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val heading = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val name = TextView(context).apply {
            text = title
            textSize = 16f
            setTextColor(Color.WHITE)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        val time = TextView(context).apply {
            text = lastMessageAt?.let(::clockText).orEmpty()
            textSize = 12f
            setTextColor(0xFF8995A7.toInt())
            gravity = Gravity.CENTER_VERTICAL
            maxLines = 1
        }
        heading.addView(name, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        heading.addView(time, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            marginStart = dp(8)
        })

        val message = TextView(context).apply {
            text = preview.ifBlank { "شروع گفتگو" }
            textSize = 14f
            setTextColor(0xFF9AA4B2.toInt())
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        texts.addView(heading, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        texts.addView(message, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(4)
        })
        addView(texts, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))

        addView(View(context).apply {
            setBackgroundColor(0x1FFFFFFF)
        }, LayoutParams(LayoutParams.MATCH_PARENT, dp(0.5f)))
    }

    private fun clockText(value: String): String {
        // API timestamps are ISO-8601. Keep this parser lightweight and safe
        // on the app's minSdk without requiring java.time desugaring.
        val time = Regex("T(\\d{2}:\\d{2})").find(value)?.groupValues?.getOrNull(1)
        return time.orEmpty()
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density + 0.5f).toInt()
}
