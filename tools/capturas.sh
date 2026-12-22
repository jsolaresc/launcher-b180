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

ls -la "$OUT"
