#!/usr/bin/env bash
# Uso: pase.sh <launcher.apk> <celular.apk> <android-auto.apk para el emulador> <carpeta>
# Android Auto llevado por el celular: lo baja de la versión publicada, lo pasa al estéreo, se corta
# a la mitad, sigue desde ahí y se instala. Las dos apps corren en el mismo emulador y se hablan por
# la red interna (acá no hay Bluetooth). Agrega el resultado a auto.txt.
set -x
OUT="$4"; mkdir -p "$OUT"; TXT="$OUT/auto.txt"
CAR=com.jsolaresc.launcher
TEL=com.jsolaresc.celular
AUTO=com.jsolaresc.auto
CDIR=/data/data/$CAR/files/apk-auto
TDIR=/data/data/$TEL/files/para-el-estereo
ok() { echo "OK    $1" >> "$TXT"; }
bad() { echo "FALLA $1" >> "$TXT"; }
# check <segundos> <nombre> <comando…>
check() {
  local s="$1" name="$2"; shift 2
  local end=$((SECONDS + s))
  while [ $SECONDS -lt $end ]; do if "$@" >/dev/null 2>&1; then ok "$name"; return 0; fi; sleep 2; done
  bad "$name"; return 1
}
shot() { adb exec-out screencap -p > "$OUT/pase-$1.png"; }
dump() {
  for k in 1 2 3 4 5; do
    adb shell rm -f /sdcard/ui.xml; adb shell uiautomator dump /sdcard/ui.xml
    adb shell cat /sdcard/ui.xml > /tmp/ui.xml; grep -q '<node' /tmp/ui.xml && return 0
  done
}
sees() { dump; grep -q "$1" /tmp/ui.xml; }
tap() {
  dump
  local xy
  xy=$(python3 - "$1" <<'P'
import re,sys,html
for n in re.findall(r'<node [^>]*>', open('/tmp/ui.xml',encoding='utf-8').read()):
    if html.unescape(re.search(r' text="([^"]*)"',n).group(1)).lower()==sys.argv[1].lower():
        a=list(map(int,re.findall(r'\d+',re.search(r'bounds="([^"]*)"',n).group(1))))
        print((a[0]+a[2])//2,(a[1]+a[3])//2); break
P
)
  [ -n "$xy" ] && adb shell input tap $xy
}
size() { adb shell "stat -c %s $CDIR/auto.apk 2>/dev/null" | tr -dc 0-9; }
past() { [ "$(size)" -gt "$1" ]; }
full() { adb shell "ls $CDIR" | grep -q completa; }
staged() { adb shell "ls $TDIR" | grep -q auto.json; }
# El enlace con el estéreo vive en el lector de notificaciones: se lo vuelve a enganchar.
phone_on() {
  adb shell am start -W -n $TEL/.MainActivity; sleep 2
  adb shell cmd notification disallow_listener $TEL/$TEL.MapsListener
  adb shell cmd notification allow_listener $TEL/$TEL.MapsListener; sleep 3
}
car_on() { adb shell am start -W -n $CAR/.MainActivity; }

adb root; sleep 3; adb wait-for-device
adb shell settings put system screen_off_timeout 1800000
adb shell svc power stayon true
adb shell input keyevent KEYCODE_WAKEUP; adb shell wm dismiss-keyguard
adb shell wm size 1024x600; adb shell wm density 240
adb logcat -c
adb install -r -g "$1"; adb install -r -g "$2"
for p in $CAR $TEL; do adb shell appops set $p REQUEST_INSTALL_PACKAGES allow; done
car_on; sleep 5; phone_on; car_on

# --- La publicada de verdad.
# Se busca al enganchar el Wi-Fi: si GitHub no contestó la primera vez, se vuelve a enganchar.
for i in 1 2 3; do
  for k in $(seq 40); do staged && break 2; sleep 2; done
  echo "      intento $i: GitHub contesta $(curl -s -o /dev/null -w '%{http_code}' https://api.github.com/repos/jsolaresc/launcher-b180/releases/latest)" >> "$TXT"
  echo "      red del emulador: $(adb shell dumpsys connectivity | grep -m1 -A3 'NetworkAgentInfo.*WIFI' | grep -oE 'NOT_METERED|&VALIDATED|lastValidated: [a-z]+|everValidated\{[a-z]+\}' | sort -u | tr '\n' ' '); ping: $(adb shell ping -c1 -W3 api.github.com 2>&1 | grep -oE 'unknown host|[0-9]+% packet loss')" >> "$TXT"
  adb shell svc wifi disable; sleep 3; adb shell svc wifi enable
done
check 60 "el celular baja Android Auto de la versión publicada" staged
adb shell "cat $TDIR/auto.json" >> "$TXT"; echo >> "$TXT"
check 240 "empieza a pasar al estéreo, después del launcher" past 2000000 || {
  adb shell "ls -la $TDIR /data/data/$CAR/files /data/data/$CAR/files/apk-celular $CDIR; cat /data/data/$TEL/shared_prefs/versiones.xml"
  adb logcat -d | grep -i jsolaresc | tail -60; cat "$TXT"; exit 0
}
adb shell cmd notification disallow_listener $TEL/$TEL.MapsListener; adb shell am force-stop $TEL; sleep 3
CUT=$(size); sleep 4
[ "$(size)" = "$CUT" ] && [ -n "$CUT" ] && ok "se corta en $CUT bytes" || bad "se corta a la mitad"
phone_on; car_on
sleep 3; [ -n "$CUT" ] && [ "$(size)" -ge "$CUT" ] && ok "al volver no empieza de cero" || bad "al volver no empieza de cero"
START=$SECONDS; FROM=$(size)
check 420 "llega completo" full
echo "      $(( $(size) - FROM )) bytes en $((SECONDS - START)) s" >> "$TXT"

# --- El compilado para el emulador: el publicado es de 32 bits ARM y acá no se puede instalar.
adb shell am force-stop $TEL; adb shell am force-stop $CAR
BT=$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -1)
V=$("$BT/aapt2" dump badging "$3" | sed -n "s/.*versionCode='\([0-9]*\)'.*/\1/p" | head -1)
echo "{\"t\":\"auto_offer\",\"v\":$V,\"name\":\"$(bash "$(dirname "$0")/nombre.sh" "$V")\",\"files\":[{\"k\":\"auto\",\"size\":$(stat -c %s "$3"),\"sha\":\"$(sha256sum "$3" | cut -d' ' -f1)\"}]}" > /tmp/auto.json
adb push "$3" /data/local/tmp/auto.apk; adb push /tmp/auto.json /data/local/tmp/auto.json
adb shell "cat /data/local/tmp/auto.apk > $TDIR/auto.apk; cat /data/local/tmp/auto.json > $TDIR/auto.json"
adb shell "rm -rf $CDIR"
car_on; phone_on; car_on
check 420 "pasa el del emulador" full
offered() { sees "El celular trajo Android Auto" && return 0; tap "Más tarde"; return 1; }
check 90 "el estéreo ofrece instalar Android Auto" offered
shot aviso
tap "Instalar"; sleep 5; shot instalar
tap "Install"; tap "Instalar"
have() { adb shell dumpsys package $AUTO | grep -q "versionCode=$V "; }
check 60 "queda instalado" have
sleep 4; shot instalado
check 20 "el celular sabe que ya está" sh -c "adb shell cat /data/data/$TEL/shared_prefs/versiones.xml | grep -q 'name=\"stereo_auto\" value=\"$V\"'"
gone() { [ -z "$(size)" ]; }
check 20 "se borra la copia del estéreo" gone
adb shell am force-stop $TEL; phone_on; car_on; sleep 15
check 10 "no lo vuelve a pasar" gone || adb shell "ls -la $CDIR; cat $CDIR/oferta.json" >> "$TXT"
# --- «Buscar actualización» en el estéreo: primero Android Auto, después el launcher. El publicado es de
# 32 bits ARM: acá Android lo rechaza, y el launcher tiene que seguir igual.
adb shell am force-stop $TEL; adb shell am force-stop $CAR
adb shell am start -W -n $CAR/.SettingsActivity --es section equipo; sleep 3
for k in 1 2 3; do sees "Buscar actualización" && break; adb shell input swipe 700 500 700 150 300; sleep 1; done
tap "Buscar actualización"
asks() { dump; grep -qiE 'text="(install|instalar|update|actualizar)"' /tmp/ui.xml; }
check 90 "el botón del estéreo ofrece Android Auto" asks
shot buscar-auto; grep -oE 'text="[^"]+"' /tmp/ui.xml | head -8 >> "$TXT"
tap "Install"; tap "Instalar"; tap "Update"; tap "Actualizar"; sleep 5; tap "Done"; tap "OK"; tap "Listo"
after() { [ "$(adb logcat -d | grep -c '\[update\] publicada')" -ge 2 ]; }
check 90 "y después sigue con el launcher" after
shot buscar-launcher; grep -oE 'text="[^"]+"' /tmp/ui.xml | head -8 >> "$TXT"

adb logcat -d > /tmp/pase-logcat.txt
if grep -A12 "FATAL EXCEPTION" /tmp/pase-logcat.txt > "$OUT/pase-cierres.txt"; then bad "el pase, sin cierres inesperados"; else ok "el pase, sin cierres inesperados"; fi
cat "$TXT"
