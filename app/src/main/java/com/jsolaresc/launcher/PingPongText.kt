package com.jsolaresc.launcher

import android.content.Context
import android.os.SystemClock
import android.util.AttributeSet
import android.widget.TextView

/**
 * Texto de un renglón que, si no entra, se desplaza de ida y vuelta (con pausas en cada punta)
 * para que se pueda leer entero.
 *
 * Antes no se movía en el estéreo por dos motivos: la tarjeta vuelve a poner el mismo texto cada
 * segundo y eso lo reiniciaba al principio, y la animación de Android no corre si el equipo tiene las
 * animaciones desactivadas. Ahora solo reinicia si el texto cambia y avanza con su propio reloj.
 */
class PingPongText @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : TextView(ctx, attrs) {

    private var shown: String? = null
    private var overflow = 0
    private var startedAt = 0L
    private var move = 0L
    private val pause = 1500L

    private val step = object : Runnable {
        override fun run() {
            if (overflow <= 0 || !isAttachedToWindow) return
            val total = pause + move + pause + move
            val t = (SystemClock.uptimeMillis() - startedAt) % total
            val x = when {
                t < pause -> 0f
                t < pause + move -> (t - pause).toFloat() / move
                t < pause * 2 + move -> 1f
                else -> 1f - (t - pause * 2 - move).toFloat() / move
            }
            scrollTo((x * overflow).toInt(), 0)
            postDelayed(this, 33)
        }
    }

    init {
        isSingleLine = true
        setHorizontallyScrolling(true)
        ellipsize = null
    }

    override fun onTextChanged(text: CharSequence?, start: Int, lengthBefore: Int, lengthAfter: Int) {
        super.onTextChanged(text, start, lengthBefore, lengthAfter)
        val now = text?.toString()
        if (now == shown) return // el mismo texto otra vez: sigue donde iba
        shown = now
        post { restart() }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        post { restart() }
    }

    private fun restart() {
        removeCallbacks(step)
        scrollTo(0, 0)
        val visible = width - paddingLeft - paddingRight
        if (visible <= 0) return
        overflow = (paint.measureText(text.toString()) - visible).toInt()
        if (overflow <= 0) return
        // ~30 dp por segundo, con 1,5 s de pausa en cada punta.
        move = (overflow * 1000L / (30 * resources.displayMetrics.density)).toLong().coerceAtLeast(800)
        startedAt = SystemClock.uptimeMillis()
        post(step)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        post { restart() }
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(step)
        super.onDetachedFromWindow()
    }
}
