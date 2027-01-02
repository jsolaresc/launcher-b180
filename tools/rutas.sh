#!/usr/bin/env bash
# Uso: rutas.sh <celular.apk> <carpeta>
# Arma una ruta en el mapa de la app del celular (lugares públicos de ejemplo): baja las calles,
# las escribe, arrastra puntos, toca el mapa, guarda y vuelve a abrir. Necesita -skin 1080x2340.
set -x
OUT="$2"; mkdir -p "$OUT"
TEL=com.jsolaresc.celular
R="$OUT/rutas.txt"; : > "$R"
ok() { echo "OK   $1" | tee -a "$R"; }
bad() { echo "MAL  $1" | tee -a "$R"; }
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
import re, sys, html
for n in re.findall(r'<node[^>]*>', open('/tmp/ui.xml', encoding='utf-8').read()):
    m = re.search(r' text="([^"]*)"', n)
    if m and html.unescape(m.group(1)).lower() == sys.argv[1].lower():
        a = list(map(int, re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', n).groups()))
        print((a[0] + a[2]) // 2, (a[1] + a[3]) // 2)
        break
P
)
  [ -n "$xy" ] && adb shell input tap $xy || bad "no está «$1»"
  sleep 2
}
sees() { dump; grep -q "$1" /tmp/ui.xml; }
check() { local n="$1"; shift; if "$@"; then ok "$n"; else bad "$n"; fi; }
# Centro de los círculos blancos del mapa: grandes (paradas) o chicos (medio de un tramo).
dots() { python3 - "$OUT/$1.png" "$2" <<'P'
import sys
from PIL import Image
im = Image.open(sys.argv[1]).convert('RGB'); w, h = im.size; px = im.load()
white = {(x, y) for y in range(330, int(h * .62), 2) for x in range(0, w, 2) if min(px[x, y]) > 245}
out = []
while white:
    todo = [white.pop()]; g = []
    while todo:
        x, y = todo.pop(); g.append((x, y))
        for d in ((2, 0), (-2, 0), (0, 2), (0, -2)):
            q = (x + d[0], y + d[1])
            if q in white: white.remove(q); todo.append(q)
    xs = [a for a, _ in g]; ys = [b for _, b in g]; a, b = max(xs) - min(xs), max(ys) - min(ys)
    if abs(a - b) > 6: continue
    inside = px[(max(xs) + min(xs)) // 2, (max(ys) + min(ys)) // 2]
    big = 56 <= a <= 74
    small = 26 <= a <= 38 and inside[2] > 200 and inside[0] < 60
    if (sys.argv[2] == 'grandes' and big and len(g) > 500) or (sys.argv[2] == 'chicos' and small):
        out.append(((max(xs) + min(xs)) // 2, (max(ys) + min(ys)) // 2))
print('\n'.join('%d %d' % p for p in sorted(out)))
P
}
rows() { dump > /dev/null; grep -o 'content-desc="Quitar [^"]*"' /tmp/ui.xml | wc -l; }

adb wait-for-device; adb root; sleep 3; adb wait-for-device
adb shell wm size reset; adb shell wm density 440
adb shell settings put system screen_off_timeout 1800000; adb shell svc power stayon true
adb shell input keyevent KEYCODE_WAKEUP; adb shell wm dismiss-keyguard
adb install -r -g "$1"
cat > /tmp/destinos.xml <<'X'
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map><string name="base">[{"name":"Obelisco","lat":-34.60374,"lon":-58.38157},{"name":"Parque Centenario","lat":-34.60640,"lon":-58.43570}]</string></map>
X
U=$(adb shell stat -c %U /data/data/$TEL | tr -d '\r')
adb push /tmp/destinos.xml /data/local/tmp/d.xml
adb shell "mkdir -p /data/data/$TEL/shared_prefs; cp /data/local/tmp/d.xml /data/data/$TEL/shared_prefs/destinos.xml; chown -R $U:$U /data/data/$TEL/shared_prefs; restorecon -R /data/data/$TEL"

adb shell am start -W -n $TEL/.PlacesActivity; sleep 2
tap "Parque Centenario"; snap r-01-opciones
tap "Armar ruta en el mapa"; snap r-02-bajando
# El emulador arranca con datos móviles: ahí no tiene que bajar nada.
for i in $(seq 40); do sees "Tocá las calles" && break; grep -q -i 'text="Reintentar"' /tmp/ui.xml && tap "Reintentar"; sleep 3; done
check "baja y abre el mapa de calles" sees "Tocá las calles"
sleep 2; snap r-03-vacia

tap "Escribir las calles"; adb shell input text 'Av.%sCorrientes,Callao,Av.%sCordoba,Estado%sde%sIsrael'; sleep 1
tap "Listo"; sleep 4; snap r-04-calles
check "pone las cuatro calles" [ "$(rows)" -ge 3 ]
check "entiende sin acentos" sees "Av. Córdoba"
check "calcula los km" sees " km"

P=$(dots r-04-calles grandes | sed -n 2p); echo "parada: $P" >> "$R"
set -- $P; adb shell input swipe $1 $2 $(($1 + 60)) $(($2 + 220)) 1200; sleep 3; snap r-05-parada-arrastrada
cmp -s "$OUT/r-04-calles.png" "$OUT/r-05-parada-arrastrada.png" && bad "arrastrar una parada" || ok "arrastrar una parada"
tap "Deshacer"; sleep 2; snap r-06-deshecho

P=$(dots r-06-deshecho chicos | sed -n 1p); echo "medio: $P" >> "$R"
set -- $P; adb shell input swipe $1 $2 $(($1 + 40)) $(($2 - 160)) 1200; sleep 3; snap r-07-linea-arrastrada
dump; check "arrastrar la línea agrega un punto" grep -q 'text="5"' /tmp/ui.xml
tap "Deshacer"
adb shell input tap 800 560; sleep 3; snap r-08-toque
dump; check "tocar una calle la agrega" grep -q 'text="5"' /tmp/ui.xml
tap "Deshacer"

tap "Escribir otra calle"; adb shell input text 'San%sMartin'; tap "Listo"; sleep 2; snap r-09-cual
check "pregunta cuál San Martín" sees "cerca de"
adb shell input keyevent BACK; sleep 1

tap "Listo"; sleep 4; snap r-10-guardar
check "pasa a guardar" sees "Ofrecerla siempre"
tap "Solo saliendo de Obelisco"; snap r-11-saliendo
tap "Guardar"; sleep 2; snap r-12-lista
adb shell cat /data/data/$TEL/shared_prefs/destinos.xml | tee -a "$R" > /tmp/d.txt
check "queda guardada con su salida" grep -q 'Desde Obelisco.*from' /tmp/d.txt
N=$(python3 -c "
import re,html,json
s=re.search(r'name=\"mine\">(.*?)</string>',open('/tmp/d.txt').read(),re.S)
print(len(json.loads(html.unescape(s.group(1)))[1]['routes'][0]['via']) if s else 0)")
check "entre 4 y 9 puntos ($N)" [ "$N" -ge 4 -a "$N" -le 9 ]

tap "Parque Centenario"; snap r-13-opciones
tap "Cambiar ruta «Desde Obelisco»"; sleep 6; snap r-14-cambiar
check "vuelve a abrir con sus puntos" [ "$(rows)" -ge 3 ]
adb shell dumpsys meminfo $TEL | grep -E "TOTAL|Java Heap" | tee -a "$R"
adb logcat -d -b crash > "$OUT/crash.txt"
[ -s "$OUT/crash.txt" ] && bad "sin cierres inesperados" || ok "sin cierres inesperados"
exit 0
