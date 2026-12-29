package com.ts.MainUI

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.TextView

/**
 * Mismos nombres, medidas y comportamiento que BtCallMsgbox del estéreo: mientras hay llamada
 * se vuelve a mostrar todo el tiempo, salvo que se lo haya achicado tocando el nombre.
 */
class Cartel : Activity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val app = applicationContext
        val wm = app.getSystemService(WindowManager::class.java)
        val v = View.inflate(app, R.layout.cartel, null)
        val p = WindowManager.LayoutParams(660, 228, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, 1)
        p.gravity = Gravity.TOP or Gravity.START
        p.x = 179; p.y = 45
        wm.addView(v, p)
        var hidden = false
        val big = v.findViewById<View>(R.id.bt_call_lv)
        val rest = v.findViewById<View>(R.id.bt_rv)
        val small = v.findViewById<View>(R.id.bt_rv2)
        big.setOnClickListener {
            Log.i("Cartel", "achicado")
            hidden = true
            v.setBackgroundColor(Color.TRANSPARENT)
            big.visibility = View.GONE; rest.visibility = View.GONE; small.visibility = View.VISIBLE
            p.x = 470; p.width = 93; p.height = 93
            wm.updateViewLayout(v, p)
        }
        val h = Handler(Looper.getMainLooper())
        var n = 0
        h.post(object : Runnable {
            override fun run() {
                n++
                v.findViewById<TextView>(R.id.bt_calling_calltime).text = String.format("00:%02d", n / 5)
                if (!hidden) { big.visibility = View.VISIBLE; rest.visibility = View.VISIBLE; small.visibility = View.GONE; wm.updateViewLayout(v, p) }
                h.postDelayed(this, 200)
            }
        })
        finish()
    }
}
