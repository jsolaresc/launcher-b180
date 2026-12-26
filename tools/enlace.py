#!/usr/bin/env python3
"""Hace de la otra punta de la conexión, para las capturas (versión de prueba, sin Bluetooth).

enlace.py estereo          Hace de estéreo: el celular se conecta (adb reverse).
enlace.py llamada|atendida Hace de celular con una llamada (adb forward).
enlace.py destinos         Hace de celular que manda los destinos rápidos.
enlace.py version <apk>    Hace de celular que trae una versión nueva.
"""
import base64, hashlib, json, socket, sys, time

PORT = 18180
what = sys.argv[1]


def send(s, **m):
    s.sendall((json.dumps(m) + "\n").encode())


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
    send(s, t="car", **json.load(open("/tmp/auto.json")))
    send(s, t="pos", lat=-34.6290, lon=-58.4636, acc=5, at=int(time.time() * 1000))
    wait(s, 60)
else:
    s = socket.create_connection(("127.0.0.1", PORT))
    if what == "destinos":
        send(s, t="places_set", items=json.load(open("/tmp/destinos.json")))
        wait(s, 5)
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
