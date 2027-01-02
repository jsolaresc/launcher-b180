#!/usr/bin/env bash
# Uso: auto.sh <launcher.apk> <android-auto.apk> <open-headunit-oficial.apk> <carpeta>
# Prueba nuestro Android Auto en un emulador (sin celular ni Bluetooth): que se instale al lado del
# oficial, que el launcher lo abra, que entren los ajustes de fábrica y que las pantallas se vean bien.
set -x
OUT="$4"; mkdir -p "$OUT"; TXT="$OUT/auto.txt"; : > "$TXT"
AUTO=com.jsolaresc.auto
CAR=com.jsolaresc.launcher
ok() { echo "OK    $1" >> "$TXT"; }
bad() { echo "FALLA $1" >> "$TXT"; }
check() {
  local name="$1"; shift
  for i in $(seq 10); do if "$@" >/dev/null 2>&1; then ok "$name"; return 0; fi; sleep 2; done
  bad "$name"; return 1
}
shot() { sleep 2; adb exec-out screencap -p > "$OUT/auto-$1.png"; }
top() { adb shell dumpsys activity activities | grep -m1 mResumedActivity | grep -q "$1"; }
prefs() { adb shell "cat /data/data/$AUTO/shared_prefs/*.xml" | grep -q -- "$1"; }
open() { adb shell am start -n $AUTO/.ConectarActivity "$@"; }

adb root; sleep 3; adb wait-for-device
adb shell settings put system screen_off_timeout 1800000
adb shell svc power stayon true
adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard
adb shell wm size 1024x600; adb shell wm density 240
adb logcat -c

# El launcher primero: así va a pasar en el estéreo.
check "instala el launcher" adb install -r -g "$1"
check "instala el Open Headunit oficial" adb install -r -g "$3"
check "instala el nuestro al lado del oficial" adb install -r -g "$2"
check "el launcher queda habilitado para avisar día o noche" sh -c "adb shell dumpsys package $CAR | grep -q 'com.jsolaresc.auto.permission.LAUNCHER: granted=true'"

# Desde el launcher.
adb shell cmd package set-home-activity $CAR/.MainActivity
adb shell am start -n $CAR/.MainActivity; sleep 8; shot launcher
for k in 1 2 3 4 5; do
  adb shell rm -f /sdcard/ui.xml; adb shell uiautomator dump /sdcard/ui.xml
  adb shell cat /sdcard/ui.xml > /tmp/ui.xml; grep -q 'Android Auto' /tmp/ui.xml && break
done
xy=$(python3 - <<'P'
import re
for n in re.findall(r'<node [^>]*>', open('/tmp/ui.xml',encoding='utf-8').read()):
    if re.search(r'(text|content-desc)="Android Auto"',n):
        a=list(map(int,re.findall(r'\d+',re.search(r'bounds="([^"]*)"',n).group(1))))
        print((a[0]+a[2])//2,(a[1]+a[3])//2); break
P
)
# Con el mapa en movimiento la lectura de pantalla puede fallar: el botón está fijo en la barra.
adb shell input tap ${xy:-354 558}
check "el botón del launcher abre el nuestro, no el oficial" top "$AUTO/.ConectarActivity"
shot sin-bluetooth

for p in 'name="wifi-connection-mode" value="3"' 'tengshi_mainui' 'Mercedes B180' 'name="video-codec">H.264' 'name="resolutionId" value="1"' 'name="auto-start-on-boot" value="true"' 'name="enable-audio-sink" value="false"' 'b180-preset'; do
  check "ajuste de fábrica: $p" prefs "$p"
done

# Al prender el auto: el servicio arranca solo y el launcher queda adelante.
adb shell am force-stop $AUTO; adb shell am start -n $CAR/.MainActivity; sleep 3
adb shell am broadcast -a android.intent.action.BOOT_COMPLETED --include-stopped-packages -n $AUTO/com.andrerinas.openheadunit.app.BootCompleteReceiver
check "al prender arranca y espera al celular" sh -c "adb shell dumpsys activity services $AUTO | grep -q AapService"
sleep 6
check "al prender no tapa el launcher" top "$CAR/.MainActivity"

# Lo mismo, avisado por el launcher: en el estéreo el aviso de Android llega a los 3 minutos.
adb shell am force-stop $AUTO; adb shell am force-stop $CAR; adb shell input keyevent KEYCODE_HOME
adb shell am start -n $CAR/.MainActivity
check "recién prendido, el launcher lo prepara" sh -c "adb shell dumpsys activity services $AUTO | grep -q AapService"
adb shell am broadcast -a android.intent.action.BOOT_COMPLETED -n $AUTO/com.andrerinas.openheadunit.app.BootCompleteReceiver
sleep 6
check "prepararlo no tapa el launcher" top "$CAR/.MainActivity"

# Aviso del launcher de que llegó el celular: lo llama sin abrir la pantalla.
adb shell am broadcast -a $AUTO.CELULAR --include-stopped-packages -n $AUTO/.PhoneHereReceiver --es mac 02:00:00:00:00:01
check "llega el celular y lo llama solo" sh -c "adb shell 'cat /sdcard/Android/data/$AUTO/files/OHU_Log*' | grep -q 'se lo llama sin abrir la pantalla'"
check "llamarlo no tapa el launcher" top "$CAR/.MainActivity"

# Quien ya tenía la app instalada también queda con el inicio solo.
adb shell am force-stop $AUTO
# Se escribe sobre el mismo archivo: «sed -i» lo deja a nombre de root y la app no lo puede leer.
adb shell "cd /data/data/$AUTO/shared_prefs; for f in *.xml; do sed 's/name=\"auto-start-on-boot\" value=\"true\"/name=\"auto-start-on-boot\" value=\"false\"/; s/name=\"b180-preset\" value=\"3\"/name=\"b180-preset\" value=\"1\"/' \$f > /data/local/tmp/p.xml; cat /data/local/tmp/p.xml > \$f; done"
check "sin inicio solo, para la prueba" prefs 'name="auto-start-on-boot" value="false"'
open
check "al actualizar queda con inicio solo" prefs 'name="auto-start-on-boot" value="true"'

# Noche y día, avisado por el launcher.
adb shell am broadcast -n $AUTO/.NightReceiver --ez noche false
check "pasa a día" prefs 'name="night-mode" value="1"'
adb shell am broadcast -n $AUTO/.NightReceiver --ez noche true
check "vuelve a noche" prefs 'name="night-mode" value="2"'

# Pantallas con datos de ejemplo.
adb shell setprop log.tag.b180demo DEBUG
for d in conectando falla elegir; do
  adb shell am force-stop $AUTO; open --es demo $d --ez noche true; shot $d
done
adb shell am force-stop $AUTO; open --es demo conectando --ez noche false; shot conectando-dia
adb shell setprop log.tag.b180demo INFO

# Ajustes corta la conexión: al volver tiene que arrancar sola de nuevo.
adb shell am force-stop $AUTO; open; sleep 3
adb shell input tap 933 96; check "se abren los Ajustes" top "SettingsActivity"
# Atrás solo mientras se vea Ajustes: uno de más cierra la conexión.
sleep 2; for k in 1 2 3 4; do top "SettingsActivity" || break; adb shell input keyevent KEYCODE_BACK; sleep 2; done; sleep 3
check "al cerrar Ajustes vuelve a la conexión" top "$AUTO/.ConectarActivity"

# El servicio de conexión arranca y anota, aunque acá no haya Bluetooth.
adb shell am force-stop $AUTO; open; sleep 2
adb shell am start-foreground-service -n $AUTO/com.andrerinas.openheadunit.aap.AapService -a com.andrerinas.openheadunit.ACTION_NATIVE_AA_POKE --es extra_mac 00:00:00:00:00:01 --ez extra_explicit_pick true
sleep 12
check "el servicio queda corriendo" sh -c "adb shell dumpsys activity services $AUTO | grep -q AapService"
adb shell "ls -la /sdcard/Android/data/$AUTO/files/" >> "$TXT"
check "deja registro para el reporte" sh -c "adb shell ls /sdcard/Android/data/$AUTO/files/ | grep -q OHU_Log"
# El reloj del estéreo salta para atrás (el emulador lo corrige solo, así que se simula con registros
# de una fecha futura): el nuevo tiene que quedar último por nombre.
D=/sdcard/Android/data/$AUTO/files
adb shell "echo x > $D/OHU_Log_20991231_000000_000.txt; echo x > $D/OHU_Log_N000050_20991231_000000_000.txt"
adb shell am force-stop $AUTO; open; sleep 5
NEW=$(adb shell ls $D/ | grep OHU_Log | sort | tail -1 | tr -d '\r'); echo "      $NEW" >> "$TXT"
case "$NEW" in OHU_Log_N000051_20[0-8]*) ok "con el reloj atrasado el registro nuevo queda último";; *) bad "con el reloj atrasado el registro nuevo queda último";; esac
adb shell rm "$D/OHU_Log*2099*"
adb shell "cat /sdcard/Android/data/$AUTO/files/OHU_Log*" | tail -150 > "$OUT/auto-registro.txt"
adb shell am start -n $AUTO/com.andrerinas.openheadunit.main.MainActivity; sleep 5; shot avanzado
check "sin asistente de bienvenida" sh -c "! adb shell dumpsys activity activities | grep mResumedActivity | grep -q Onboarding"

adb logcat -d > /tmp/auto-logcat.txt
if grep -A12 "FATAL EXCEPTION" /tmp/auto-logcat.txt > "$OUT/auto-cierres.txt"; then bad "sin cierres inesperados"; else ok "sin cierres inesperados"; fi
adb shell pidof $AUTO | xargs -I{} grep " {} " /tmp/auto-logcat.txt | tail -200 >> "$OUT/auto-registro.txt"
cat "$TXT"
