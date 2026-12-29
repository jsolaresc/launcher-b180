#!/usr/bin/env bash
# Uso: destino.sh <launcher.apk> <celular.apk> <maps.apk> <carpeta>
# Las dos apps conectadas y una imitación de la notificación de Google Maps: el destino no se tiene
# que perder si Maps saca y vuelve a poner su indicación, y se tiene que ir cuando termina.
set -x
OUT="$4"; mkdir -p "$OUT"; TXT="$OUT/prueba.txt"; : > "$TXT"
CAR=com.jsolaresc.launcher; TEL=com.jsolaresc.celular; MAPS=com.google.android.apps.maps
ok() { echo "OK    $1" >> "$TXT"; }; bad() { echo "FALLA $1" >> "$TXT"; }
si() { local n="$1"; shift; if "$@"; then ok "$n"; else bad "$n"; fi; }
snap() { adb exec-out screencap -p > "$OUT/destino-$1.png"; }
espera() { local n="$1" s="$2"; shift 2; for i in $(seq $((s / 3))); do "$@" && { ok "$n"; return; }; sleep 3; done; bad "$n"; }
aviso() { adb shell "am broadcast -n $MAPS/.Aviso --include-stopped-packages --es titulo '$1' --es texto '$2'"; }
saca() { adb shell am broadcast -n $MAPS/.Aviso; }
destino() { adb shell "cat /data/data/$TEL/shared_prefs/celular.xml" | grep -q dest_name; }
sin_destino() { ! destino; }
eventos() { adb logcat -d -s Diag; }
recorrido() { eventos | grep -q "recorrido a Trabajo"; }
borrado() { eventos | grep -q "se borra el recorrido: terminó"; }
no_borrado() { ! eventos | grep -q "se borra el recorrido"; }
pasar() { # manda un archivo local a los datos de una app: pasar <local> <app> <destino>
  local u; u=$(adb shell stat -c %U /data/data/$2 | tr -d '\r'); adb push "$1" /data/local/tmp/x
  adb shell "mkdir -p /data/data/$2/shared_prefs; cat /data/local/tmp/x > /data/data/$2/$3; chown -R $u:$u /data/data/$2/shared_prefs; restorecon -R /data/data/$2/shared_prefs"
}
adb root; sleep 3; adb wait-for-device
adb shell settings put system screen_off_timeout 1800000; adb shell svc power stayon true
adb shell input keyevent KEYCODE_WAKEUP; adb shell wm dismiss-keyguard
adb shell wm size 1024x600; adb shell wm density 240
adb shell settings put global heads_up_notifications_enabled 0
adb install -r -g "$1"; adb install -r -g "$2"; adb install -r -g "$3"
echo '<?xml version="1.0" encoding="utf-8" standalone="yes" ?><map><string name="dest_name">Trabajo</string><float name="dest_lat" value="-34.6037" /><float name="dest_lon" value="-58.3816" /><long name="dest_at" value="'$(( ($(date +%s) - 3600) * 1000 ))'" /><long name="nav_at" value="'$(( ($(date +%s) - 60) * 1000 ))'" /></map>' > /tmp/c.xml
pasar /tmp/c.xml $TEL shared_prefs/celular.xml
adb shell am start -W -n $CAR/.MainActivity; sleep 6
adb emu geo fix -58.4373 -34.6118 10 8 10
adb shell cmd notification allow_listener $TEL/$TEL.MapsListener
adb shell am start -W -n $TEL/.MainActivity; sleep 5; adb shell am start -W -n $CAR/.MainActivity
for i in 1 2 3 4 5; do adb emu geo fix $(python3 -c "print(-58.4373+0.0001*$i, -34.6118)") 10 8 10; sleep 2; done
si "al reconectar en pleno viaje no olvida el destino" destino
espera "el recorrido entero llega al estéreo" 60 recorrido
aviso "600 m" "Gira a la derecha en Av. Directorio"; sleep 4; snap 1-navegando
saca; sleep 8; aviso "500 m" "Gira a la izquierda en Av. La Plata"; sleep 25
si "Maps saca y vuelve a poner la indicación: sigue el destino" destino
si "y la línea no se borra" no_borrado
snap 2-despues-de-la-pausa
saca; sleep 5; si "al terminar espera un momento" destino
espera "y después se va el destino" 45 sin_destino
espera "y la línea del estéreo" 15 borrado
sleep 2; snap 3-terminado
adb logcat -d -b crash > "$OUT/crash.txt"; grep -q "$CAR\|$TEL" "$OUT/crash.txt" && bad "sin cierres" || ok "sin cierres"
cat "$TXT"; exit 0
