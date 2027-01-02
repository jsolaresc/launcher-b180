#!/usr/bin/env bash
# Uso: compilar.sh <versión> <salida.apk> [abi]
# Arma el Android Auto del estéreo: baja Open Headunit en un commit fijo, le aplica los cambios de esta
# carpeta (b180.patch y src/) y lo compila firmado con la clave del repo. Tarda unos 5 minutos.
set -euo pipefail
VERSION="$1"; SALIDA="$(realpath -m "$2")"; ABI="${3:-armeabi-v7a}"
AQUI="$(cd "$(dirname "$0")" && pwd)"; RAIZ="$(dirname "$AQUI")"
ORIGEN=https://github.com/andreknieriem/open-headunit.git
COMMIT=de3f35f47fa2202ce1ba0f5e7374caa65622f8ce   # 4.3.0-beta1
OBRA="${OBRA:-$(mktemp -d)}"

if [ ! -d "$OBRA/.git" ]; then
  git init -q "$OBRA"
  git -C "$OBRA" fetch -q --depth 1 "$ORIGEN" "$COMMIT"
  git -C "$OBRA" checkout -q FETCH_HEAD
  git -C "$OBRA" apply --whitespace=nowarn "$AQUI/b180.patch"
  cp -r "$AQUI/src/." "$OBRA/"
  # El ícono es el nuestro (src/…/icono_b180.xml): los originales sobran.
  rm "$OBRA"/app/src/main/res/mipmap-*dpi/ic_launcher{,_round}.webp
fi
cat > "$OBRA/key.properties" <<K
storeFile=$RAIZ/keystore/debug.keystore
storePassword=android
keyAlias=androiddebugkey
keyPassword=android
K
cd "$OBRA"
# shellcheck disable=SC2086
"${GRADLE:-./gradlew}" ${GRADLE_ARGS:-} :app:assembleGithubRelease -Pb180.version="$VERSION" -Pb180.abi="$ABI" ${NOMBRE:+-Pb180.name="$NOMBRE"} --console=plain
cp app/build/outputs/apk/github/release/com.jsolaresc.auto_*.apk "$SALIDA"
echo "Listo: $SALIDA"
