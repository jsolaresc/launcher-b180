package com.jsolaresc.launcher

/** El nombre de una versión publicada según su número: la 112 es la 1.0.0 (igual que en tools/nombre.sh). */
fun versionName(build: Int) = if (build >= 112) "1.0.${build - 112}" else "0.1.$build"
