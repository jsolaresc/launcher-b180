package com.jsolaresc.celular

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import java.util.concurrent.Executors

/** Compartir → B180 desde Google Maps: guarda el destino, lo manda al estéreo y abre la navegación. */
class ShareActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val text = intent?.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
        val subject = intent?.getStringExtra(Intent.EXTRA_SUBJECT).orEmpty()
        if (text.isBlank()) {
            finish(); return
        }
        Toast.makeText(this, "Buscando el lugar…", Toast.LENGTH_SHORT).show()
        val app = applicationContext
        Executors.newSingleThreadExecutor().execute {
            val place = try { Route.resolve(app, listOf(subject, text).filter { it.isNotBlank() }.joinToString("\n")) } catch (e: Exception) { null }
            runOnUiThread {
                if (place == null) {
                    Toast.makeText(app, "No pude encontrar ese lugar", Toast.LENGTH_LONG).show()
                } else {
                    val s = Store(app)
                    s.setDest(place.name, place.lat, place.lon)
                    RouteSender.newDestination(app)
                    Toast.makeText(app, if (Link.connected) "Recorrido a ${place.name} en el estéreo" else "Listo: aparece en el estéreo al conectarse", Toast.LENGTH_LONG).show()
                    if (s.openMapsOnShare) {
                        try {
                            startActivity(
                                Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=${place.lat},${place.lon}"))
                                    .setPackage(MapsListener.MAPS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        } catch (e: Exception) {
                        }
                    }
                }
                finish()
            }
        }
    }
}
