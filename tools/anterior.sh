#!/usr/bin/env bash
# Uso: anterior.sh <número de la versión nueva> <salida.apk>
# Compila el launcher de la última versión publicada con el número de la nueva, para poder volver:
# Android no deja instalar un número más bajo que el que ya está.
set -euo pipefail
N="$1"
OUT="$(realpath -m "$2")"
git fetch -q --tags origin
PREV=$(git tag -l 'build-*' | sed 's/^build-//' | sort -n | awk -v n="$N" '$1 < n' | tail -1)
if [ -z "$PREV" ]; then
  # Las capturas numeran aparte: se toma la última publicada.
  PREV=$(git tag -l 'build-*' | sed 's/^build-//' | sort -n | tail -1)
fi
DIR=$(mktemp -d)
git fetch -q --depth 1 origin "refs/tags/build-$PREV"
git worktree add -q --detach "$DIR/src" FETCH_HEAD
# El nombre queda el de la versión anterior; el número, el de la nueva.
NAME=$(bash "$(dirname "$0")/nombre.sh" "$PREV")
sed -i "s/versionName = .*/versionName = \"$NAME\"/" "$DIR/src/app/build.gradle.kts"
grep -q "versionName = \"$NAME\"" "$DIR/src/app/build.gradle.kts"
[ -f local.properties ] && cp local.properties "$DIR/src/"
(cd "$DIR/src" && GITHUB_RUN_NUMBER="$N" gradle :app:assembleRelease --no-daemon -q)
cp "$DIR/src/app/build/outputs/apk/release/app-release.apk" "$OUT"
git worktree remove --force "$DIR/src"
echo "Anterior: $NAME con número $N"
