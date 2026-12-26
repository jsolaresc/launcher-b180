package com.jsolaresc.celular

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Typeface
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Pantalla secundaria: título fino, contenido que se desliza y se rehace cuando cambia algo. */
abstract class Page : Activity() {
    protected lateinit var body: LinearLayout
    protected lateinit var store: Store
    private val refresh: () -> Unit = { render() }

    protected fun px(v: Int) = (v * resources.displayMetrics.density).toInt()

    protected fun setup(title: String) {
        store = Store(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(getColor(R.color.ground))
            setPadding(px(20), px(28), px(20), px(8))
        }
        root.addView(TextView(this).apply {
            text = title
            textSize = 30f
            letterSpacing = 0.08f
            typeface = Typeface.create("sans-serif-thin", Typeface.NORMAL)
            setTextColor(getColor(R.color.chrome))
        })
        body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(ScrollView(this).apply { addView(body); isVerticalScrollBarEnabled = false }, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = px(8) })
        setContentView(root)
    }

    /** Rehace [body]. */
    protected abstract fun render()

    override fun onResume() {
        super.onResume()
        Link.listeners.add(refresh)
        render()
    }

    override fun onPause() {
        Link.listeners.remove(refresh)
        super.onPause()
    }

    protected fun note(s: String) = TextView(this).apply {
        text = s
        textSize = 13f
        setTextColor(getColor(R.color.muted))
        setPadding(0, px(6), 0, px(6))
    }.also { body.addView(it) }

    protected fun button(s: String, primary: Boolean = false, action: () -> Unit) = TextView(this).apply {
        text = s
        textSize = 12f
        letterSpacing = 0.12f
        isAllCaps = true
        gravity = Gravity.CENTER
        setTextColor(if (primary) 0xFF000000.toInt() else getColor(R.color.text))
        setBackgroundResource(if (primary) R.drawable.bg_btn_primary else R.drawable.bg_btn)
        setOnClickListener { action() }
    }.also { body.addView(it, LinearLayout.LayoutParams(-1, px(48)).apply { topMargin = px(12) }) }

    /** Renglón: título, detalle abajo y algo corto a la derecha. */
    protected fun row(title: String, detail: String? = null, end: String? = null, endColor: Int = R.color.chrome, onClick: (() -> Unit)? = null): LinearLayout {
        val r = Ui.row(this, title, detail, end, endColor, onClick)
        body.addView(r)
        body.addView(View(this).apply { setBackgroundColor(getColor(R.color.line)) }, LinearLayout.LayoutParams(-1, 1))
        return r
    }
}

object Ui {
    fun row(ctx: Context, title: String, detail: String?, end: String?, endColor: Int, onClick: (() -> Unit)?): LinearLayout {
        fun px(v: Int) = (v * ctx.resources.displayMetrics.density).toInt()
        val r = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = px(52)
            setPadding(0, px(9), 0, px(9))
            if (onClick != null) setOnClickListener { onClick() }
        }
        val texts = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(TextView(ctx).apply { text = title; textSize = 16f; setTextColor(ctx.getColor(R.color.text)) })
        if (!detail.isNullOrBlank()) texts.addView(TextView(ctx).apply { text = detail; textSize = 12f; setTextColor(ctx.getColor(R.color.muted)) })
        r.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
        if (end != null) r.addView(TextView(ctx).apply {
            text = end
            textSize = 13f
            setTextColor(ctx.getColor(endColor))
            setPadding(px(12), 0, 0, 0)
        })
        return r
    }

    fun dialog(ctx: Context): AlertDialog.Builder = AlertDialog.Builder(ctx, android.R.style.Theme_Material_Dialog_Alert)

    fun askText(ctx: Context, title: String, value: String, hint: String, onOk: (String) -> Unit) {
        val pad = (20 * ctx.resources.displayMetrics.density).toInt()
        val d = dialog(ctx)
        val input = EditText(d.context).apply {
            setText(value)
            setSelection(value.length)
            this.hint = hint
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            maxLines = 3
        }
        d.setTitle(title)
            .setView(FrameLayout(d.context).apply { setPadding(pad, pad / 2, pad, 0); addView(input) })
            .setPositiveButton("Listo") { _, _ -> onOk(input.text.toString().trim()) }
            .setNegativeButton("Cancelar", null)
            .show().window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
    }
}
