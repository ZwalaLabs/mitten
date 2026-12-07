package com.askmitten.app

import android.content.Context
import android.content.res.Configuration
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.util.TypedValue
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.view.animation.PathInterpolator
import android.widget.TextView

object Look {
    // Set from the activity's own configuration in onCreate, after `look` has been applied to it; views read tokens as they are built.
    @Volatile
    var dark = false
        private set

    fun hex(s: String): Int {
        val v = s.removePrefix("#").toLong(16)
        return (if (s.length == 7) v or 0xFF000000 else v).toInt()
    }

    class Tone(light: String, dark: String) {
        val light = hex(light)
        val dark = hex(dark)
    }

    val TONES = linkedMapOf(
        "paper" to Tone("#F7F3EC", "#171512"),
        "card" to Tone("#FFFCF7", "#221F1B"),
        "well" to Tone("#ECE5D9", "#2C2823"),
        "line" to Tone("#DDD4C5", "#3B352E"),
        "ink" to Tone("#1E1C19", "#F4EFE7"),
        "soft" to Tone("#6B635A", "#A89F93"),
        "accent" to Tone("#FF6A3D", "#FF6A3D"),
        "ember" to Tone("#A63C17", "#FFB199"),
        "peach" to Tone("#FFE4D6", "#3A2118"),
        "cheek" to Tone("#FFB199", "#FFB199"),
        "good" to Tone("#2F7A4D", "#7CC79A"),
        "face" to Tone("#1E1C19", "#1E1C19"),
        "scrim" to Tone("#6B1E1C19", "#99000000"),
    )

    private fun tone(name: String) = TONES.getValue(name).let { if (dark) it.dark else it.light }

    val paper get() = tone("paper")
    val card get() = tone("card")
    val well get() = tone("well")
    val line get() = tone("line")
    val ink get() = tone("ink")
    val soft get() = tone("soft")
    val accent get() = tone("accent")
    val ember get() = tone("ember")
    val peach get() = tone("peach")
    val cheek get() = tone("cheek")
    val good get() = tone("good")
    val face get() = tone("face")
    val scrim get() = tone("scrim")
    val drop = hex("#7CC8FF")
    const val white = 0xFFFFFFFF.toInt()

    val skyDay = intArrayOf(hex("#9EA8F4"), hex("#C9B3EF"), hex("#F2A7B4"), hex("#FFD3B5"))
    val skyDayStops = floatArrayOf(0f, 0.42f, 0.76f, 1f)
    val skyNight = intArrayOf(hex("#0B1B3A"), hex("#1E2F5C"), hex("#3A3F73"))
    val skyNightStops = floatArrayOf(0f, 0.5f, 1f)
    val glowDay = hex("#E6FFF4E8")
    val glowNight = hex("#59FF8A5C")
    // Text on the night sky stays light in either theme.
    val moon = hex("#F4EFE7")

    const val SYSTEM = "system"
    const val LIGHT = "light"
    const val DARK = "dark"
    private const val LOOK = "look"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("mitten", Context.MODE_PRIVATE)

    fun mode(ctx: Context): String = prefs(ctx).getString(LOOK, SYSTEM).takeIf { it == LIGHT || it == DARK } ?: SYSTEM

    fun setMode(ctx: Context, m: String) = prefs(ctx).edit().putString(LOOK, m).apply()

    // The equivalent of AppCompatDelegate's night mode for plain activities: call from attachBaseContext, so -night resources follow `look` too.
    fun override(base: Context): Configuration? {
        val night = when (mode(base)) {
            LIGHT -> Configuration.UI_MODE_NIGHT_NO
            DARK -> Configuration.UI_MODE_NIGHT_YES
            else -> return null
        }
        return Configuration().apply { uiMode = (base.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or night }
    }

    fun isDark(c: Configuration) = c.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

    fun use(ctx: Context) {
        dark = isDark(ctx.resources.configuration)
    }

    // What `look` asks for right now; the application's configuration follows the system, the activity's own may be stale.
    fun wanted(ctx: Context) = when (mode(ctx)) {
        LIGHT -> false
        DARK -> true
        else -> isDark(ctx.applicationContext.resources.configuration)
    }

    // An activity that lived through a change of `look` (the sheet sits in its own task) must rebuild; otherwise the one in front sets the tokens.
    fun stale(a: android.app.Activity): Boolean {
        if (wanted(a) != isDark(a.resources.configuration)) return true
        use(a)
        return false
    }

    fun night(hour: Int = java.time.LocalTime.now().hour) = dark || hour >= 20 || hour < 5

    enum class Type(val size: Float, val line: Float, val weight: Int, val spacing: Float) {
        DISPLAY(44f, 44f, 800, -0.03f),
        PAGE(32f, 36f, 800, -0.02f),
        QUOTE(28f, 33f, 800, -0.02f),
        VOICE(24f, 28f, 700, -0.01f),
        HEAD(19f, 26f, 700, -0.005f),
        QUESTION(18f, 25f, 600, 0f),
        LEAD(17f, 25f, 500, 0f),
        LABEL(16f, 21f, 600, 0f),
        BODY(15f, 22f, 400, 0f),
        SMALL(14f, 20f, 500, 0f),
        CAPTION(13f, 18f, 500, 0f),
        MICRO(12f, 16f, 600, 0f),
    }

    private val faces = HashMap<Int, Typeface>()

    fun font(ctx: Context, weight: Int): Typeface = synchronized(faces) {
        faces.getOrPut(weight) {
            runCatching {
                Typeface.Builder(ctx.assets, "fonts/figtree.ttf").setFontVariationSettings("'wght' $weight").setWeight(weight).build()
            }.getOrNull() ?: if (weight >= 600) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        }
    }

    fun type(v: TextView, t: Type, weight: Int = t.weight, color: Int? = null) {
        v.typeface = font(v.context, weight)
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, t.size)
        v.letterSpacing = t.spacing
        val line = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, t.line, v.resources.displayMetrics).toInt()
        if (Build.VERSION.SDK_INT >= 28) v.lineHeight = line else v.setLineSpacing((line - v.paint.getFontMetricsInt(null)).toFloat(), 1f)
        color?.let(v::setTextColor)
    }

    const val QUICK = 120L
    const val MOVE = 220L
    const val ENTER = 320L
    const val EXIT = 180L
    const val POP = 380L

    fun quick() = DecelerateInterpolator()
    fun move() = PathInterpolator(0.2f, 0f, 0f, 1f)
    fun enter() = PathInterpolator(0.05f, 0.7f, 0.1f, 1f)
    fun exit() = PathInterpolator(0.3f, 0f, 0.8f, 0.15f)
    fun pop() = OvershootInterpolator(1.6f)

    fun dp(ctx: Context, v: Float): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, ctx.resources.displayMetrics).toInt()

    fun pill(color: Int, radius: Float, stroke: Int = 0, strokeColor: Int = 0) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radius
        if (stroke > 0) setStroke(stroke, strokeColor)
    }

    fun sheet(ctx: Context) = GradientDrawable().apply {
        setColor(paper)
        val r = dp(ctx, 28f).toFloat()
        cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
    }
}
