package com.jsolaresc.launcher

import android.content.Context
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Letra en el modo grande. Con tiempos: el renglón que suena va en blanco y la letra
 * se desliza sola para tenerlo a la vista ("sing along"). Sin tiempos: se lee con scroll.
 */
class LyricsView @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : ScrollView(ctx, attrs) {

    private val column = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
    }
    private var song: Lyrics.Song? = null
    private var current = -2
    private val d = resources.displayMetrics.density
    private val bright = ctx.getColor(R.color.text)
    private val dim = (ctx.getColor(R.color.muted) and 0x00FFFFFF) or 0x99000000.toInt()
    private val past = (ctx.getColor(R.color.muted) and 0x00FFFFFF) or 0x66000000.toInt()

    /** Tocar un renglón con tiempo: ir a ese momento de la canción. */
    var onSeek: ((Long) -> Unit)? = null

    init {
        isVerticalScrollBarEnabled = false
        isFillViewport = true
        addView(column, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    fun setMessage(text: String) {
        song = null
        current = -2
        column.removeAllViews()
        column.addView(line(text, muted = true), LinearLayout.LayoutParams(-1, -2))
        scrollTo(0, 0)
    }

    fun setSong(s: Lyrics.Song) {
        if (s === song) return
        song = s
        current = -2
        column.removeAllViews()
        // Espacio arriba y abajo para que el primer y el último renglón puedan quedar centrados.
        column.addView(TextView(context), LinearLayout.LayoutParams(-1, (60 * d).toInt()))
        for (l in s.lines) {
            val tv = line(l.text.ifEmpty { "♪" }, muted = s.synced)
            if (s.synced && l.time >= 0) tv.setOnClickListener { onSeek?.invoke(l.time) }
            column.addView(tv, LinearLayout.LayoutParams(-1, -2))
        }
        column.addView(TextView(context), LinearLayout.LayoutParams(-1, (120 * d).toInt()))
        scrollTo(0, 0)
    }

    private fun line(text: String, muted: Boolean) = TextView(context).apply {
        this.text = text
        textSize = 20f
        setTextColor(if (muted) dim else bright)
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.START
        setPadding(0, (5 * d).toInt(), 0, (5 * d).toInt())
    }

    /** Posición de la canción (ms): resalta el renglón y desliza la letra. */
    fun setPosition(ms: Long) {
        val s = song ?: return
        if (!s.synced) return
        var idx = -1
        for (i in s.lines.indices) {
            if (s.lines[i].time <= ms + 250) idx = i else break
        }
        if (idx == current) return
        current = idx
        for (i in s.lines.indices) {
            val tv = column.getChildAt(i + 1) as? TextView ?: continue
            tv.setTextColor(
                when {
                    i == idx -> bright
                    i < idx -> past
                    else -> dim
                }
            )
            tv.scaleX = if (i == idx) 1.04f else 1f
            tv.scaleY = tv.scaleX
            tv.pivotX = 0f
        }
        val target = column.getChildAt(idx + 1) ?: return
        val y = (target.top - height / 3).coerceAtLeast(0)
        smoothScrollTo(0, y)
    }
}
