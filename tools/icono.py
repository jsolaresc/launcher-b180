#!/usr/bin/env python3
"""Rehace el ícono de las dos apps desde celular/icono.png y el QR de la app del celular.

Pide: pip install pillow segno
"""
import os
import segno
from PIL import Image, ImageDraw

URL = "https://github.com/jsolaresc/launcher-b180/releases/latest/download/mercedes.apk"
TOTAL, VISIBLE = 432, 288  # ícono adaptable: 108 dp, de los que se ven 72
LOGO = 332                 # tamaño de icono.png adentro: la estrella ocupa 3/4 de lo que se ve

logo = Image.open("celular/icono.png").convert("RGB").resize((LOGO, LOGO), Image.LANCZOS)
o = (TOTAL - LOGO) // 2
full = Image.new("RGB", (TOTAL, TOTAL))
# El fondo sigue hasta el borde con el último renglón y la última columna.
full.paste(logo.crop((0, 0, LOGO, 1)).resize((LOGO, o)), (o, 0))
full.paste(logo.crop((0, LOGO - 1, LOGO, LOGO)).resize((LOGO, o)), (o, o + LOGO))
full.paste(logo, (o, o))
full.paste(full.crop((o, 0, o + 1, TOTAL)).resize((o, TOTAL)), (0, 0))
full.paste(full.crop((o + LOGO - 1, 0, o + LOGO, TOTAL)).resize((o, TOTAL)), (o + LOGO, 0))

# Para Android 7 o anterior: cuadrado redondeado.
m = (TOTAL - VISIBLE) // 2
mask = Image.new("L", (VISIBLE * 4,) * 2, 0)
ImageDraw.Draw(mask).rounded_rectangle((0, 0, VISIBLE * 4 - 1, VISIBLE * 4 - 1), 260, fill=255)
old = full.crop((m, m, m + VISIBLE, m + VISIBLE)).convert("RGBA")
old.putalpha(mask.resize((VISIBLE, VISIBLE), Image.LANCZOS))

for app in ("app", "celular"):
    res = f"{app}/src/main/res"
    os.makedirs(f"{res}/drawable-nodpi", exist_ok=True)
    os.makedirs(f"{res}/mipmap-nodpi", exist_ok=True)
    full.save(f"{res}/drawable-nodpi/icono_fondo.png")
    old.resize((192, 192), Image.LANCZOS).save(f"{res}/mipmap-nodpi/ic_app.png")
segno.make(URL, error="m").save("app/src/main/res/drawable-nodpi/qr_celular.png", scale=8, border=3)
