package com.khumam.gbaduo.settings

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import com.khumam.gbaduo.library.ui.Pixel

/**
 * A colour palette to pick the stick colour from: hue left to right, full colour at the top fading to grey at the
 * bottom. Tap or drag to pick; with the controller, the D-pad moves the cursor (▲ at the top edge and ▼ at the bottom
 * edge leave the palette, as any other row). [onPick] gets 0xRRGGBB every time the cursor moves.
 */
class ColorPaletteView(context: Context) : View(context) {

    var onPick: ((Int) -> Unit)? = null

    private var fx = 0.33f      // 0..1: hue
    private var fy = 0f         // 0..1: 0 full colour, 1 grey
    private var palette: Bitmap? = null
    private val dp = context.resources.displayMetrics.density
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val inner = Rect()

    init {
        isFocusable = true
        isClickable = true
    }

    /** The colour at the cursor, 0xRRGGBB. */
    val color: Int get() = colorAt(fx, fy)

    /** Puts the cursor on the palette's closest match to [rgb]. */
    fun select(rgb: Int) {
        val hsv = FloatArray(3)
        Color.colorToHSV(0xFF000000.toInt() or rgb, hsv)
        fx = (hsv[0] / 360f).coerceIn(0f, 1f)
        fy = (1f - hsv[1]).coerceIn(0f, 1f)
        invalidate()
    }

    private fun colorAt(x: Float, y: Float): Int {
        val hsv = floatArrayOf(x * 360f, 1f - y, 1f - 0.45f * y)
        return Color.HSVToColor(hsv) and 0xFFFFFF
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(w, (170 * dp).toInt())
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val border = (3 * dp).toInt()
        inner.set(border, border, w - border, h - border)
        // Built small and drawn scaled: the palette is a smooth gradient, so 1 px per 2 dp is plenty.
        val bw = (inner.width() / 2).coerceAtLeast(2)
        val bh = (inner.height() / 2).coerceAtLeast(2)
        val pixels = IntArray(bw * bh)
        for (y in 0 until bh) for (x in 0 until bw) {
            pixels[y * bw + x] = 0xFF000000.toInt() or colorAt(x / (bw - 1f), y / (bh - 1f))
        }
        palette = Bitmap.createBitmap(pixels, bw, bh, Bitmap.Config.ARGB_8888)
    }

    override fun onDraw(canvas: Canvas) {
        palette?.let { canvas.drawBitmap(it, null, inner, paint) }
        // the frame: ink, yellow while focused (the app's focus colour)
        stroke.strokeWidth = (if (isFocused) 5 else 3) * dp
        stroke.color = if (isFocused) Pixel.YELLOW else Pixel.INK
        val half = stroke.strokeWidth / 2
        canvas.drawRect(half, half, width - half, height - half, stroke)
        // the cursor: a square with an ink and a white ring
        val cx = inner.left + fx * inner.width()
        val cy = inner.top + fy * inner.height()
        val r = 9 * dp
        stroke.strokeWidth = 4 * dp
        stroke.color = Pixel.INK
        canvas.drawRect(RectF(cx - r, cy - r, cx + r, cy + r), stroke)
        stroke.strokeWidth = 2 * dp
        stroke.color = Color.WHITE
        canvas.drawRect(RectF(cx - r + 3 * dp, cy - r + 3 * dp, cx + r - 3 * dp, cy + r - 3 * dp), stroke)
    }

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        invalidate()
    }

    private fun moveTo(x: Float, y: Float) {
        fx = x.coerceIn(0f, 1f)
        fy = y.coerceIn(0f, 1f)
        invalidate()
        onPick?.invoke(color)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)   // dragging here doesn't scroll the page
                moveTo((event.x - inner.left) / inner.width(), (event.y - inner.top) / inner.height())
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> parent?.requestDisallowInterceptTouchEvent(false)
        }
        return true
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val step = if (event.repeatCount > 4) 0.06f else 1f / 40f
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> moveTo(fx - step, fy)
            KeyEvent.KEYCODE_DPAD_RIGHT -> moveTo(fx + step, fy)
            KeyEvent.KEYCODE_DPAD_UP -> if (fy <= 0f) return false else moveTo(fx, fy - step)
            KeyEvent.KEYCODE_DPAD_DOWN -> if (fy >= 1f) return false else moveTo(fx, fy + step)
            else -> return super.onKeyDown(keyCode, event)
        }
        return true
    }
}
