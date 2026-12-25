package atom.overlay.window

import android.app.Dialog
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.MotionEvent
import android.view.Window
import android.view.WindowManager.LayoutParams
import androidx.compose.runtime.Composable
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import java.util.function.Consumer

/**
 * An overlay window shaped like a card, with real frosted glass: what is behind it is blurred inside its rounded
 * outline (Android 12+ background blur, when the compositor offers it) under a translucent tint. Hosted in a
 * [Dialog] because only a Window can blur its own background; it carries the same lifecycle as [OverlayWindow].
 * Single use: create, [show], [remove]. Main thread only.
 */
internal class CardWindow(
    context: Context,
    title: String,
    private val onBack: () -> Unit,
    private val onOutsideTouch: () -> Unit,
    content: @Composable () -> Unit,
) {
    private val owner = WindowOwner()
    val view: RootLayout = owner.root(context, null, content)
    private val dialog = object : Dialog(context, android.R.style.Theme_DeviceDefault_Dialog_NoActionBar) {
        @Deprecated("Deprecated in Java")
        override fun onBackPressed() = this@CardWindow.onBack()

        // A touch outside the card: ACTION_OUTSIDE while it watches outside touches, or a touch-down beyond its bounds
        // while it is touch-modal (it then gets every touch on the screen).
        override fun onTouchEvent(event: MotionEvent): Boolean {
            val decor = window?.decorView
            val outside = event.actionMasked == MotionEvent.ACTION_OUTSIDE ||
                (event.actionMasked == MotionEvent.ACTION_DOWN && decor != null &&
                    (event.x < 0f || event.y < 0f || event.x > decor.width || event.y > decor.height))
            if (outside) {
                this@CardWindow.onOutsideTouch()
                return true
            }
            return super.onTouchEvent(event)
        }
    }
    private val window: Window = checkNotNull(dialog.window)
    private var blurListener: Consumer<Boolean>? = null

    var attached = false
        private set

    /** Called with the compositor's current answer whenever cross-window blur turns on or off. */
    var onBlurChanged: ((Boolean) -> Unit)? = null

    /**
     * Called with the keyboard's height from the bottom of the screen in px whenever it changes while the card shows,
     * 0 once it is gone. The card itself moves above it (see [setLift]); the host uses it to cap the card's height.
     */
    var onKeyboard: ((Int) -> Unit)? = null

    /** The gap below the card with no keyboard, from [place]. */
    private var baseY = 0

    /** How far above the bottom edge the card must sit to clear the keyboard (0: no keyboard). */
    private var lift = 0

    /** The keyboard height last measured from the insets, kept while it stays open (the card then no longer overlaps it). */
    private var keyboardPx = 0

    init {
        dialog.setCancelable(false)
        dialog.setCanceledOnTouchOutside(false)
        dialog.setContentView(view)
        // Compose finds its lifecycle from the window's root view, which is the dialog's decor here.
        window.decorView.setViewTreeLifecycleOwner(owner)
        window.decorView.setViewTreeSavedStateRegistryOwner(owner)
        window.setType(LayoutParams.TYPE_APPLICATION_OVERLAY)
        window.clearFlags(LayoutParams.FLAG_DIM_BEHIND)
        window.addFlags(LayoutParams.FLAG_HARDWARE_ACCELERATED or LayoutParams.FLAG_LAYOUT_IN_SCREEN)
        window.setWindowAnimations(android.R.style.Animation_Toast)
        window.decorView.setPadding(0, 0, 0, 0)
        window.setGravity(Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
        // The window's own title (a dialog's setTitle only names it for accessibility): window dumps and the
        // end-to-end checks find the card by it.
        window.attributes = window.attributes.also { it.title = title }
        // The insets come to the card itself, not as padding: a floating overlay card is not resized or moved for the
        // keyboard by the system, which left the typing field under it. The card moves itself above the keyboard.
        WindowCompat.setDecorFitsSystemWindows(window, false)
        ViewCompat.setOnApplyWindowInsetsListener(window.decorView) { v, insets -> onInsets(v, insets); insets }
    }

    private fun onInsets(v: android.view.View, insets: WindowInsetsCompat) {
        val open = insets.isVisible(WindowInsetsCompat.Type.ime())
        val overlap = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
        val measured = when {
            !open -> 0
            // The keyboard covers the card's lowest [overlap] px: its top edge is that far above the card's bottom.
            overlap > 0 -> {
                val at = IntArray(2)
                v.getLocationOnScreen(at)
                val screen = v.context.getSystemService(android.view.WindowManager::class.java).currentWindowMetrics.bounds.height()
                val cardBottom = at[1] + v.height
                (screen - (cardBottom - overlap)).coerceAtLeast(overlap)
            }
            // Open but no longer over the card (it already moved up): keep the last height.
            else -> keyboardPx
        }
        setKeyboard(measured)
    }

    /**
     * The keyboard's height from the bottom of the screen in px, 0 when it is closed. Also fed by the host from the
     * accessibility service's window list, for phones that do not send the card the keyboard's insets.
     */
    fun setKeyboard(px: Int) {
        if (px == keyboardPx) return
        keyboardPx = px
        val d = view.resources.displayMetrics.density
        setLift(if (px > 0) px + (10 * d).toInt() else 0)
        onKeyboard?.invoke(px)
    }

    /** Keeps the card at least [px] above the bottom edge (0: back to where [place] put it). */
    private fun setLift(px: Int) {
        lift = px
        val p = window.attributes
        val y = maxOf(baseY, lift)
        if (p.y == y) return
        p.y = y
        window.attributes = p
    }

    /** Size and place the card: [widthPx] wide, its own height, [bottomPx] above the bottom edge. */
    fun place(widthPx: Int, bottomPx: Int) {
        val p = window.attributes
        p.width = widthPx
        p.height = LayoutParams.WRAP_CONTENT
        p.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        baseY = bottomPx
        p.y = maxOf(bottomPx, lift)
        window.attributes = p
    }

    /**
     * Modal (listening, the answer): focusable, so Back reaches it, but not for the keyboard; touch-modal, so a tap
     * anywhere else closes it. Typing: the same, and the keyboard. Inline (while a run works): never focused, and every
     * touch outside goes to the app (it only closes the card).
     */
    fun setInput(modal: Boolean, typing: Boolean) {
        val flags = when {
            typing -> 0
            modal -> LayoutParams.FLAG_ALT_FOCUSABLE_IM
            else -> LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_NOT_TOUCH_MODAL or LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
        }
        val mask = LayoutParams.FLAG_NOT_TOUCH_MODAL or LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
            LayoutParams.FLAG_NOT_TOUCHABLE or LayoutParams.FLAG_ALT_FOCUSABLE_IM
        window.setFlags(flags, mask)
        @Suppress("DEPRECATION")
        window.setSoftInputMode(
            when {
                typing -> LayoutParams.SOFT_INPUT_ADJUST_RESIZE or LayoutParams.SOFT_INPUT_STATE_VISIBLE
                else -> LayoutParams.SOFT_INPUT_ADJUST_NOTHING or LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
            },
        )
    }

    /** The card's height in px, set from its content's own height (a dialog window does not follow it by itself). */
    fun setHeight(px: Int) {
        val p = window.attributes
        if (p.height == px) return
        p.height = px
        window.attributes = p
    }

    /** While it fades out: touches go to what is below. */
    fun setTouchable(touchable: Boolean) {
        if (touchable) window.clearFlags(LayoutParams.FLAG_NOT_TOUCHABLE) else window.addFlags(LayoutParams.FLAG_NOT_TOUCHABLE)
    }

    /**
     * The glass: a rounded [tint] (ARGB) and, when [blurPx] > 0 and the compositor allows it, the blurred view of what
     * is behind inside the same rounded outline.
     */
    fun setGlass(tint: Int, cornerPx: Float, blurPx: Int) {
        window.setBackgroundDrawable(GradientDrawable().apply {
            cornerRadius = cornerPx
            setColor(tint)
        })
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) window.setBackgroundBlurRadius(blurPx)
    }

    /** True when the compositor can blur across windows now (off on some devices, with battery saver, in multi-window). */
    fun blurEnabled(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && window.windowManager.isCrossWindowBlurEnabled

    fun show(): Boolean {
        if (attached) return true
        return try {
            dialog.show()
            attached = true
            owner.resume()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val listener = Consumer<Boolean> { enabled -> onBlurChanged?.invoke(enabled) }
                window.windowManager.addCrossWindowBlurEnabledListener(listener)
                blurListener = listener
            }
            true
        } catch (e: RuntimeException) { // BadTokenException, SecurityException
            owner.destroy()
            false
        }
    }

    fun remove() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            blurListener?.let { runCatching { window.windowManager.removeCrossWindowBlurEnabledListener(it) } }
        }
        blurListener = null
        owner.destroy()
        if (attached) runCatching { dialog.dismiss() }
        attached = false
    }
}
