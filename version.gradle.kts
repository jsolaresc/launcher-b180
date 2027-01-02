// Cada compilación en GitHub suma 1 al número, así cada APK se instala encima del anterior.
// El nombre que se ve sale de ahí: la 112 es la 1.0.0 (igual que en tools/nombre.sh).
val buildNumber = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()
extra["buildNumber"] = buildNumber
extra["buildName"] = if (buildNumber >= 112) "1.0.${buildNumber - 112}" else "0.1.$buildNumber"
