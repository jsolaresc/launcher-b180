#!/usr/bin/env bash
# Uso: pantallas.sh <launcher.apk> <celular.apk> <carpeta> <pantallas-estereo|pantallas-celular>
# Captura todas las pantallas de las dos apps, en español y con datos inventados.
# e-*.png son del estéreo; c-*.png, del celular. Necesita el emulador con -skin 1080x2340.
set -x
OUT="$3"; mkdir -p "$OUT"
CAR=com.jsolaresc.launcher
TEL=com.jsolaresc.celular
AQUI=$(dirname "$0")
snap() { adb exec-out screencap -p > "$OUT/$1.png"; }
dump() {
  for k in 1 2 3 4 5; do
    adb shell rm -f /sdcard/ui.xml
    adb shell uiautomator dump /sdcard/ui.xml
    adb shell cat /sdcard/ui.xml > /tmp/ui.xml 2>/dev/null
    grep -q '<node' /tmp/ui.xml && return 0
  done
  return 1
}
tap() {
  dump
  local xy
  xy=$(python3 - "$1" <<'P'
import re, sys
for n in re.findall(r'<node[^>]*>', open('/tmp/ui.xml', encoding='utf-8').read()):
    m = re.search(r' text="([^"]*)"', n)
    if m and m.group(1).lower() == sys.argv[1].lower():
        a = list(map(int, re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', n).groups()))
        print((a[0] + a[2]) // 2, (a[1] + a[3]) // 2)
        break
P
)
  [ -n "$xy" ] && adb shell input tap $xy
  sleep 2
}
meter() { # meter <paquete>: copia /tmp/datos con el dueño que corresponde
  local u; u=$(adb shell stat -c %U /data/data/$1 | tr -d '\r')
  adb shell rm -rf /data/local/tmp/datos
  adb push /tmp/datos /data/local/tmp/datos
  adb shell "mkdir -p /data/data/$1/files /data/data/$1/shared_prefs; cp -r /data/local/tmp/datos/files/. /data/data/$1/files/ 2>/dev/null; cp -r /data/local/tmp/datos/shared_prefs/. /data/data/$1/shared_prefs/; chown -R $u:$u /data/data/$1/files /data/data/$1/shared_prefs; restorecon -R /data/data/$1"
}

adb wait-for-device; adb root; sleep 3; adb wait-for-device
adb shell setprop persist.sys.locale es-AR
adb shell setprop persist.sys.timezone America/Argentina/Buenos_Aires
adb shell setprop sys.boot_completed 0
adb shell stop; sleep 2; adb shell start
for i in $(seq 60); do [ "$(adb shell getprop sys.boot_completed | tr -d '\r')" = 1 ] && break; sleep 3; done
sleep 8
adb shell settings put system time_12_24 24
adb shell settings put system screen_off_timeout 1800000
adb shell settings put global heads_up_notifications_enabled 0
adb shell svc power stayon true
adb shell input keyevent KEYCODE_WAKEUP; adb shell wm dismiss-keyguard
# Barra de estado prolija.
adb shell settings put global sysui_demo_allowed 1
adb shell am broadcast -a com.android.systemui.demo -e command enter
adb shell am broadcast -a com.android.systemui.demo -e command notifications -e visible false
python3 "$AQUI/datos_ejemplo.py"

if [ "$4" != pantallas-celular ]; then
# ---------- Estéreo ----------
adb shell wm size 1024x600; adb shell wm density 240
adb install -r -g "$1"
for p in ACCESS_FINE_LOCATION ACCESS_COARSE_LOCATION READ_EXTERNAL_STORAGE WRITE_EXTERNAL_STORAGE; do adb shell pm grant $CAR android.permission.$p; done
adb shell appops set $CAR GET_USAGE_STATS allow
adb shell appops set $CAR REQUEST_INSTALL_PACKAGES allow
adb emu geo fix -58.4373 -34.6118
adb forward tcp:18180 tcp:18180
abrir() { adb shell am force-stop $CAR; adb shell am start -W -n $CAR/.MainActivity --ez demo true "$@"; sleep 9; adb emu geo fix -58.4373 -34.6118; }
M="--es demo_style mercedes"
abrir $M; timeout 20 python3 "$AQUI/enlace.py" destinos
abrir $M; sleep 5; snap e-01-inicio
adb shell input tap 935 411; sleep 2; snap e-01b-elegir-ruta
abrir $M --ez demo_nav true; sleep 5; snap e-02-navegando
abrir $M --es demo_theme light --ez demo_nav true; sleep 5; snap e-03-de-dia
abrir $M --ez demo_full true; sleep 4; snap e-04-musica
abrir $M --ez demo_full true --ez demo_lyrics true; sleep 4; snap e-05-letra
abrir --es demo_style classic --ez demo_nav true; sleep 5; snap e-06-estilo-clasico
abrir --es demo_style deportivo --ez demo_nav true; sleep 5; snap e-07-estilo-deportivo
abrir --es demo_style analogico --ez demo_nav true; sleep 5; snap e-08-estilo-analogico
abrir $M
(timeout 30 python3 "$AQUI/enlace.py" llamada &) ; sleep 6; snap e-09-llamada-entrante; sleep 24
(timeout 30 python3 "$AQUI/enlace.py" atendida &) ; sleep 6; snap e-10-llamada-en-curso; sleep 24
abrir $M --ez demo_nav true
(timeout 30 python3 "$AQUI/enlace.py" llamada &) ; sleep 6; snap e-10b-llamada-navegando; sleep 24
abrir $M --ez demo_sound true; sleep 3; snap e-11-corte-de-musica
curl -fsSL -o /tmp/nueva.apk https://github.com/jsolaresc/launcher-b180/releases/download/build-106/launcher-b180.apk
abrir $M; (timeout 45 python3 "$AQUI/enlace.py" version /tmp/nueva.apk &); sleep 32; snap e-12-version-nueva
adb shell am force-stop $CAR
adb shell am start -W -n $CAR/.AppsActivity; sleep 5; snap e-13-apps
n=14
for s in pantalla destinos nav sonido musica viaje celular equipo; do
  adb shell am force-stop $CAR
  adb shell am start -W -n $CAR/.SettingsActivity --es section $s; sleep 4
  snap e-$n-ajustes-$s
  adb shell input swipe 700 500 700 100 300; sleep 2
  snap e-$n-ajustes-$s-abajo
  cmp -s "$OUT/e-$n-ajustes-$s.png" "$OUT/e-$n-ajustes-$s-abajo.png" && rm "$OUT/e-$n-ajustes-$s-abajo.png"
  [ $s = viaje ] && { adb shell am force-stop $CAR; adb shell am start -W -n $CAR/.SettingsActivity --es section viaje; sleep 3; tap "Editar"; snap e-$n-ajustes-viaje-editar
    # La primera vez baja el mapa; la segunda se abre como en el auto: desde la lista y sin conexión.
    V=$(python3 -c 'import json; print(json.load(open("/tmp/viajes.json"))[2]["s"])')
    adb shell am force-stop $CAR; adb shell am start -W -n $CAR/.TripActivity --el start $V --ez demo true; sleep 15
    adb shell am force-stop $CAR; adb shell svc wifi disable; adb shell svc data disable
    adb shell am start -W -n $CAR/.SettingsActivity --es section viaje; sleep 3; tap "Casa a Trabajo"; sleep 4; snap e-$n-viaje-mapa
    adb shell svc wifi enable; adb shell svc data enable; sleep 5; }
  n=$((n+1))
done
adb shell am start -W -a android.settings.APPLICATION_DETAILS_SETTINGS -d package:$CAR; sleep 3; snap e-24-icono
adb shell am force-stop $CAR
adb shell am start -W -n $CAR/.SpaceActivity; sleep 5; snap e-22-espacio
# Pantalla de rescate: tres cierres seguidos y la versión anterior guardada.
V=$(adb shell dumpsys package $CAR | grep -m1 versionName | tr -dc '0-9.')
C=$(adb shell dumpsys package $CAR | grep -m1 versionCode | sed 's/.*versionCode=\([0-9]*\).*/\1/')
adb shell am force-stop $CAR
rm -rf /tmp/real; mv /tmp/datos /tmp/real; mkdir -p /tmp/datos/files/anterior /tmp/datos/shared_prefs
cp anterior.apk /tmp/datos/files/anterior/$C.apk
echo "<?xml version='1.0' encoding='utf-8' standalone='yes' ?><map><string name=\"version\">$V</string><int name=\"n\" value=\"3\" /></map>" > /tmp/datos/shared_prefs/rescate.xml
meter $CAR
adb shell am start -W -n $CAR/.MainActivity; sleep 4; snap e-23-rescate
adb shell am force-stop $CAR; adb uninstall $CAR
adb forward --remove-all
rm -rf /tmp/datos; mv /tmp/real /tmp/datos

fi

if [ "$4" != pantallas-estereo ]; then
# ---------- Celular ----------
adb shell wm size reset; adb shell wm density 440
adb install -r -g "$2"
adb shell appops set $TEL REQUEST_INSTALL_PACKAGES allow
meter $TEL
adb shell cmd notification allow_listener $TEL/$TEL.MapsListener
ver() { adb shell am start -W -n $TEL/.$1 "${@:3}"; sleep 3; snap "$2"; }
adb shell am start -W -n $TEL/.MainActivity; sleep 14
snap c-01-inicio
adb shell input swipe 540 1900 540 500 500; sleep 2; snap c-02-inicio-abajo
adb shell input swipe 540 400 540 2200 200; sleep 1; adb shell input swipe 540 400 540 2200 200; sleep 2
tap "Nota"; snap c-03-nota; adb shell input keyevent BACK; adb shell input keyevent BACK; sleep 1
adb shell am start -W -n $TEL/.MainActivity; sleep 2
tap "Alarma"; snap c-04-alarma; adb shell input keyevent BACK; sleep 1
ver ServiceActivity c-04b-service
adb shell am start -W -n $TEL/.MainActivity
ver TripsActivity c-05-viajes
ID=$(ls /tmp/datos/files/viajes | sort | tail -1 | tr -dc 0-9)
ver TripActivity c-06-viaje --el id "$ID"; sleep 8; snap c-06-viaje
ver PlacesActivity c-07-destinos
tap "Trabajo"; snap c-08-destino-opciones; adb shell input keyevent BACK
ver ReportsActivity c-09-reportes
ver ChecksActivity c-10-permisos
ver SpaceActivity c-11-espacio-estereo
tap "▸  Portadas"; snap c-12-espacio-abierto
ver WidgetPreview c-13-widget
adb shell am broadcast -a com.android.systemui.demo -e command exit
adb shell am broadcast -n $TEL/.ParkAlarm --ei n 1; sleep 2
adb shell cmd statusbar expand-notifications; sleep 3; snap c-14-notificaciones
adb shell cmd statusbar collapse
adb reverse tcp:18180 tcp:18180
(timeout 90 python3 "$AQUI/enlace.py" estereo &)
adb shell am force-stop $TEL; adb shell cmd notification allow_listener $TEL/$TEL.MapsListener
adb shell am start -W -n $TEL/.MainActivity; sleep 20; snap c-15-conectado
adb shell input swipe 540 1900 540 700 500; sleep 2; snap c-15-conectado-abajo
adb shell cmd statusbar expand-notifications; sleep 3; snap c-16-aviso-service; adb shell cmd statusbar collapse
adb shell am start -W -a android.settings.APPLICATION_DETAILS_SETTINGS -d package:$TEL; sleep 3; snap c-17-icono
fi

adb logcat -d -b crash > "$OUT/crash.txt"
ls -la "$OUT"
exit 0
