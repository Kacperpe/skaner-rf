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

/** Wspólny wygląd: industrial minimalism – granat + cyjan, zaokrąglone karty. */
object Ui {
    val BG = Color.parseColor("#090D14")
    val SURFACE = Color.parseColor("#141B26")
    val SURFACE2 = Color.parseColor("#1C2534")
    val BORDER = Color.parseColor("#293344")
    val ACCENT = Color.parseColor("#38BDF8")
    val ACCENT_SOFT = Color.parseColor("#13364A")
    val TEXT = Color.parseColor("#F1F5F9")
    val TEXT2 = Color.parseColor("#94A3B8")
    val OK = Color.parseColor("#10B981")
    val WARN = Color.parseColor("#F59E0B")
    val BAD = Color.parseColor("#EF4444")

    // tła kart dla stanów (stonowane tinty na granacie)
    val BG_BAD = Color.parseColor("#2A1620")
    val BG_WARN = Color.parseColor("#2A2114")
    val BG_INFO = Color.parseColor("#122230")

    @Volatile private var sans: Typeface? = null
    @Volatile private var mono: Typeface? = null
    @Volatile private var fontsTried = false

    private fun loadFonts(ctx: Context) {
        if (fontsTried) return
        fontsTried = true
        try { sans = Typeface.createFromAsset(ctx.assets, "fonts/Inter.ttf") } catch (_: Exception) {}
        try { mono = Typeface.createFromAsset(ctx.assets, "fonts/JetBrainsMono.ttf") } catch (_: Exception) {}
    }

    fun sans(ctx: Context): Typeface { loadFonts(ctx); return sans ?: Typeface.SANS_SERIF }
    fun sansBold(ctx: Context): Typeface { loadFonts(ctx); return Typeface.create(sans ?: Typeface.SANS_SERIF, Typeface.BOLD) }
    fun monoTf(ctx: Context): Typeface { loadFonts(ctx); return mono ?: Typeface.MONOSPACE }

    fun rounded(color: Int, radiusDp: Int, ctx: Context, stroke: Int? = null): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = ctx.dp(radiusDp).toFloat()
            stroke?.let { setStroke(ctx.dp(1), it) }
        }

    fun h1(ctx: Context, t: String) = TextView(ctx).apply {
        text = t; textSize = 25f; typeface = sansBold(ctx); setTextColor(TEXT); letterSpacing = -0.02f
    }

    fun h2(ctx: Context, t: String) = TextView(ctx).apply {
        text = t; textSize = 16f; typeface = sansBold(ctx); setTextColor(TEXT); letterSpacing = -0.01f
        setPadding(0, ctx.dp(16), 0, ctx.dp(6))
    }

    fun body(ctx: Context, t: CharSequence = "") = TextView(ctx).apply { text = t; textSize = 14f; typeface = sans(ctx); setTextColor(TEXT) }

    fun caption(ctx: Context, t: CharSequence = "") = TextView(ctx).apply { text = t; textSize = 12.5f; typeface = sans(ctx); setTextColor(TEXT2); setLineSpacing(ctx.dp(2).toFloat(), 1f) }

    fun mono(ctx: Context, t: CharSequence = "") = TextView(ctx).apply {
        text = t; textSize = 12.5f; typeface = monoTf(ctx); setTextColor(TEXT); setTextIsSelectable(true)
    }

    fun card(ctx: Context, color: Int = SURFACE): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(color, 14, ctx, if (color == SURFACE) BORDER else null)
        val p = ctx.dp(16); setPadding(p, p, p, p)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { bottomMargin = ctx.dp(10) }
    }

    fun button(ctx: Context, t: String, primary: Boolean = true, onClick: () -> Unit) = MaterialButton(ctx).apply {
        text = t
        isAllCaps = false
        cornerRadius = ctx.dp(12)
        typeface = sansBold(ctx)
        if (primary) {
            backgroundTintList = ColorStateList.valueOf(ACCENT); setTextColor(Color.parseColor("#04121C"))
        } else {
            backgroundTintList = ColorStateList.valueOf(SURFACE2); setTextColor(TEXT)
            strokeColor = ColorStateList.valueOf(BORDER); strokeWidth = ctx.dp(1)
        }
        setOnClickListener { onClick() }
    }

    fun chip(ctx: Context, t: String, color: Int = ACCENT_SOFT) = TextView(ctx).apply {
        text = t; textSize = 12.5f; typeface = sansBold(ctx)
        setTextColor(if (color == ACCENT) Color.parseColor("#04121C") else TEXT)
        background = rounded(color, 10, ctx, if (color != ACCENT) BORDER else null)
        setPadding(ctx.dp(12), ctx.dp(6), ctx.dp(12), ctx.dp(6))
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
            text = sym; gravity = Gravity.CENTER; setTextColor(Color.parseColor("#04121C")); textSize = 13f
            typeface = sansBold(ctx)
            background = rounded(col, 8, ctx)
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
            background = rounded(SURFACE, 14, ctx, BORDER)
            val p = ctx.dp(14); setPadding(p, p, p, p)
            isClickable = true; isFocusable = true
            foreground = ctx.getDrawable(android.R.drawable.list_selector_background)
            setOnClickListener { onClick() }
        }
        c.addView(TextView(ctx).apply {
            text = emoji; textSize = 20f; gravity = Gravity.CENTER
            background = rounded(ACCENT_SOFT, 10, ctx, BORDER)
            layoutParams = LinearLayout.LayoutParams(ctx.dp(40), ctx.dp(40)).apply { bottomMargin = ctx.dp(10) }
        })
        c.addView(body(ctx, title).apply { typeface = sansBold(ctx); maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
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
            text = title; textSize = 20f; typeface = sansBold(a); setTextColor(TEXT); letterSpacing = -0.01f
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
