#!/usr/bin/env bash
# Uso: cartel.sh <launcher.apk> <cartel.apk> <carpeta>
# El launcher contra una imitación del cartel de llamada del estéreo. Deja prueba.txt y capturas.
set -x
OUT="$3"; mkdir -p "$OUT"; TXT="$OUT/prueba.txt"; : > "$TXT"
CAR=com.jsolaresc.launcher; TS=com.ts.MainUI; AQUI=$(dirname "$0")
ok() { echo "OK    $1" >> "$TXT"; }; bad() { echo "FALLA $1" >> "$TXT"; }
snap() { adb exec-out screencap -p > "$OUT/cartel-$1.png"; }
achicado() { adb logcat -d -s Cartel | grep -q achicado; }
servicio() { adb shell settings put secure enabled_accessibility_services "$1"; adb shell settings put secure accessibility_enabled $2; sleep 3; }
abrir() {
  adb shell am force-stop $CAR; adb shell am force-stop $TS; adb logcat -c
  [ "$SRV" = si ] && { servicio '""' 0; servicio $CAR/$CAR.CallBox 1; }
  adb shell am start -W -n $CAR/.MainActivity --ez demo true --es demo_style mercedes "$@"; sleep 9; adb emu geo fix -58.4373 -34.6118; sleep 3
}
cartel() { adb shell am start -n $TS/.Cartel; }
llamada() { (timeout 40 python3 "$AQUI/enlace.py" "$1" > /dev/null 2>&1 &); }
adb wait-for-device; adb root; sleep 3; adb wait-for-device
adb shell settings put system screen_off_timeout 1800000; adb shell svc power stayon true
adb shell input keyevent KEYCODE_WAKEUP; adb shell wm dismiss-keyguard
adb shell wm size 1024x600; adb shell wm density 240
adb install -r -g "$1"; adb install -r -g "$2"
adb shell appops set $TS SYSTEM_ALERT_WINDOW allow
adb forward tcp:18180 tcp:18180

SRV=no; abrir --ez demo_nav true; cartel; llamada atendida; sleep 8; snap 1-sin-activar
achicado && bad "sin activar no lo toca" || ok "sin activar no lo toca"; sleep 25
SRV=si; abrir --ez demo_nav true; cartel; sleep 5; achicado && bad "sin llamada en el celular no lo toca" || ok "sin llamada en el celular no lo toca"
llamada llamada; sleep 7; snap 2-entrante
achicado && ok "entrante: se achica" || bad "entrante: se achica"
adb shell input tap 516 90; sleep 1
[ "$(adb logcat -d -s Cartel | grep -c achicado)" = 1 ] && ok "se achica una sola vez" || bad "se achica una sola vez"; sleep 25
abrir --ez demo_nav true; cartel; llamada atendida; sleep 7; snap 3-en-curso
achicado && ok "en curso: se achica" || bad "en curso: se achica"; sleep 28
abrir; cartel; llamada atendida; sleep 7; snap 4-sin-navegar
achicado && ok "sin navegar: se achica" || bad "sin navegar: se achica"; sleep 28
abrir --ez demo_full true; cartel; llamada atendida; sleep 7; snap 5-musica-grande
achicado && ok "música en grande: se achica" || bad "música en grande: se achica"; sleep 28
abrir; adb shell am start -W -a android.settings.SETTINGS; llamada atendida; sleep 4; cartel; sleep 5
achicado && bad "con otra app adelante no lo toca" || ok "con otra app adelante no lo toca"
adb shell am start -W -n $CAR/.MainActivity; sleep 5
achicado && ok "al volver al launcher se achica" || bad "al volver al launcher se achica"
adb shell am force-stop $TS
adb shell am start -W -n $CAR/.SettingsActivity --es section celular; sleep 3; adb shell input swipe 700 500 700 100 300; sleep 2; snap 6-ajustes
adb logcat -d -b crash > "$OUT/crash.txt"; cat "$TXT"; exit 0
