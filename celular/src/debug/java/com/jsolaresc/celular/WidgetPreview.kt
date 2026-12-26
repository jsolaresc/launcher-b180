package com.jsolaresc.celular

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.widget.FrameLayout

/** Solo en la versión de prueba: el widget dibujado como en la pantalla de inicio, para las capturas. */
class WidgetPreview : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val d = resources.displayMetrics.density
        val root = FrameLayout(this).apply { setBackgroundColor(Color.rgb(70, 80, 95)) }
        root.addView(CarWidget.views(this).apply(this, root), FrameLayout.LayoutParams((360 * d).toInt(), FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        setContentView(root)
    }
}
