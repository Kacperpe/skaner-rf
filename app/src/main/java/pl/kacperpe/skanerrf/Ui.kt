package pl.kacperpe.skanerrf

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.android.material.button.MaterialButton

/** Wspólny wygląd: ciemne tło, fioletowy akcent, zaokrąglone karty. */
object Ui {
    val BG = Color.parseColor("#16141C")
    val SURFACE = Color.parseColor("#211E2B")
    val SURFACE2 = Color.parseColor("#2B2838")
    val ACCENT = Color.parseColor("#6D4AFF")
    val ACCENT_SOFT = Color.parseColor("#3A2F70")
    val TEXT = Color.WHITE
    val TEXT2 = Color.parseColor("#A7A4B5")
    val OK = Color.parseColor("#1EA885")
    val WARN = Color.parseColor("#FF9900")
    val BAD = Color.parseColor("#DC3251")

    fun rounded(color: Int, radiusDp: Int, ctx: Context, stroke: Int? = null): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = ctx.dp(radiusDp).toFloat()
            stroke?.let { setStroke(ctx.dp(1), it) }
        }

    fun h1(ctx: Context, t: String) = TextView(ctx).apply {
        text = t; textSize = 26f; setTypeface(typeface, Typeface.BOLD); setTextColor(TEXT)
    }

    fun h2(ctx: Context, t: String) = TextView(ctx).apply {
        text = t; textSize = 17f; setTypeface(typeface, Typeface.BOLD); setTextColor(TEXT)
        setPadding(0, ctx.dp(14), 0, ctx.dp(6))
    }

    fun body(ctx: Context, t: CharSequence = "") = TextView(ctx).apply { text = t; textSize = 14f; setTextColor(TEXT) }

    fun caption(ctx: Context, t: CharSequence = "") = TextView(ctx).apply { text = t; textSize = 12.5f; setTextColor(TEXT2) }

    fun mono(ctx: Context, t: CharSequence = "") = TextView(ctx).apply {
        text = t; textSize = 12f; typeface = Typeface.MONOSPACE; setTextColor(TEXT); setTextIsSelectable(true)
    }

    fun card(ctx: Context, color: Int = SURFACE): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(color, 16, ctx)
        val p = ctx.dp(16); setPadding(p, p, p, p)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { bottomMargin = ctx.dp(10) }
    }

    fun button(ctx: Context, t: String, primary: Boolean = true, onClick: () -> Unit) = MaterialButton(ctx).apply {
        text = t
        isAllCaps = false
        cornerRadius = ctx.dp(24)
        if (primary) {
            backgroundTintList = ColorStateList.valueOf(ACCENT); setTextColor(TEXT)
        } else {
            backgroundTintList = ColorStateList.valueOf(SURFACE2); setTextColor(TEXT)
        }
        setOnClickListener { onClick() }
    }

    fun chip(ctx: Context, t: String, color: Int = ACCENT_SOFT) = TextView(ctx).apply {
        text = t; textSize = 12f; setTextColor(TEXT)
        background = rounded(color, 14, ctx)
        setPadding(ctx.dp(10), ctx.dp(4), ctx.dp(10), ctx.dp(4))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { rightMargin = ctx.dp(6) }
    }

    enum class Level { OK, WARN, BAD, INFO }

    /** Wiersz wyniku audytu: kolorowa ikonka + tytuł + opis. */
    fun check(ctx: Context, level: Level, title: String, detail: String = ""): View {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, ctx.dp(6), 0, ctx.dp(6))
        }
        val (sym, col) = when (level) {
            Level.OK -> "✓" to OK; Level.WARN -> "!" to WARN; Level.BAD -> "✕" to BAD; Level.INFO -> "i" to ACCENT
        }
        val badge = TextView(ctx).apply {
            text = sym; gravity = Gravity.CENTER; setTextColor(Color.WHITE); textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            background = rounded(col, 12, ctx)
            layoutParams = LinearLayout.LayoutParams(ctx.dp(24), ctx.dp(24)).apply { rightMargin = ctx.dp(12); topMargin = ctx.dp(2) }
        }
        val texts = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(body(ctx, title))
        if (detail.isNotBlank()) texts.addView(caption(ctx, detail))
        row.addView(badge)
        row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        return row
    }

    /** Kafelek narzędzia na ekranie "Narzędzia". */
    fun tile(ctx: Context, emoji: String, title: String, sub: String, onClick: () -> Unit): View {
        val c = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(SURFACE, 16, ctx)
            val p = ctx.dp(14); setPadding(p, p, p, p)
            isClickable = true; isFocusable = true
            foreground = ctx.getDrawable(android.R.drawable.list_selector_background)
            setOnClickListener { onClick() }
        }
        c.addView(TextView(ctx).apply {
            text = emoji; textSize = 20f; gravity = Gravity.CENTER
            background = rounded(ACCENT_SOFT, 12, ctx)
            layoutParams = LinearLayout.LayoutParams(ctx.dp(40), ctx.dp(40)).apply { bottomMargin = ctx.dp(10) }
        })
        c.addView(body(ctx, title).apply { setTypeface(typeface, Typeface.BOLD); maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
        c.addView(caption(ctx, sub).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END })
        return c
    }

    /** Siatka kafelków po 2 w rzędzie. */
    fun grid(ctx: Context, tiles: List<View>): LinearLayout {
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        tiles.chunked(2).forEach { pair ->
            val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            pair.forEachIndexed { i, v ->
                row.addView(v, LinearLayout.LayoutParams(0, ctx.dp(132), 1f).apply {
                    if (i == 0) rightMargin = ctx.dp(5) else leftMargin = ctx.dp(5)
                    bottomMargin = ctx.dp(10)
                })
            }
            if (pair.size == 1) row.addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f).apply { leftMargin = ctx.dp(5) })
            col.addView(row)
        }
        return col
    }

    /**
     * Ekran z nagłówkiem. scroll=true: content w ScrollView.
     * Zwraca kontener na treść.
     */
    fun screen(a: Activity, title: String, subtitle: String? = null, scroll: Boolean = true): LinearLayout {
        val root = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(BG)
            fitsSystemWindows = true
        }
        val header = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(a.dp(8), a.dp(8), a.dp(16), a.dp(4))
        }
        header.addView(TextView(a).apply {
            text = "←"; textSize = 22f; setTextColor(TEXT); gravity = Gravity.CENTER
            setOnClickListener { a.finish() }
            layoutParams = LinearLayout.LayoutParams(a.dp(44), a.dp(44))
        })
        header.addView(TextView(a).apply {
            text = title; textSize = 20f; setTypeface(typeface, Typeface.BOLD); setTextColor(TEXT)
        })
        root.addView(header)
        val content = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(a.dp(16), a.dp(4), a.dp(16), a.dp(16))
        }
        if (subtitle != null) content.addView(caption(a, subtitle).apply { setPadding(0, 0, 0, a.dp(10)) })
        if (scroll) {
            root.addView(ScrollView(a).apply { addView(content) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        } else {
            root.addView(content, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        a.setContentView(root)
        return content
    }
}
