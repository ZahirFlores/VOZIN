package com.equipo4.guantetraductor

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs

/**
 * Burbuja cuadrada flotante sobre otras apps.
 * Se arrastra con el dedo, al tocarla abre la app y la ✕ la oculta hasta el siguiente mensaje.
 * Necesita el permiso "Mostrar sobre otras apps".
 */
class OverlayBubble(private val ctx: Context) {
    private val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var root: FrameLayout? = null
    private var labelView: TextView? = null
    private var textView: TextView? = null

    var onTap: (() -> Unit)? = null
    var onClose: (() -> Unit)? = null

    // La posición se recuerda mientras el servicio esté vivo
    private var posX = -1
    private var posY = -1

    private fun dp(v: Float): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, ctx.resources.displayMetrics).toInt()

    @SuppressLint("ClickableViewAccessibility")
    fun show() {
        if (root != null) return

        val size = dp(160f * GloveSettings.bubbleScale.value)

        val frame = FrameLayout(ctx)
        frame.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(22f).toFloat()
            setColor(0xF2123A8F.toInt())
            setStroke(dp(2f), 0x66FFFFFF)
        }
        frame.elevation = dp(8f).toFloat()

        val column = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12f), dp(10f), dp(12f), dp(12f))
        }

        val label = TextView(ctx).apply {
            setTextColor(0xFFBFD3FF.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, 0, dp(28f), 0)
        }

        val text = TextView(ctx).apply {
            setTextColor(0xFFFFFFFF.toInt())
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER_VERTICAL
            setAutoSizeTextTypeUniformWithConfiguration(12, 30, 1, TypedValue.COMPLEX_UNIT_SP)
        }

        column.addView(
            label,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        column.addView(
            text,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        )
        frame.addView(
            column,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )

        val close = TextView(ctx).apply {
            this.text = "✕"
            setTextColor(0xFFFFFFFF.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            gravity = Gravity.CENTER
            contentDescription = "Ocultar burbuja"
            setOnClickListener { onClose?.invoke() }
        }
        frame.addView(close, FrameLayout.LayoutParams(dp(36f), dp(36f), Gravity.TOP or Gravity.END))

        val lp = WindowManager.LayoutParams(
            size,
            size,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.TOP or Gravity.START
        lp.x = if (posX >= 0) posX else dp(16f)
        lp.y = if (posY >= 0) posY else dp(140f)

        // Arrastrar y tocar
        val slop = ViewConfiguration.get(ctx).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var moved = false
        frame.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX
                    downY = e.rawY
                    startX = lp.x
                    startY = lp.y
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (abs(dx) > slop || abs(dy) > slop) moved = true
                    if (moved) {
                        lp.x = startX + dx.toInt()
                        lp.y = startY + dy.toInt()
                        posX = lp.x
                        posY = lp.y
                        try { wm.updateViewLayout(frame, lp) } catch (ex: Exception) { }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) onTap?.invoke()
                    true
                }
                else -> false
            }
        }

        try {
            wm.addView(frame, lp)
            root = frame
            labelView = label
            textView = text
        } catch (ex: Exception) {
            // sin permiso de "Mostrar sobre otras apps"
            root = null
        }
    }

    fun update(label: String, text: String) {
        labelView?.text = label
        textView?.text = text
    }

    fun hide() {
        val r = root ?: return
        try { wm.removeView(r) } catch (ex: Exception) { }
        root = null
        labelView = null
        textView = null
    }
}
