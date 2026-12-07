package com.zxergram.adapter.host

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.Components.AvatarDrawable

/**
 * ZXERGRAM-owned conversation row composed with Telegram Android's avatar
 * drawable and pressed-state selector. It deliberately consumes ZXERGRAM
 * strings/IDs rather than Telegram DialogCell/TLRPC models.
 */
internal class ZxergramDialogRow(
    context: Context,
    title: String,
    preview: String,
    stableId: String
) : LinearLayout(context) {

    init {
        orientation = HORIZONTAL
        layoutDirection = LAYOUT_DIRECTION_RTL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(12), dp(7), dp(12), dp(7))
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
        val name = TextView(context).apply {
            text = title
            textSize = 16f
            setTextColor(Color.WHITE)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        val message = TextView(context).apply {
            text = preview
            textSize = 14f
            setTextColor(0xFF9AA4B2.toInt())
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        texts.addView(name, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        texts.addView(message, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(3)
        })
        addView(texts, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density + 0.5f).toInt()
}
