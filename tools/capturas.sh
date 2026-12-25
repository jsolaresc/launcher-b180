#!/usr/bin/env bash
# Uso: capturas.sh <apk> <carpeta>. Instala el launcher en el emulador y saca capturas.
set -x
APK="$1"
OUT="$2"
PKG=com.jsolaresc.launcher
mkdir -p "$OUT"

adb wait-for-device
# Imagen userdebug: con root se puede abrir Administrar espacio (no exportada) desde adb.
adb root || true
sleep 3
adb wait-for-device
adb shell wm size 1024x600
adb shell wm density 240
adb shell settings put system screen_off_timeout 1800000
adb shell svc power stayon true
adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard || true
adb install -r -g "$APK"
for p in ACCESS_FINE_LOCATION ACCESS_COARSE_LOCATION READ_EXTERNAL_STORAGE WRITE_EXTERNAL_STORAGE; do
  adb shell pm grant $PKG android.permission.$p || true
done
adb shell appops set $PKG GET_USAGE_STATS allow || true
# Posición en Buenos Aires para el mapa.
adb emu geo fix -58.4373 -34.6118 || true
sleep 3

shot() {
  local name="$1"
  shift
  adb shell am force-stop $PKG
  adb shell am start -W -n $PKG/.MainActivity --ez demo true "$@"
  sleep 14
  adb emu geo fix -58.4373 -34.6118 || true
  sleep 4
  # Cierra cualquier diálogo de permisos o de bienvenida.
  adb exec-out screencap -p > "$OUT/$name.png"
}

shot 1-inicio
shot 2-musica-grande --ez demo_full true
shot 3-letra --ez demo_full true --ez demo_lyrics true

adb shell am force-stop $PKG
adb shell am start -W -n $PKG/.SpaceActivity --ez demo true
sleep 5
adb exec-out screencap -p > "$OUT/4-administrar-espacio.png"

# Estilo Mercedes (noche y día), con la indicación y el recorrido de la app del celular.
shot 5-mercedes-noche --es demo_style mercedes --ez demo_nav true
shot 6-mercedes-dia --es demo_style mercedes --es demo_theme light --ez demo_nav true
shot 7-mercedes-musica --es demo_style mercedes --ez demo_full true --ez demo_lyrics true
shot 12-deportivo-noche --es demo_style deportivo --ez demo_nav true
shot 13-deportivo-dia --es demo_style deportivo --es demo_theme light --ez demo_nav true
shot 14-analogico-noche --es demo_style analogico --ez demo_nav true
shot 15-analogico-dia --es demo_style analogico --es demo_theme light --ez demo_nav true
shot 16-clasico-noche --es demo_style classic --ez demo_nav true
adb shell am start -W -n $PKG/.MainActivity --ez demo true --es demo_style mercedes
sleep 6
for sec in pantalla nav musica viaje celular equipo; do
  adb shell am force-stop $PKG
  adb shell am start -W -n $PKG/.SettingsActivity --es section $sec
  sleep 4
  adb exec-out screencap -p > "$OUT/ajustes-$sec.png"
done

# App del celular, en pantalla de teléfono.
if [ -n "$3" ]; then
  adb install -r -g "$3"
  adb shell wm size 1080x2340
  adb shell wm density 420
  sleep 2
  adb shell am start -W -n com.jsolaresc.celular/.MainActivity
  sleep 5
  adb exec-out screencap -p > "$OUT/10-celular.png"
  adb shell input swipe 540 1800 540 400 400
  sleep 2
  adb exec-out screencap -p > "$OUT/11-celular-2.png"
  adb shell wm size 1024x600
  adb shell wm density 240
fi

adb logcat -d -b crash > "$OUT/crash.txt" || true
ls -la "$OUT"
