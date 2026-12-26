package com.jsolaresc.celular

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.text.format.DateUtils
import android.view.Gravity
import android.view.View
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject

/**
 * Almacenamiento del estéreo: lo manda el estéreo por Bluetooth (portadas y letras por artista,
 * datos del launcher, Descargas, apps). Se marca y se borra desde acá; las apps solo se ven.
 */
class SpaceActivity : Activity() {
    private lateinit var store: Store
    private lateinit var list: LinearLayout
    private lateinit var head: TextView
    private lateinit var sub: TextView
    private lateinit var bar: ProgressBar
    private lateinit var del: TextView
    private val selected = LinkedHashMap<String, Long>()
    private val open = HashSet<String>()
    private var lastFreed = -1L
    private val refresh: () -> Unit = { render() }
    private var d = 1f

    companion object {
        fun fmt(b: Long): String = when {
            b >= 1L shl 30 -> String.format("%.1f GB", b / (1L shl 30).toDouble())
            b >= 1L shl 20 -> String.format("%.0f MB", b / (1L shl 20).toDouble())
            b >= 1L shl 10 -> "${b / 1024} KB"
            else -> "$b B"
        }
    }

    private fun px(v: Int) = (v * d).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)
        d = resources.displayMetrics.density
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(getColor(R.color.ground))
            setPadding(px(20), px(28), px(20), px(16))
        }
        root.addView(TextView(this).apply {
            text = "Estéreo"
            textSize = 30f
            letterSpacing = 0.14f
            typeface = android.graphics.Typeface.create("sans-serif-thin", android.graphics.Typeface.NORMAL)
            setTextColor(getColor(R.color.chrome))
        })
        head = TextView(this).apply { textSize = 18f; setTextColor(getColor(R.color.text)); setPadding(0, px(10), 0, 0) }
        root.addView(head)
        bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            progressTintList = android.content.res.ColorStateList.valueOf(getColor(R.color.chrome))
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(getColor(R.color.line))
        }
        root.addView(bar, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8) })
        sub = TextView(this).apply { textSize = 12f; setTextColor(getColor(R.color.muted)); setPadding(0, px(4), 0, px(8)) }
        root.addView(sub)
        val scroll = ScrollView(this)
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(list)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        del = TextView(this).apply {
            gravity = Gravity.CENTER
            textSize = 13f
            letterSpacing = 0.12f
            isAllCaps = true
            setTextColor(getColor(android.R.color.black))
            setBackgroundResource(R.drawable.bg_btn_primary)
            setOnClickListener { confirm() }
        }
        root.addView(del, LinearLayout.LayoutParams(-1, px(48)).apply { topMargin = px(10) })
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        Link.listeners.add(refresh)
        ask()
        render()
    }

    override fun onPause() {
        Link.listeners.remove(refresh)
        super.onPause()
    }

    private fun ask() {
        if (Link.connected) Link.send(JSONObject().put("t", "space_get"))
    }

    private fun data() = store.space?.let { try { JSONObject(it) } catch (e: Exception) { null } }

    private fun render() {
        val j = data()
        val on = Link.connected
        if (j == null) {
            head.text = if (on) "Leyendo…" else "Sin datos"
            sub.text = if (on) "" else "Conectá el celular al auto para verlo."
            bar.visibility = View.GONE
            list.removeAllViews()
            del.visibility = View.GONE
            return
        }
        val freed = j.optLong("freed", -1L)
        if (freed >= 0 && freed != lastFreed && store.spaceAt > System.currentTimeMillis() - 10_000) {
            lastFreed = freed
            Toast.makeText(this, "Se liberaron ${fmt(freed)}", Toast.LENGTH_LONG).show()
        }
        val total = j.optLong("total", 1L).coerceAtLeast(1L)
        val free = j.optLong("free", 0L)
        head.text = "${fmt(free)} libres de ${fmt(total)}"
        bar.visibility = View.VISIBLE
        bar.progress = ((total - free) * 1000 / total).toInt()
        sub.text = if (on) "Conectado" else "Datos de " +
            DateUtils.getRelativeTimeSpanString(store.spaceAt, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString().lowercase() +
            " · para borrar, conectá con el auto"

        // Lo marcado que ya no existe se suelta.
        val ids = HashSet<String>()
        val groups = j.optJSONArray("groups") ?: JSONArray()
        for (i in 0 until groups.length()) {
            val its = groups.getJSONObject(i).optJSONArray("items") ?: continue
            for (k in 0 until its.length()) ids.add(its.getJSONObject(k).getString("id"))
        }
        selected.keys.retainAll(ids)

        list.removeAllViews()
        for (i in 0 until groups.length()) groupView(groups.getJSONObject(i), on)
        val n = selected.size
        del.visibility = if (n > 0) View.VISIBLE else View.GONE
        del.isEnabled = on
        del.alpha = if (on) 1f else 0.4f
        del.text = "Borrar $n · ${fmt(selected.values.sum())}"
    }

    private fun groupView(g: JSONObject, on: Boolean) {
        val id = g.getString("id")
        val items = g.optJSONArray("items") ?: JSONArray()
        val isOpen = id in open
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, px(14), 0, px(14))
            setOnClickListener { if (!open.remove(id)) open.add(id); render() }
        }
        row.addView(TextView(this).apply {
            text = (if (isOpen) "▾  " else "▸  ") + g.getString("n")
            textSize = 17f
            setTextColor(getColor(R.color.text))
        }, LinearLayout.LayoutParams(0, -2, 1f))
        val count = g.optInt("c")
        row.addView(TextView(this).apply {
            text = (if (id == "covers" || id == "lyrics") "$count · " else "") + fmt(g.optLong("s"))
            textSize = 14f
            setTextColor(getColor(R.color.muted))
        })
        list.addView(row)
        list.addView(View(this).apply { setBackgroundColor(getColor(R.color.line)) }, LinearLayout.LayoutParams(-1, 1))
        if (!isOpen) return
        if (items.length() == 0) {
            list.addView(TextView(this).apply { text = "Vacío"; textSize = 13f; setTextColor(getColor(R.color.muted)); setPadding(px(24), px(10), 0, px(10)) })
        }
        for (k in 0 until items.length()) {
            val it = items.getJSONObject(k)
            val iid = it.getString("id")
            val canDelete = it.optBoolean("del", true)
            val size = it.optLong("s")
            val r = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(px(12), px(4), 0, px(4))
            }
            if (canDelete) {
                r.addView(CheckBox(this).apply {
                    isChecked = iid in selected
                    buttonTintList = android.content.res.ColorStateList.valueOf(getColor(R.color.accent))
                    setOnCheckedChangeListener { _, c -> if (c) selected[iid] = size else selected.remove(iid); render() }
                })
            } else r.addView(View(this), LinearLayout.LayoutParams(px(40), 1))
            val c = it.optInt("c", 1)
            r.addView(TextView(this).apply {
                text = it.getString("n") + if (c > 1) "  ·  $c" else ""
                textSize = 15f
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setTextColor(getColor(if (canDelete) R.color.text else R.color.muted))
            }, LinearLayout.LayoutParams(0, -2, 1f))
            r.addView(TextView(this).apply {
                text = fmt(size)
                textSize = 13f
                setTextColor(getColor(R.color.muted))
                setPadding(px(8), 0, 0, 0)
            })
            if (canDelete) r.setOnClickListener { _ -> (r.getChildAt(0) as CheckBox).toggle() }
            list.addView(r)
        }
    }

    private fun confirm() {
        if (!Link.connected || selected.isEmpty()) return
        val n = selected.size
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("¿Borrar del estéreo?")
            .setMessage("$n elementos · ${fmt(selected.values.sum())}. No se puede deshacer.")
            .setPositiveButton("Borrar") { _, _ ->
                val arr = JSONArray()
                selected.keys.forEach { arr.put(it) }
                Link.send(JSONObject().put("t", "space_delete").put("ids", arr))
                selected.clear()
                head.text = "Borrando…"
                del.visibility = View.GONE
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }
}
