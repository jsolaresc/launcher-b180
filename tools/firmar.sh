#!/usr/bin/env bash
# Uso: firmar.sh <apk> [clave.pk8] [certificado.pem] [linaje]
# Firma la app del celular con la clave propia. El linaje le dice a Android que la clave nueva
# reemplaza a la de prueba: se instala encima, sin desinstalar ni perder datos (Android 9+).
set -euo pipefail
APK="$1"
KEY="$2"
CERT="${3:-firma/mercedes.x509.pem}"
LINEAGE="${4:-firma/linaje.bin}"
BT=$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -1)
"$BT/apksigner" sign --key "$KEY" --cert "$CERT" --lineage "$LINEAGE" \
  --v1-signing-enabled false --v2-signing-enabled false --v3-signing-enabled true \
  --rotation-min-sdk-version 28 "$APK"
"$BT/apksigner" verify --print-certs "$APK"
