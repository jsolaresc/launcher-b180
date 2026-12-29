# Launcher B180

Pantalla de inicio estilo Android Auto para el estéreo Android (8227L, 1024×600) del Mercedes B180.

## Instalar una versión

1. En el celular, abrí **Releases** de este repo y bajá `launcher-b180.apk` de la última versión.
2. Pasalo al estéreo con un pendrive y abrilo con el gestor de archivos.
3. La primera vez, apretá el botón de inicio y elegí **Launcher B180 → Siempre**.

Cada versión nueva se instala encima de la anterior: no hace falta desinstalar.

## Uso

- **Dock:** Apps, Radio, Teléfono, Música y Maps. Si un botón no tiene app asignada, se abre la lista para elegirla.
  **Mantené apretado** un botón para cambiar su app.
- **Música:** el desplegable de la tarjeta elige la fuente (Bluetooth, YouTube Music, USB, Radio u otra app).
- **Destinos rápidos:** "Agregar", mover el mapa hasta el lugar y "Guardar acá". Mantener apretado para editar.
- **Rutas guardadas:** en la app del celular, Destinos → un destino → "Agregar ruta guardada" y pegar el link de un recorrido de
  Google Maps con paradas (hasta 9). Puede ofrecerse siempre o solo saliendo de otro destino. En el estéreo, al tocar el destino se
  elige entre esa y "Mejor ruta". Los puntos quedan solo en los equipos.
- **Radares:** la campana sobre el mapa activa o silencia el aviso sonoro (suena solo si te pasás de la máxima o si no se conoce).

## Etapas

- [x] 1. Base: estructura, dock con etiquetas, reloj, lista de apps.
- [x] 2. Música: título, artista, portada, progreso, volumen y arreglo del Play por Bluetooth; fuentes Bluetooth, YouTube Music, USB y Radio.
- [x] 3. Mapa propio con posición, velocidad, velocidad máxima, indicaciones de Google Maps, destinos rápidos y radares.
- [x] 4. Extras con señal: clima.
- [x] Descargar el mapa (alrededor tuyo o AMBA) para usarlo sin señal.
- [ ] Editar widgets: agrandar, achicar y sumar widgets de Android.
- [ ] Pruebas en el estéreo.

## Notas técnicas

- Única dependencia: osmdroid (mapa). Compila para Android 5+ (`targetSdk` 29).
- Mapa, velocidad máxima y radares: datos de OpenStreetMap; clima: Open-Meteo.
- USB, radio y cambio de fuente: servicio `ITsCommon` de `com.ts.MainUI` (la app del estéreo).
- El launcher se firma con la clave fija de `keystore/` para que las actualizaciones se instalen encima.
- La app del celular (`celular/`) se firma con una clave propia, que está solo en el secreto `MERCEDES_KEY`
  (clave PKCS#8 en base64). `firma/` tiene el certificado y el linaje, que son públicos. Sin el secreto sale con
  la clave de `keystore/`; una vez instalada la firmada con la propia, Android ya no acepta la otra.
- Cada versión trae `launcher-b180-anterior.apk`: la anterior compilada con el número de la nueva, porque Android no
  deja instalar un número más bajo. La usa "Volver a la versión anterior" (Ajustes → Equipo).
- `tools/prueba.sh` prueba las dos apps conectadas en el emulador (Actions → Capturas de pantalla).
- `tools/icono.py` arma el ícono de las dos apps y el QR de Ajustes → Celular.
- Los viajes se guardan en el estéreo y en el celular, y se igualan por Bluetooth al conectarse. Cada uno guarda su recorrido.
- GitHub Actions compila cada push a `main` y publica el APK en Releases.

## Android Auto

`android-auto.apk` se instala en el estéreo y muestra el Android Auto del celular, por cable o sin cable. El botón Android Auto del launcher lo abre solo. Está basado en Open Headunit (AGPL v3): ver [auto/](auto/README.md).
