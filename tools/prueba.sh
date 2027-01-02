#!/usr/bin/env bash
# Uso: prueba.sh <launcher.apk> <celular.apk> <carpeta> [viaje]
# Con «viaje» prueba solo el viaje, la llamada y la ubicación al apagar.
# Prueba las dos apps conectadas en el mismo emulador (en la versión de prueba, sin Bluetooth, se
# hablan por la red interna). Deja el resultado en prueba.txt y capturas prueba-*.png.
set -x
mkdir -p "$3"
OUT="$3"
CAR=com.jsolaresc.launcher
TEL=com.jsolaresc.celular
TXT="$OUT/prueba.txt"
: > "$TXT"
ok() { echo "OK    $1" >> "$TXT"; }
bad() { echo "FALLA $1" >> "$TXT"; }
# check <nombre> <comando…>: reintenta hasta 90 s.
check() {
  local name="$1"; shift
  for i in $(seq 30); do if "$@" >/dev/null 2>&1; then ok "$name"; return 0; fi; sleep 3; done
  bad "$name"; return 1
}
cat_in() { adb shell "cat /data/data/$1 2>/dev/null"; }
has() { cat_in "$1" | grep -q -- "$2"; }
shot() { adb exec-out screencap -p > "$OUT/prueba-$1.png"; }
# Con textos que se deslizan, uiautomator a veces no logra leer la pantalla: se reintenta.
dump() {
  for k in 1 2 3 4 5; do
    adb shell rm -f /sdcard/ui.xml
    adb shell uiautomator dump /sdcard/ui.xml
    adb shell cat /sdcard/ui.xml > /tmp/ui.xml 2>/dev/null
    grep -q '<node' /tmp/ui.xml && return 0
  done
  return 1
}
# tap <texto>: toca el elemento que tiene ese texto (sin mayúsculas/minúsculas).
tap() {
  dump
  local xy
  xy=$(python3 - "$1" <<'P'
import re,sys,html
t=sys.argv[1].lower()
for n in re.findall(r'<node [^>]*>', open('/tmp/ui.xml',encoding='utf-8').read()):
    m=html.unescape(re.search(r' text="([^"]*)"',n).group(1)).lower()
    if m==t or (t.endswith('*') and m.startswith(t[:-1])):
        a=list(map(int,re.findall(r'\d+',re.search(r'bounds="([^"]*)"',n).group(1))))
        print((a[0]+a[2])//2,(a[1]+a[3])//2); break
P
)
  [ -n "$xy" ] && adb shell input tap $xy
}
# El emulador no deja pasar de 1200 de alto.
phone() { adb shell wm size 600x1200; adb shell wm density 240; sleep 2; }
car() { adb shell wm size 1024x600; adb shell wm density 240; sleep 2; }

adb root; sleep 3; adb wait-for-device
adb shell settings put system screen_off_timeout 1800000
adb shell svc power stayon true
adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard

# --- Cambio de clave: la firmada con la nueva entra encima de la vieja, y no al revés.
adb uninstall $TEL
adb install celular-vieja.apk
if adb install -r celular-nueva.apk; then ok "clave nueva encima de la vieja sin desinstalar"; else bad "clave nueva encima de la vieja"; fi
if adb install -r celular-vieja.apk; then bad "la clave vieja todavía puede reemplazar a la nueva"; else ok "la clave vieja ya no puede reemplazarla"; fi
adb uninstall $TEL

adb install -r -g "$1"
adb install -r -g "$2"
for p in ACCESS_FINE_LOCATION ACCESS_COARSE_LOCATION READ_EXTERNAL_STORAGE WRITE_EXTERNAL_STORAGE; do adb shell pm grant $CAR android.permission.$p; done
adb shell appops set $CAR REQUEST_INSTALL_PACKAGES allow
adb shell appops set $TEL REQUEST_INSTALL_PACKAGES allow
adb shell cmd notification allow_listener $TEL/$TEL.MapsListener
car
adb shell am force-stop $CAR
# Le faltan 980 km para el service, y un viaje de ayer hecho sin el celular que quedó abierto al apagar.
AYER=$(( ($(date +%s) - 86400) * 1000 ))
U=$(adb shell stat -c %U /data/data/$CAR | tr -d '\r')
pref() { # pref <nombre>: deja /tmp/p.xml como ajuste del estéreo
  adb push /tmp/p.xml /data/local/tmp/p.xml
  adb shell "mkdir -p /data/data/$CAR/shared_prefs && cat /data/local/tmp/p.xml > /data/data/$CAR/shared_prefs/$1.xml && chown -R $U:$U /data/data/$CAR/shared_prefs && chmod 771 /data/data/$CAR/shared_prefs && restorecon -R /data/data/$CAR/shared_prefs"
}
echo '<?xml version="1.0" encoding="utf-8" standalone="yes" ?><map><float name="total_m" value="9020000.0" /></map>' > /tmp/p.xml; pref trip
echo "<?xml version=\"1.0\" encoding=\"utf-8\" standalone=\"yes\" ?><map><string name=\"t\">{&quot;s&quot;:$AYER,&quot;e&quot;:$((AYER + 1200000)),&quot;m&quot;:7300,&quot;lat&quot;:-34.6201,&quot;lon&quot;:-58.4401,&quot;lat2&quot;:-34.6037,&quot;lon2&quot;:-58.3816}</string></map>" > /tmp/p.xml; pref trip_open
# Su recorrido, con el final cortado (se apagó escribiendo), y otro que hizo solo el celular.
sub() { # sub <paquete> <carpeta> <nombre>: deja /tmp/f ahí
  local u; u=$(adb shell stat -c %U /data/data/$1 | tr -d '\r')
  adb push /tmp/f /data/local/tmp/f
  adb shell "mkdir -p /data/data/$1/files/$2 && cat /data/local/tmp/f > /data/data/$1/files/$2/$3 && chown -R $u:$u /data/data/$1/files && restorecon -R /data/data/$1/files"
}
python3 - > /tmp/f <<'P'
import re
exec(re.search(r"def polyline.*?return out\n", open("tools/datos_ejemplo.py").read(), re.S).group(0))
print(polyline([(-34.6201, -58.4401), (-34.6150, -58.4300), (-34.6160, -58.4100), (-34.6080, -58.3950), (-34.6040, -58.3900)]) + "~", end="")
P
sub $CAR recorridos abierto.txt
ANTES=$((AYER - 86400000))
echo "{\"start\":$ANTES,\"end\":$((ANTES + 900000)),\"km\":4.4,\"pts\":[[-34.6201,-58.4401],[-34.6250,-58.4450],[-34.6240,-58.4550],[-34.6290,-58.4636]]}" > /tmp/f
sub $TEL viajes $ANTES.json
adb shell am start -W -n $CAR/.MainActivity
sleep 6
adb emu geo fix -58.4373 -34.6118 10 8 0
phone
adb shell am start -W -n $TEL/.MainActivity
check "se conectan" has "$TEL/shared_prefs/celular.xml" stereo_version
check "km del auto en el celular" has "$TEL/shared_prefs/celular.xml" car_stats
check "lista de destinos del estéreo" has "$TEL/shared_prefs/destinos.xml" base
sleep 4
shot celular-1
# --- Service y viajes entre las dos apps.
check "el viaje sin celular queda en el estéreo" has "$CAR/shared_prefs/trips.xml" 7.3
check "y llega al celular" has "$TEL/files/viajes/$AYER.json" 7.3
recorrido() { [ "$(adb shell "cat /data/data/$TEL/files/viajes/$AYER.json" | grep -o '\],\[' | wc -l)" -ge 4 ]; }
check "con el recorrido completo" recorrido
check "el recorrido del celular llega al estéreo" has "$CAR/files/recorridos/$ANTES.txt" .
adb shell am start -W -n $CAR/.TripActivity --el start $AYER; sleep 4; shot viaje-estereo
avisa() { adb shell dumpsys notification --noredact | grep -q "Faltan 980 km para el service"; }
check "aviso de service a los 1.000 km" avisa
adb shell am start -W -n $TEL/.ServiceActivity; sleep 2; shot service
tap "10000"; sleep 1
adb shell input keyevent KEYCODE_MOVE_END; for i in 1 2 3 4 5; do adb shell input keyevent KEYCODE_DEL; done
adb shell input text 12000; sleep 1; adb shell input keyevent KEYCODE_BACK; sleep 1; shot service-editado
tap "Guardar"
check "service editado en el celular llega al estéreo" has "$CAR/shared_prefs/trip.xml" 'service_every_km" value="12000"'
check "sin cambiar los km hechos" has "$CAR/shared_prefs/trip.xml" 'service_at_km" value="0.0"'
confirmado() { ! has "$TEL/shared_prefs/service.xml" 'name="id"'; }
check "service: el estéreo confirma" confirmado
# Borrado en el celular: se va también del estéreo y no vuelve.
adb shell am start -W -n $TEL/.TripActivity --el id $AYER; sleep 3; tap "Borrar viaje"; sleep 2; tap "Borrar"
borrado() { ! has "$CAR/shared_prefs/trips.xml" 'quot;km&quot;:7\.3'; }
check "viaje borrado en el celular se borra en el estéreo" borrado
sinarchivo() { ! has "$CAR/files/recorridos/$AYER.txt" .; }
check "y su recorrido también" sinarchivo
adb shell am start -W -n $TEL/.MainActivity; sleep 2
adb shell input swipe 300 1000 300 200 400; sleep 2
shot celular-2

rep() { adb shell "ls /data/data/$TEL/files/reportes" | grep -q "$1"; }
if [ "$4" != viaje ]; then
# --- Destinos editados sin conexión: llegan al estéreo y dejan de estar pendientes.
adb shell am force-stop $TEL
cat > /tmp/destinos.xml <<'X'
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map><string name="base">[]</string><string name="mine">[{"name":"Casa","lat":-34.6201,"lon":-58.4401},{"name":"Trabajo","lat":-34.6037,"lon":-58.3816,"routes":[{"name":"Ruta guardada","via":[[-34.6150,-58.4200],[-34.6090,-58.4000]]},{"name":"Desde Lejos","via":[[-34.7,-58.4]],"from":[-34.8,-58.3]}]}]</string></map>
X
adb push /tmp/destinos.xml /data/local/tmp/d.xml
adb shell "cat /data/local/tmp/d.xml > /data/data/$TEL/shared_prefs/destinos.xml"
adb shell cmd notification allow_listener $TEL/$TEL.MapsListener
adb shell am start -W -n $TEL/.PlacesActivity || adb shell am start -W -n $TEL/.MainActivity
adb shell am start -W -n $TEL/.MainActivity
check "destinos del celular al estéreo" has "$CAR/shared_prefs/places.xml" Trabajo
nopending() { ! has "$TEL/shared_prefs/destinos.xml" 'name="mine"'; }
check "destinos: el estéreo confirma" nopending
sleep 3
adb shell am start -W -n $TEL/.PlacesActivity; sleep 2; shot destinos
tap "Trabajo"; sleep 1; shot destino-opciones; adb shell input keyevent BACK
# Ruta nueva desde un link de Google Maps con dos paradas.
tap "Casa"; sleep 1; tap "Pegar link de una ruta"; sleep 1
adb shell "input text 'https://www.google.com/maps/dir/?api=1&destination=-34.62,-58.44&waypoints=-34.609,-58.4%7C-34.615,-58.42'"; sleep 1
tap "Listo"; sleep 3; tap "Saliendo de Trabajo"; sleep 2; shot destinos-con-ruta
check "ruta desde un link de Maps llega al estéreo" has "$CAR/shared_prefs/places.xml" "Desde Trabajo"
# --- Ruta guardada: se elige en el estéreo, el celular navega por sus puntos y descarta los que ya pasó.
check "ruta guardada llega al estéreo" has "$CAR/shared_prefs/places.xml" "Ruta guardada"
car
adb shell am start -W -n $CAR/.MainActivity; sleep 4
tap "Más tarde"; sleep 1
tap "Trabajo"; sleep 2; shot ruta-elegir
dump; grep -q "Mejor ruta" /tmp/ui.xml && ok "ofrece mejor ruta" || bad "ofrece mejor ruta"
grep -q "Desde Lejos" /tmp/ui.xml && bad "ofrece una ruta de otro lugar" || ok "no ofrece la ruta de otro lugar"
tap "Ruta guardada"
via() { [ "$(adb shell "cat /data/data/$TEL/shared_prefs/celular.xml" | grep dest_via | grep -o -- '-34\.6' | wc -l)" = "$1" ]; }
check "el celular navega por los 2 puntos" via 2
avisa_nav() { adb shell dumpsys notification --noredact | grep -q "Navegar a Trabajo"; }
check "y abre Google Maps (aviso)" avisa_nav
sleep 8; adb shell am start -W -n $CAR/.MainActivity; sleep 3; shot ruta-linea
for i in 0 1 2 3 4; do adb emu geo fix $(python3 -c "print(-58.4203+0.0001*$i, -34.6150)") 10 8 10; sleep 3; done
check "descarta el punto que ya pasó" via 1
tap "Trabajo"; sleep 2; tap "Mejor ruta"
check "mejor ruta va sin puntos" via 0
phone
adb shell am start -W -n $TEL/.ChecksActivity; sleep 2; shot permisos

# --- Reporte pedido y reporte de corte.
adb shell am start -W -n $TEL/.ReportsActivity; sleep 2
tap "Pedir reporte al estéreo"
check "reporte por la conexión" rep 'reporte-20'
sleep 1; shot reportes
adb shell "cat /data/data/$TEL/files/reportes/reporte-20*" > "$OUT/prueba-reporte.txt"
grep -q "la pasó el celular" "$OUT/prueba-reporte.txt" && ok "hora del celular" || bad "hora del celular"
grep -q "== Eventos recientes ==" "$OUT/prueba-reporte.txt" && ok "reporte completo" || bad "reporte completo"

fi

# --- Un viaje, y al apagar el auto queda la ubicación.
car
adb shell am start -W -n $CAR/.MainActivity
for i in $(seq 0 32); do
  adb emu geo fix $(python3 -c "print(-58.4373+0.0004*$i, -34.6118-0.0002*$i)") 10 8 20
  sleep 2
done
shot estereo
# Llamada mientras anda.
adb emu gsm call 1155551234
sleep 5
# En el emulador el teléfono y el estéreo son la misma pantalla: la llamada tapa el launcher.
adb shell settings put global heads_up_notifications_enabled 0
adb shell am start -W -n $CAR/.MainActivity
sleep 4; shot llamada
dump; grep -q "Llamada entrante" /tmp/ui.xml && ok "llamada en el estéreo" || bad "llamada en el estéreo"
tap "Atender"; sleep 4; adb shell dumpsys notification --noredact | grep -A25 "pkg=com.*dialer" | head -60; adb shell am start -W -n $CAR/.MainActivity; sleep 3; shot llamada-atendida
adb emu gsm list > /tmp/gsm.txt; cat /tmp/gsm.txt; grep -q active /tmp/gsm.txt && ok "atender desde el estéreo" || bad "atender desde el estéreo"
tap "Cortar"; sleep 4
adb emu gsm list | grep -q 1155551234 && bad "cortar desde el estéreo" || ok "cortar desde el estéreo"
adb emu gsm cancel 1155551234
# Corte de música simulado.
adb shell am force-stop $CAR
adb shell am start -W -n $CAR/.MainActivity --ez demo true --ez demo_sound true
sleep 9; shot corte
check "reporte del corte llega solo" rep corte || {
  adb shell "ls -la /data/data/$CAR/files/reportes /data/data/$TEL/files/reportes"
  adb shell "run-as $CAR ls -la files"; adb logcat -d -t 1500 | grep -iE "jsolaresc|AndroidRuntime|System.err" | tail -80
}
adb shell am force-stop $CAR
trip() { adb shell "ls /data/data/$TEL/files/viajes" | grep -q json; }
check "viaje guardado al apagar" trip
check "viaje abierto en el estéreo" has "$CAR/shared_prefs/trip_open.xml" lat2
check "y su recorrido" has "$CAR/files/recorridos/abierto.txt" .
check "ubicación del auto al apagar" has "$TEL/shared_prefs/celular.xml" park_lat
phone
adb shell am start -W -n $TEL/.TripsActivity; sleep 3; shot viajes
tap "Viaje" ; sleep 1
ID=$(adb shell "ls /data/data/$TEL/files/viajes" | head -1 | tr -dc 0-9)
adb shell am start -W -n $TEL/.TripActivity --el id "$ID"; sleep 8; shot viaje
adb shell am start -W -n $TEL/.MainActivity; sleep 4; shot celular-estacionado

[ "$4" = viaje ] && { adb logcat -d -b crash > "$OUT/prueba-crash.txt"; cat "$TXT"; exit 0; }

# --- Versión del launcher llevada por el celular (la publicada de verdad).
car
adb shell am start -W -n $CAR/.MainActivity
full() { adb shell "ls /data/data/$CAR/files/apk-celular" | grep -q completa; }
for i in 1 2; do check "versión del estéreo pasada por el celular" full && break; done
sleep 18; shot version-nueva
adb shell "cat /data/data/$TEL/files/para-el-estereo/oferta.json" >> "$TXT"

# --- Tres cierres seguidos: pantalla de rescate y volver a la anterior.
V=$(adb shell dumpsys package $CAR | grep -m1 versionName | tr -dc '0-9.')
C=$(adb shell dumpsys package $CAR | grep -m1 versionCode | sed 's/.*versionCode=\([0-9]*\).*/\1/')
adb shell am force-stop $CAR
adb push anterior.apk /data/local/tmp/a.apk
U=$(adb shell stat -c %U /data/data/$CAR/files | tr -d '\r')
adb shell "mkdir -p /data/data/$CAR/files/anterior && cat /data/local/tmp/a.apk > /data/data/$CAR/files/anterior/$C.apk && chown -R $U:$U /data/data/$CAR/files/anterior && restorecon -R /data/data/$CAR/files/anterior"
echo "<?xml version='1.0' encoding='utf-8' standalone='yes' ?><map><string name=\"version\">$V</string><int name=\"n\" value=\"3\" /></map>" > /tmp/r.xml
adb push /tmp/r.xml /data/local/tmp/r.xml
adb shell "cat /data/local/tmp/r.xml > /data/data/$CAR/shared_prefs/rescate.xml && chown $U:$U /data/data/$CAR/shared_prefs/rescate.xml && restorecon /data/data/$CAR/shared_prefs/rescate.xml"
adb shell am start -W -n $CAR/.MainActivity; sleep 3; shot rescate
tap "Volver a la*"; sleep 6; shot rescate-instalar
tap "Install"; tap "Update"; tap "Instalar"; tap "Actualizar"
older() { [ "$(adb shell dumpsys package $CAR | grep -m1 versionName | tr -dc '0-9.')" != "$V" ]; }
check "vuelve a la versión anterior" older
has "$CAR/shared_prefs/places.xml" Trabajo && ok "volver no pierde los destinos" || bad "volver no pierde los destinos"
adb shell dumpsys package $CAR | grep -m2 -E 'versionName|versionCode' >> "$TXT"

# --- La app del celular se actualiza sola.
phone
adb shell am start -W -n $TEL/.MainActivity; sleep 2
adb shell input swipe 300 1050 300 100 300; sleep 2
tap "Buscar actualización"; sleep 15; shot actualizar-celular
tap "Install"; tap "Update"; tap "Instalar"; tap "Actualizar"
new() { adb shell dumpsys package $TEL | grep -m1 versionCode | grep -q "versionCode=$(git tag -l 'build-*' | sed 's/build-//' | sort -n | tail -1) "; }
check "la app del celular se actualiza" new

adb logcat -d -b crash > "$OUT/prueba-crash.txt"
cat "$TXT"
exit 0
