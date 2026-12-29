#!/usr/bin/env python3
"""Hace de la otra punta de la conexión, para las capturas (versión de prueba, sin Bluetooth).

enlace.py estereo          Hace de estéreo: el celular se conecta (adb reverse).
enlace.py llamada|atendida Hace de celular con una llamada (adb forward).
enlace.py destinos         Hace de celular que manda los destinos rápidos, los viajes y el service.
enlace.py version <apk>    Hace de celular que trae una versión nueva.
"""
import base64, hashlib, json, socket, sys, time

PORT = 18180
what = sys.argv[1]


def send(sock, **m):
    sock.sendall((json.dumps(m) + "\n").encode())


def wait(s, seconds, on=lambda m: None):
    """Lee lo que mande la otra punta hasta que se cumpla el tiempo."""
    end = time.time() + seconds
    buf = b""
    s.settimeout(1)
    while time.time() < end:
        try:
            d = s.recv(65536)
        except socket.timeout:
            continue
        if not d:
            return
        buf += d
        while b"\n" in buf:
            line, buf = buf.split(b"\n", 1)
            on(json.loads(line))


if what == "estereo":
    srv = socket.socket()
    srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    srv.bind(("127.0.0.1", PORT))
    srv.listen(1)
    s, _ = srv.accept()
    send(s, t="hello", v="0.1.106", vc=106)
    # Le quedan 980 km: el celular avisa. Y un viaje que el celular no tenía.
    send(s, t="car", **{**json.load(open("/tmp/auto.json")), "since": 9020.0, "ack": 0})
    now = int(time.time() * 1000)
    send(s, t="trips", items=[{"s": now - 6 * 86400000, "e": now - 6 * 86400000 + 1500000, "km": 11.4, "a": [-34.6201, -58.4401], "b": [-34.6415, -58.4720]}])
    send(s, t="pos", lat=-34.6290, lon=-58.4636, acc=5, at=int(time.time() * 1000))
    wait(s, 60)
else:
    s = socket.create_connection(("127.0.0.1", PORT))
    if what == "destinos":
        send(s, t="places_set", rutas=True, items=json.load(open("/tmp/destinos.json")))
        send(s, t="time", ms=int(time.time() * 1000))
        send(s, t="trips_set", items=json.load(open("/tmp/viajes.json")), **{"del": []})
        send(s, t="service_set", id=1, every=10000, at=-6380.0)
        rec = json.load(open("/tmp/recorridos.json"))

        def pedido(m):
            for v in json.load(open("/tmp/viajes.json")):
                if m.get("t") == "trip_get" and v["s"] in m["ids"]:
                    send(s, t="trip_route", s=v["s"], e=v["e"], km=v["km"], p=rec[str(v["s"])])

        wait(s, 8, pedido)
    elif what == "version":
        data = open(sys.argv[2], "rb").read()
        send(s, t="apk_offer", v=106, name="0.1.106",
             files=[{"k": "nueva", "size": len(data), "sha": hashlib.sha256(data).hexdigest()}])

        def on(m):
            if m.get("t") != "apk_want":
                return
            for off in range(m["from"], len(data), 24000):
                send(s, t="apk", v=106, k="nueva", off=off, d=base64.b64encode(data[off:off + 24000]).decode())

        wait(s, 40, on)
    else:
        ring = what == "llamada"
        send(s, t="call", state="ringing" if ring else "active", name="Mamá", app="Teléfono", answer=ring, end=True)
        wait(s, 25)
