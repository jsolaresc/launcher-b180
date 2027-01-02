# Android Auto del estéreo

`android-auto.apk` (paquete `com.jsolaresc.auto`) muestra en el estéreo el Android Auto que corre en el celular: Google Maps, YouTube Music y lo demás. Es [Open Headunit](https://github.com/andreknieriem/open-headunit) de André Rinas y colaboradores, con licencia [AGPL v3](LICENSE), más los cambios de esta carpeta.

- `compilar.sh` baja Open Headunit en un commit fijo, aplica los cambios y compila.
- `b180.patch` son los cambios al código original: nombre, ícono, permisos propios, pantalla de entrada y una llamada por Bluetooth sin espera (en el original, 90 s) cuando se elige un celular que ya está conectado al estéreo.
- `src/` son los archivos nuevos: `Preset` (ajustes de fábrica para este estéreo), `ConectarActivity` (la pantalla de conexión) y `NightReceiver` (día y noche, avisado por el launcher). `Shell` reemplaza a libsu: acá no se usa root.

Para subir de versión: cambiar `COMMIT` en `compilar.sh` y rehacer el parche si no entra.
