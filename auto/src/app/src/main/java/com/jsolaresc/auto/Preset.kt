package com.jsolaresc.auto

import android.content.Context
import com.andrerinas.openheadunit.connection.wifi.WifiLauncherMode
import com.andrerinas.openheadunit.connection.wifi.modes.nativeaa.NativeDriverSelectionPolicy
import com.andrerinas.openheadunit.connection.wifi.modes.nativeaa.NativeStrategy
import com.andrerinas.openheadunit.device.DeviceProfiles
import com.andrerinas.openheadunit.device.DeviceSpecificHeadUnitSettings
import com.andrerinas.openheadunit.device.TengshiAudioHandbackHack
import com.andrerinas.openheadunit.main.OnboardingActivity
import com.andrerinas.openheadunit.utils.LogExporter
import com.andrerinas.openheadunit.utils.Settings

/**
 * Ajustes de fábrica para este estéreo (8227L, Android 8.1, 1024×600, com.ts.MainUI) y un celular con
 * Android Auto 17.4 o posterior. Se ponen una sola vez: lo que se cambie después en Ajustes queda.
 */
object Preset {
    private const val KEY = "b180-preset"
    private const val VERSION = 3

    fun apply(ctx: Context) {
        val p = ctx.getSharedPreferences("b180", Context.MODE_PRIVATE)
        val done = p.getInt(KEY, 0)
        if (done >= VERSION) return
        val s = Settings(ctx)
        // Al prender el auto crea el Wi-Fi y espera al celular sin tapar el launcher.
        s.autoStartOnBoot = true
        s.autoStartOnBootInBackground = true
        // El sonido va por Bluetooth y solo el video por Wi-Fi: con los dos por Wi-Fi la música se trababa.
        s.enableAudioSink = false
        // Al celular lo anuncia el launcher: por Bluetooth, Open Headunit abre su propia pantalla y tapa todo.
        s.autoStartBluetoothDeviceMacs = emptySet()
        if (done > 0) {
            p.edit().putInt(KEY, VERSION).apply()
            return
        }

        // Sin asistente: ya está todo elegido.
        s.hasAcceptedDisclaimer = true
        s.hasCompletedSetupWizard = true
        s.onboardingVersion = OnboardingActivity.CURRENT_ONBOARDING_VERSION
        s.renameNoticeShown = true
        s.aa174NoticeShown = true
        s.showToastMessages = false
        s.appLanguage = "es"

        s.projectionPlatform = Settings.ProjectionPlatform.ANDROID_AUTO
        s.connectionModes = setOf(Settings.ConnectionMode.USB, Settings.ConnectionMode.WIFI)

        // Arranca por Bluetooth y sigue por Wi-Fi Direct. Wireless Helper no sirve: desde Android Auto
        // 17.4 el celular le rechaza el arranque ("not exported").
        s.wifiConnectionMode = WifiLauncherMode.NATIVE
        s.nativeApStrategy = NativeStrategy.WIFI_DIRECT
        // El celular se empareja con el Bluetooth de Android (la app Mercedes ya se conecta por ahí). Los
        // restos de ZLink en el equipo no tienen que desviar la conexión a un módulo que no existe.
        s.nativeAaIgnoreExternalBt = true
        // El launcher dice qué celular es; si no, se elige en ConectarActivity.
        s.nativeDriverSelectionMode = NativeDriverSelectionPolicy.Mode.DISABLED
        // Una sola radio: mientras dura Android Auto se suelta el otro Wi-Fi y después vuelve.
        s.stationStandDownMode = 1

        // Lo más liviano para decodificar y para el Wi-Fi.
        s.resolutionId = Settings.Resolution._800x480.id
        s.videoCodec = "H.264"
        s.fpsLimit = 30

        // MainUI se queda con los parlantes si está en radio o Bluetooth: hay que pedírselos.
        val device = DeviceSpecificHeadUnitSettings(ctx)
        device.modelKey = "tengshi_mainui"
        DeviceProfiles.selected(device).hacks
            .filter { it.id == TengshiAudioHandbackHack.ID }
            .forEach { device.setEnabled(it, true) }

        // El reloj del estéreo está en 2007 y su GPS engancha tarde: que Maps use el del celular.
        s.useGpsForNavigation = false
        s.nightMode = Settings.NightMode.NIGHT

        // La salida de Android Auto vuelve al launcher sin cortar la sesión.
        s.aaExitAction = Settings.ExitAction.OEM_LAUNCHER

        // Nombre e identificador propios: el celular no lo confunde con el Open Headunit anterior.
        s.vehicleDisplayName = "Mercedes B180"
        s.vehicleId = "b180-001"

        // Registro en la carpeta de la app: el reporte del launcher lo incluye.
        s.exporterLogLevel = LogExporter.LogLevel.INFO
        s.logSource = Settings.LogSource.APPLOG_FILE
        s.exporterCaptureEnabled = true

        p.edit().putInt(KEY, VERSION).apply()
    }
}
