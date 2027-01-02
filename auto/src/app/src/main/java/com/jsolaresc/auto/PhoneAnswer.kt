package com.jsolaresc.auto

/** Lo último que contestó el celular al pedirle que entre al Wi-Fi del estéreo, en palabras. */
object PhoneAnswer {
    @Volatile private var status: Int? = null

    fun clear() { status = null }

    fun note(status: Int?) { this.status = status }

    /** Null si no contestó o si entró bien. Los números son los de WppStatus. */
    fun problem(): String? = explain(status)

    fun explain(status: Int?): String? = when (status) {
        null, 0, 1 -> null
        -5, -10 -> "El celular tiene el Wi-Fi apagado. Prendelo."
        -11, -6 -> "El celular no encuentra el Wi-Fi del estéreo. Apagá compartir internet."
        -2, -8 -> "El celular no acepta el canal de Wi-Fi del estéreo."
        -3 -> "El celular rechazó la clave del Wi-Fi. En su Wi-Fi, olvidá las redes DIRECT."
        -4 -> "El celular ya tiene Android Auto abierto en otro equipo."
        -9 -> "Mirá el celular: está pidiendo que aceptes algo."
        else -> "El celular no pudo entrar al Wi-Fi (código $status)."
    }
}
