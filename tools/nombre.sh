#!/usr/bin/env bash
# Uso: nombre.sh <número de compilación>. El nombre que se ve: la 112 es la 1.0.0, la 113 la 1.0.1…
# Las anteriores eran 0.1.N. Las apps comparan siempre el número, no el nombre. La misma cuenta está
# en version.gradle.kts y en VersionName.kt (launcher y celular).
if [ "$1" -ge 112 ]; then echo "1.0.$(($1 - 112))"; else echo "0.1.$1"; fi
