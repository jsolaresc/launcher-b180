#!/usr/bin/env python3
"""Prueba del mapa del inicio en el emulador: maneja por calles reales haciendo de celular.

Uso: mapa.py <launcher.apk> <carpeta>
Manda posiciones, un recorrido que NO coincide con las indicaciones y las indicaciones de Maps, y mira
que el launcher pida la corrección, ponga la flecha, no superponga carteles y siga al auto con el zoom
cambiado. Deja el resultado en mapa.txt y capturas mapa-*.png.
"""
import base64, json, math, os, re, socket, struct, subprocess, sys, threading, time, urllib.request, zlib

APK, OUT = sys.argv[1], sys.argv[2]
CAR = "com.jsolaresc.launcher"
DB = "https://github.com/jsolaresc/launcher-b180/releases/download/mapa-amba/calles-amba.sqlite"
os.makedirs(OUT, exist_ok=True)
T = json.load(open(os.path.join(os.path.dirname(__file__), "mapa-prueba.json")))
C, E1, E2 = T["camino"], T["esquina1"], T["esquina2"]
results = []


def ok(name, good, note=""):
    results.append(f"{'OK   ' if good else 'FALLA'} {name}{' · ' + note if note else ''}")
    print(results[-1], flush=True)


def adb(*a, **k):
    return subprocess.run(["adb", *a], capture_output=True, **k).stdout


def sh(cmd):
    return adb("shell", cmd).decode(errors="replace")


def shot(name):
    open(f"{OUT}/mapa-{name}.png", "wb").write(adb("exec-out", "screencap", "-p"))


def ui():
    """id → caja en pantalla de lo que se ve. Con el mapa en movimiento, uiautomator no logra leer."""
    out, stack = {}, []
    for line in sh("dumpsys activity top").split("View Hierarchy:")[-1].splitlines():
        m = re.match(r"( *)\S+\{\w+ (\S)\S* \S+ (-?\d+),(-?\d+)-(-?\d+),(-?\d+)(?: #\w+ [\w.]+:id/(\w+))?", line)
        if not m:
            continue
        depth = len(m[1])
        while stack and stack[-1][0] >= depth:
            stack.pop()
        _, x, y, seen = stack[-1] if stack else (0, 0, 0, True)
        l, t, r, bt = (int(m[k]) for k in range(3, 7))
        seen = seen and m[2] == "V"
        stack.append((depth, x + l, y + t, seen))
        if m[7] and seen and r > l and bt > t:
            out[m[7]] = (x + l, y + t, x + r, y + bt)
    return out


def dist(a, b):
    return math.hypot((b[1] - a[1]) * 111320 * math.cos(math.radians(a[0])), (b[0] - a[0]) * 110540)


def heading(a, b):
    return math.degrees(math.atan2((b[1] - a[1]) * math.cos(math.radians(a[0])), b[0] - a[0])) % 360


def polyline(pts):
    out, la, lo = "", 0, 0
    for p in pts:
        for v, prev in ((round(p[0] * 1e5), la), (round(p[1] * 1e5), lo)):
            d = v - prev
            d = ~(d << 1) if d < 0 else d << 1
            while d >= 0x20:
                out += chr((0x20 | (d & 0x1F)) + 63)
                d >>= 5
            out += chr(d + 63)
        la, lo = round(p[0] * 1e5), round(p[1] * 1e5)
    return out


def ahead(a, b, m):
    """Seguir derecho m metros después de b."""
    k = m / dist(a, b)
    return [b[0] + (b[0] - a[0]) * k, b[1] + (b[1] - a[1]) * k]


def png():
    """Una flecha cualquiera (triángulo blanco), como la que manda el celular."""
    n = 64
    raw = b"".join(b"\0" + b"".join(b"\xff\xff\xff\xff" if abs(x - n // 2) < y // 2 else b"\0\0\0\0" for x in range(n)) for y in range(n))
    part = lambda t, d: struct.pack(">I", len(d)) + t + d + struct.pack(">I", zlib.crc32(t + d))
    return base64.b64encode(b"\x89PNG\r\n\x1a\n" + part(b"IHDR", struct.pack(">IIBBBBB", n, n, 8, 6, 0, 0, 0)) + part(b"IDAT", zlib.compress(raw)) + part(b"IEND", b"")).decode()


# ---------- Preparar ----------
adb("root"); time.sleep(3); adb("wait-for-device")
sh("settings put system screen_off_timeout 1800000; svc power stayon true; input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard; settings put secure location_mode 0; settings put global heads_up_notifications_enabled 0")
adb("install", "-r", "-g", APK)
sh(f"pm grant {CAR} android.permission.ACCESS_FINE_LOCATION")
urllib.request.urlretrieve(DB, "/tmp/calles.db")
adb("push", "/tmp/calles.db", "/data/local/tmp/calles.db")
U = sh(f"stat -c %U /data/data/{CAR}").strip()
sh(f"mkdir -p /data/data/{CAR}/files; cat /data/local/tmp/calles.db > /data/data/{CAR}/files/calles.db; chown -R {U}:{U} /data/data/{CAR}/files; restorecon -R /data/data/{CAR}/files")
adb("forward", "tcp:18180", "tcp:18180")
sh(f"am start -W -n {CAR}/.MainActivity --ez demo true --es demo_style mercedes")
time.sleep(10)
lost = False
s = socket.create_connection(("127.0.0.1", 18180))
got = []


def send(**m):
    s.sendall((json.dumps(m) + "\n").encode())


def reader():
    for line in s.makefile(encoding="utf-8"):
        m = json.loads(line)
        got.append(m)
        if m.get("t") == "dest":
            # El recorrido entero, desde el auto hasta después del segundo giro.
            k = next(i for i in range(len(cum)) if cum[i] > pos)
            pts = [at(pos)[0]] + C[k:] + [ahead(C[-2], C[-1], 600)]
            send(t="route", name=m["name"], pts=polyline(pts), dur=600, dest=pts[-1])
        # Sin destino, el celular no contesta.
        if m.get("t") == "reroute" and not lost:
            answer(m)


def answer(m):
    """El recorrido desde el punto pedido; el primero, mal en la segunda esquina."""
    p = [m["lat"], m["lon"]]
    if len([g for g in got if g.get("t") == "reroute"]) == 1:
        k = min(range(E1, E2), key=lambda i: dist(C[i], p))
        pts = [p] + C[k + 1:E2 + 1] + [ahead(C[E2 - 1], C[E2], 700)]
    else:
        k = min(range(E2, len(C)), key=lambda i: dist(C[i], p))
        pts = [p] + C[k + 1:] + [ahead(C[-2], C[-1], 600)]
    send(t="route", name="Prueba", pts=polyline(pts), dur=600, dest=pts[-1])


threading.Thread(target=reader, daemon=True).start()
send(t="time", ms=int(time.time() * 1000))
send(t="places_set", rutas=True, items=[dict(name=n, lat=C[-1][0], lon=C[-1][1]) for n in ("Casa", "Trabajo", "Gimnasio", "Club", "Taller")])

# ---------- Manejar ----------
cum = [0.0]
for a, b in zip(C, C[1:]):
    cum.append(cum[-1] + dist(a, b))
pos, moving, icon_sent, nav_on = 0.0, True, False, True
SPEED = 11.0


def at(m):
    i = max(k for k in range(len(cum) - 1) if cum[k] <= m)
    f = (m - cum[i]) / (cum[i + 1] - cum[i])
    return [C[i][0] + (C[i + 1][0] - C[i][0]) * f, C[i][1] + (C[i + 1][1] - C[i][1]) * f], heading(C[i], C[i + 1])


def drive():
    global pos, icon_sent
    last = ""
    while True:
        p, b = at(min(pos, cum[-1] - 1))
        send(t="phone_pos", lat=p[0], lon=p[1], acc=5, speed=SPEED if moving else 0.0, bearing=b)
        first = pos < cum[E1]
        side, street = T["gira1"] if first else T["gira2"]
        left = cum[E1 if first else E2] - pos
        if nav_on and left > 0:
            title = f"{max(10, round(left / 50) * 50 if left > 300 else round(left / 10) * 10)} m"
            if title != last:
                last = title
                m = dict(t="nav", title=title, text=f"Gira a la {side} en {street.replace('Avenida', 'Av.')}", sub="12 min · 4,2 km · Llegada: 18:40")
                # Llegando al giro, Maps deja de mandar los metros.
                if left <= 100:
                    m.update(title=f" · Gira a la {side} con dirección a {street.replace('Avenida', 'Av.')}", text="")
                # La primera indicación trae la flecha una sola vez; la segunda, nunca.
                if first and not icon_sent:
                    m["icon"] = png(); icon_sent = True
                elif first:
                    m["same_icon"] = True
                send(**m)
        time.sleep(1)
        if moving:
            pos += SPEED


# El recorrido inicial dobla para el otro lado en la primera esquina.
wrong = C[:E1 + 1] + [ahead(C[E1 + 3], C[E1], 700)]
send(t="route", name="Prueba", pts=polyline(wrong), dur=600, dest=wrong[-1])
threading.Thread(target=drive, daemon=True).start()


def until(m):
    global moving
    moving = True
    end = time.time() + 150
    while pos < m:
        if time.time() > end:
            sys.exit("se cortó la conexión con el launcher")
        time.sleep(0.2)


def reroutes():
    return [g for g in got if g.get("t") == "reroute"]


def crosses(a, b):
    return a[0] < b[2] and b[0] < a[2] and a[1] < b[3] and b[1] < a[3]


time.sleep(6)
shot("1-navegando")
r = reroutes()
want = at(cum[E1] + 60)[0]
ok("pide el recorrido que dice Maps", len(r) == 1 and dist([r[0]["lat"], r[0]["lon"]], want) < 40, f"{len(r)} pedidos" + (f", a {dist([r[0]['lat'], r[0]['lon']], want):.0f} m de lo esperado" if r else ""))

# Radar a menos de 400 m, con la indicación y el botón de actualizar a la vista.
cam = [-34.618199, -58.436253]
until(cum[min(range(E1), key=lambda i: dist(C[i], cam))] - 150)
shot("2-radar")
v = ui()
ids = [i for i in ("nav_banner", "camera_alert", "map_status", "route_end", "map_buttons", "speed_group", "dest_weather") if i in v]
over = [f"{a}/{b}" for n, a in enumerate(ids) for b in ids[n + 1:] if crosses(v[a], v[b])]
ok("radar, indicación y botones sin superponerse", "camera_alert" in v and "nav_banner" in v and "route_end" in v and not over, ", ".join(over) or ", ".join(ids))
ok("la flecha de Maps queda aunque no se repita", "nav_icon" in v)

# ---------- Zoom con dos dedos ----------
size = list(map(int, re.findall(r"(\d+)x(\d+)", sh("wm size"))[-1]))
dev = None
for block in sh("getevent -lp").split("add device")[1:]:
    if "ABS_MT_POSITION_X" in block:
        name = re.search(r"/dev/input/event\d+", block).group(0)
        mx = int(re.search(r"ABS_MT_POSITION_X\s.*?max (\d+)", block).group(1))
        my = int(re.search(r"ABS_MT_POSITION_Y\s.*?max (\d+)", block).group(1))
        if dev is None or 'multi_touch_1"' in block:
            dev = (name, mx, my)


def pinch(x, y, d0, d1, steps=14):
    n, mx, my = dev
    L = []
    ev = lambda t, c, v: L.append(f"sendevent {n} {t} {c} {v}")
    px = lambda v: round(v * mx / size[0])
    py = lambda v: round(v * my / size[1])
    for k in range(steps + 1):
        d = d0 + (d1 - d0) * k / steps
        for slot, sx in ((0, x - d / 2), (1, x + d / 2)):
            ev(3, 47, slot)
            if k == 0:
                ev(3, 57, 100 + slot)
            ev(3, 53, px(sx)); ev(3, 54, py(y))
            if k == 0:
                ev(3, 58, 50)
        ev(0, 0, 0)
    for slot in (0, 1):
        ev(3, 47, slot); ev(3, 57, -1)
    ev(0, 0, 0)
    open("/tmp/pinch.sh", "w").write("\n".join(L) + "\n")
    adb("push", "/tmp/pinch.sh", "/data/local/tmp/pinch.sh")
    sh("sh /data/local/tmp/pinch.sh")


def zoom():
    m = re.search(r'name="follow" value="([\d.]+)"', sh(f"cat /data/data/{CAR}/shared_prefs/map_zoom.xml"))
    return float(m.group(1)) if m else 16.4


moving = True
m = v.get("map", (12, 12, 700, 520))
cx, cy = (m[0] + m[2]) // 2, (m[1] + m[3]) // 2 + 60
pinch(cx, cy, 300, 130); time.sleep(3)
z1 = zoom(); shot("3-alejado")
pinch(cx, cy, 100, 330); time.sleep(3)
z2 = zoom(); shot("4-acercado")
v = ui()
ok("dos dedos cambian el zoom", z1 < 16.2 and z2 > z1 + 0.8, f"16.4 → {z1:.1f} → {z2:.1f}")
ok("y sigue al auto", bool(v) and "btn_recenter" not in v)
sh(f"input swipe {cx} {cy} {cx - 200} {cy + 60} 400"); time.sleep(2)
v = ui()
ok("con un dedo se explora y aparece «centrar»", "btn_recenter" in v)
if "btn_recenter" in v:
    b = v["btn_recenter"]
    sh(f"input tap {(b[0] + b[2]) // 2} {(b[1] + b[3]) // 2}"); time.sleep(2)
v = ui()
ok("«centrar» vuelve a seguir", bool(v) and "btn_recenter" not in v)

# ---------- Segunda indicación: sin flecha, y el estéreo se quedó sin recorrido ----------
lost = True
send(t="route_clear", why="prueba")
before = len(reroutes())
pos = max(pos, cum[E1] - 60)
until(cum[E1] + 60)
v = ui()
ok("flecha deducida del texto", "nav_icon" in v)
shot("5-flecha-del-texto")
time.sleep(3)
r = reroutes()
want = at(cum[E2] + 60)[0]
ok("sin recorrido, pide el entero con la indicación nueva", len(r) > before and dist([r[-1]["lat"], r[-1]["lon"]], want) < 40, f"{len(r) - before} pedidos")
v = ui()
ids = [i for i in ("nav_banner", "btn_ask_dest", "map_status", "route_end", "map_buttons", "speed_group", "dest_weather") if i in v]
over = [f"{a}/{b}" for n, a in enumerate(ids) for b in ids[n + 1:] if crosses(v[a], v[b])]
ok("sin destino, pregunta adónde vas", "btn_ask_dest" in v and not over, ", ".join(over))


def report():
    """Texto del reporte del estéreo."""
    n = len(got)
    send(t="report_get")
    for _ in range(40):
        time.sleep(0.5)
        parts = [g for g in got[n:] if g.get("t") == "report"]
        if parts and len(parts) >= parts[0]["n"]:
            return zlib.decompress(base64.b64decode("".join(g["d"] for g in sorted(parts, key=lambda g: g["i"]))), 31).decode(errors="replace")
    return ""


until(cum[E2] - 60)
moving = False
time.sleep(3)
shot("6-antes-del-giro")
txt = report()
ok("la línea sigue hasta que doblás", "tramo hasta el giro: sí" in txt, (re.search(r"recorrido: .*", txt) or [""])[0])
if "btn_ask_dest" in v:
    b = v["btn_ask_dest"]
    sh(f"input tap {(b[0] + b[2]) // 2} {(b[1] + b[3]) // 2}"); time.sleep(2)
    shot("6b-adonde-vas")
    sh("uiautomator dump /sdcard/d.xml")
    m = re.search(r'text="Trabajo"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', sh("cat /sdcard/d.xml"))
    if m:
        x0, y0, x1, y1 = map(int, m.groups())
        sh(f"input tap {(x0 + x1) // 2} {(y0 + y1) // 2}"); time.sleep(3)
    shot("6c-recorrido-entero")
    txt = report()
    ok("eligiendo el destino aparece el recorrido entero", "recorrido: Trabajo" in txt and "btn_ask_dest" not in ui(), (re.search(r"recorrido: .*", txt) or [""])[0])
until(cum[E2] + 80)
nav_on = False
send(t="nav_end")
time.sleep(3)
shot("7-sin-indicacion")
per = {}
for g in reroutes():
    per[(round(g["lat"], 4), round(g["lon"], 4))] = per.get((round(g["lat"], 4), round(g["lon"], 4)), 0) + 1
ok("sin pedidos de más", max(per.values()) <= 2, f"{len(reroutes())} en total, hasta {max(per.values())} por giro")

# Lo que queda en el reporte.
send(t="report_get")
time.sleep(6)
crash = adb("logcat", "-d", "-b", "crash").decode(errors="replace")
ok("sin cierres", CAR not in crash)
open(f"{OUT}/mapa.txt", "w").write("\n".join(results) + "\n\n" + "\n".join(json.dumps(g, ensure_ascii=False)[:3000] for g in got if g.get("t") in ("reroute", "report")) + "\n" + crash)
