package com.askmitten.app

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout

// Slide to say yes. A tap can't do it: the touch has to start on Mitten and carry him nearly to the end.
// The ink one, for clearing things for good, carries a paper knob with the action's icon instead of Mitten.
class Slide(ctx: Context, private val ink: Boolean = false, icon: Int = R.drawable.ic_trash) : FrameLayout(ctx) {
    var onYes: (() -> Unit)? = null

    private val fg = if (ink) Look.paper else Look.ink
    private val fill = View(ctx).apply { background = ctx.box(Look.cheek, Radius.pill(TRACK)) }
    private val words = ctx.text(Type.text16, "", fg, Weight.strong)
    private val label = ctx.row {
        gravity = Gravity.CENTER
        addView(words)
        addView(ctx.glyph(R.drawable.ic_chev, fg).apply { alpha = 0.35f }, lp(ctx.dp(Size.iconSmall), ctx.dp(Size.iconSmall)) { marginStart = ctx.dp(Space.s4) })
        addView(ctx.glyph(R.drawable.ic_chev, fg).apply { alpha = 0.35f }, lp(ctx.dp(Size.iconSmall), ctx.dp(Size.iconSmall)) { marginStart = -ctx.dp(Space.s8) })
    }
    private val pebble = if (ink) null else PebbleView(ctx).apply { entrances = false }
    private val thumb: View = pebble ?: FrameLayout(ctx).apply {
        background = ctx.box(Look.paper, Radius.pill(KNOB))
        addView(ctx.glyph(icon, Look.ink), LayoutParams(ctx.dp(Size.icon), ctx.dp(Size.icon), Gravity.CENTER))
    }

    // Locked while the question above still has unread lines: the thumb stays dim and no drag or TalkBack yes gets through.
    var locked = false
        set(v) {
            if (field == v) return
            field = v
            if (v && dragging) release(false)
            wake()
            disarm.run()
        }

    private var armedAt = 0L
    private var fired = false
    private var dragging = false
    private var downX = 0f
    private var lastX = 0f
    private var pointer = -1
    // Armed by a first TalkBack yes; what the slide shows and says always matches this.
    private var asked = false
    private var text = ""
    private val fire = Runnable { if (fired) onYes?.invoke() }
    private val disarm: Runnable = Runnable {
        removeCallbacks(disarmLater)
        asked = false
        words.text = text
        contentDescription = if (locked) "$text. scroll to read the whole question first." else text
    }
    private val disarmLater: Runnable = Runnable { if (!fired) disarm.run() }

    init {
        background = ctx.box(if (ink) Look.ink else Look.well, Radius.pill(TRACK))
        clipChildren = false
        clipToPadding = false
        filterTouchesWhenObscured = true
        isFocusable = true
        ring(Radius.pill(TRACK))
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        if (!ink) addView(fill, LayoutParams(0, MATCH_PARENT))
        // Mitten fills the track's height; the ink knob sits inside it with an even margin.
        val gap = (TRACK - KNOB) / 2f
        addView(label, LayoutParams(MATCH_PARENT, MATCH_PARENT).apply { leftMargin = ctx.dp(if (ink) gap + KNOB else Space.s48) })
        if (ink) addView(thumb, LayoutParams(ctx.dp(KNOB), ctx.dp(KNOB), Gravity.START or Gravity.CENTER_VERTICAL).apply { leftMargin = ctx.dp(gap) })
        else addView(thumb, LayoutParams(ctx.dp(TRACK), ctx.dp(TRACK), Gravity.START or Gravity.CENTER_VERTICAL))
    }

    private val span get() = (width - context.dp(TRACK)).coerceAtLeast(1).toFloat()

    fun arm(label: String) {
        text = label
        removeCallbacks(fire)
        disarm.run()
        fired = false
        dragging = false
        settle?.cancel()
        armedAt = SystemClock.uptimeMillis()
        move(0f)
        thumb.alpha = 0.4f
        wake()
    }

    // The 700 ms guard, made visible: the thumb wakes up only once the sheet has settled and the question is read.
    private fun wake() {
        thumb.animate().cancel()
        if (locked) {
            thumb.alpha = 0.4f
            return
        }
        val left = (700 - (SystemClock.uptimeMillis() - armedAt)).coerceAtLeast(0L)
        thumb.animate().alpha(1f).setStartDelay(left).setDuration(Motion.fast).setInterpolator(Motion.ease()).start()
    }

    // The running snap or spring-back; a new touch or a new question stops it so it can't move the thumb under them.
    private var settle: android.animation.ValueAnimator? = null

    private fun ready() = !fired && !locked && SystemClock.uptimeMillis() - armedAt >= 700

    private fun move(x: Float) {
        thumb.translationX = x
        val p = x / span
        if (!ink) {
            fill.layoutParams = (fill.layoutParams as LayoutParams).apply { width = (x + context.dp(TRACK)).toInt().takeIf { x > 0f } ?: 0 }
            fill.requestLayout()
        }
        label.alpha = (1f - p * 2f).coerceIn(0f, 1f)
        pebble?.mood = if (p >= 0.85f) PebbleView.Mood.HAPPY else PebbleView.Mood.IDLE
    }

    // Deliberately not a click: only a drag that starts on the thumb says yes.
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (Build.VERSION.SDK_INT >= 29 && e.flags and MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED != 0) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val left = thumb.left + thumb.translationX
                if (!ready() || e.x < left || e.x > left + thumb.width) return false
                settle?.cancel()
                dragging = true
                pointer = e.getPointerId(0)
                lastX = e.x
                downX = e.x - thumb.translationX
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            // A second finger, or the tracked one lifting while another stays, ends the drag without a yes.
            MotionEvent.ACTION_POINTER_DOWN -> if (dragging) release(false)
            MotionEvent.ACTION_POINTER_UP -> if (dragging && e.getPointerId(e.actionIndex) == pointer) release(false)
            MotionEvent.ACTION_MOVE -> if (dragging) drag(e)
            MotionEvent.ACTION_UP -> if (dragging) { drag(e); if (dragging) release(thumb.translationX / span >= 0.9f) }
            MotionEvent.ACTION_CANCEL -> if (dragging) release(false)
        }
        return dragging
    }

    private fun drag(e: MotionEvent) {
        val i = e.findPointerIndex(pointer)
        if (i < 0) return release(false)
        lastX = e.getX(i)
        move((lastX - downX).coerceIn(0f, span))
    }

    private fun release(yes: Boolean) {
        dragging = false
        pointer = -1
        if (yes) {
            fired = true
            animateTo(span, Motion.fast, Motion.ease())
            performHapticFeedback(if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.LONG_PRESS)
            postDelayed(fire, 150)
        } else {
            animateTo(0f, Motion.spring, Motion.spring())
        }
    }

    private fun animateTo(to: Float, ms: Long, how: android.animation.TimeInterpolator) {
        settle?.cancel()
        settle = android.animation.ValueAnimator.ofFloat(thumb.translationX, to).apply {
            duration = ms
            interpolator = how
            addUpdateListener { move(it.animatedValue as Float) }
            start()
        }
    }

    // What a double-tap does, read after the label: "slide to forget all 9" becomes "forget all 9".
    private val yesWord get() = if (ink) text.removePrefix("slide to ") else "say yes"

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.isClickable = true
        info.addAction(AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, yesWord))
        info.addAction(AccessibilityNodeInfo.AccessibilityAction(R.id.say_yes, yesWord))
    }

    // TalkBack can't drag, so its double-tap (or the "say yes" action) takes two deliberate steps instead: once to arm,
    // once more within five seconds.
    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
        if (action != R.id.say_yes && action != AccessibilityNodeInfo.ACTION_CLICK) return super.performAccessibilityAction(action, arguments)
        if (locked) announceForAccessibility("scroll to read the whole question first")
        if (!ready()) return false
        if (!asked) {
            asked = true
            words.text = "double-tap again to go ahead"
            contentDescription = words.text
            announceForAccessibility(words.text)
            postDelayed(disarmLater, 5000)
            return true
        }
        removeCallbacks(disarmLater)
        fired = true
        move(span)
        post(fire)
        return true
    }

    override fun onDetachedFromWindow() {
        disarm.run()
        super.onDetachedFromWindow()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(context.dp(TRACK), MeasureSpec.EXACTLY))

    private companion object {
        const val TRACK = Space.s64
        const val KNOB = Space.s48
    }
}
