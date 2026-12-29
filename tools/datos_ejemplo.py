#!/usr/bin/env python3
"""Datos inventados para las capturas del celular. Escribe /tmp/datos/{shared_prefs,files}."""
import json, os, time, urllib.request
from xml.sax.saxutils import escape

now = int(time.time() * 1000)
MIN = 60_000
DAY = 24 * 60 * MIN
OUT = "/tmp/datos"
for d in ("shared_prefs", "files/viajes", "files/reportes"):
    os.makedirs(f"{OUT}/{d}", exist_ok=True)

places = [("Casa", -34.6201, -58.4401), ("Trabajo", -34.6037, -58.3816), ("Gimnasio", -34.6095, -58.4290),
          ("Lo de mamá", -34.6290, -58.4636), ("Taller", -34.6415, -58.4720)]
places = [{"name": n, "lat": a, "lon": o} for n, a, o in places]
places[1]["routes"] = [{"name": "Ruta guardada", "via": [[-34.6150, -58.4200], [-34.6090, -58.4000]]}]
car = {"total": 84230.4, "since": 6380.0, "every": 10000.0, "day": 23.6, "trip": 6.1, "at": now}
MB = 1 << 20


def item(i, n, s, c=1, d=True):
    return {"id": i, "n": n, "s": int(s * MB), "c": c, "del": d}


def group(i, n, items):
    return {"id": i, "n": n, "s": sum(x["s"] for x in items), "c": sum(x["c"] for x in items), "items": items}


space = {"t": "space", "free": 9 * 1024 * MB, "total": 26 * 1024 * MB, "at": now, "groups": [
    group("covers", "Portadas", [item("covers|a", "Soda Stereo", 14, 31), item("covers|b", "Gustavo Cerati", 9, 22), item("covers|c", "Divididos", 6, 13)]),
    group("lyrics", "Letras", [item("lyrics|a", "Soda Stereo", 0.3, 28)]),
    group("launcher", "Launcher", [item("file|osmdroid", "Mapa sin conexión", 612), item("cache", "Caché", 48)]),
    group("downloads", "Descargas", [item("dl|a", "launcher-b180.apk", 1.5)]),
    group("apps", "Apps", [item("app|a", "Spotify", 310, d=False), item("app|b", "Waze", 220, d=False)]),
]}


def route(a, b):
    try:
        u = f"https://router.project-osrm.org/route/v1/driving/{a[1]},{a[0]};{b[1]},{b[0]}?overview=full&geometries=geojson"
        r = json.load(urllib.request.urlopen(u, timeout=20))["routes"][0]
        return [[round(p[1], 5), round(p[0], 5)] for p in r["geometry"]["coordinates"]], r["distance"] / 1000, r["duration"] / 60
    except Exception as e:
        print("sin recorrido real:", e)
        return [list(a), list(b)], 5.0, 18


def polyline(pts):
    """Igual que Track.kt de las dos apps."""
    out, last = "", (0, 0)
    for p in pts:
        p = (round(p[0] * 1e5), round(p[1] * 1e5))
        for d in (p[0] - last[0], p[1] - last[1]):
            v = ~(d << 1) if d < 0 else d << 1
            while v >= 0x20:
                out += chr((0x20 | (v & 0x1F)) + 63)
                v >>= 5
            out += chr(v + 63)
        last = p
    return out


casa, trabajo, gym, mama = [(p["lat"], p["lon"]) for p in places[:4]]
viajes = []
recorridos = {}
for a, b, f, t, ago in [
    (casa, mama, "Av. Directorio 1240, Caballito", "Av. Rivadavia 6900, Flores", 95 * MIN),
    (trabajo, casa, "Av. Corrientes 1100, San Nicolás", "Av. Directorio 1240, Caballito", DAY + 3 * 60 * MIN),
    (casa, trabajo, "Av. Directorio 1240, Caballito", "Av. Corrientes 1100, San Nicolás", DAY + 12 * 60 * MIN),
    (gym, casa, "Av. Díaz Vélez 4800, Caballito", "Av. Directorio 1240, Caballito", 3 * DAY),
]:
    pts, km, mins = route(a, b)
    start = now - ago
    json.dump({"start": start, "end": start + int(mins * 1.5 * MIN), "km": round(km, 2), "pts": pts, "from": f, "to": t},
              open(f"{OUT}/files/viajes/{start}.json", "w"))
    viajes.append({"s": start, "e": start + int(mins * 1.5 * MIN), "km": round(km, 2), "a": pts[0], "b": pts[-1], "from": f, "to": t, "r": 1})
    recorridos[start] = polyline(pts)

for name, ago in (("reporte-corte-2026-12-24-1932.txt", 2 * DAY), ("reporte-2026-12-26-0905.txt", 60 * MIN)):
    p = f"{OUT}/files/reportes/{name}"
    open(p, "w").write("Reporte de ejemplo\n" * 900)
    os.utime(p, ((now - ago) / 1000,) * 2)


def prefs(name, **kv):
    rows = []
    for k, v in kv.items():
        if isinstance(v, bool):
            rows.append(f'<boolean name="{k}" value="{str(v).lower()}" />')
        elif isinstance(v, float):
            rows.append(f'<float name="{k}" value="{v}" />')
        elif isinstance(v, int):
            rows.append(f'<{"long" if v > 2**31 else "int"} name="{k}" value="{v}" />')
        else:
            rows.append(f'<string name="{k}">{escape(v, {chr(34): "&quot;"})}</string>')
    open(f"{OUT}/shared_prefs/{name}.xml", "w").write(
        "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map>" + "".join(rows) + "</map>\n")


parked = now - 70 * MIN
prefs("celular", stereo="00:11:22:33:44:55", stereo_name="Estéreo", stereo_version=106, mapa_con_clave=True,
      park_lat=mama[0], park_lon=mama[1], park_at=parked, park_addr="Av. Rivadavia 6900, Flores",
      car_stats=json.dumps(car), car_stats_at=parked, space=json.dumps(space), space_at=parked)
prefs("destinos", base=json.dumps(places))
prefs("estacionado", note="Piso -2, cochera 14", until=now + 80 * MIN, lat=mama[0], lon=mama[1])
json.dump(car, open("/tmp/auto.json", "w"))
json.dump(places, open("/tmp/destinos.json", "w"))
json.dump(viajes, open("/tmp/viajes.json", "w"))
json.dump(recorridos, open("/tmp/recorridos.json", "w"))
