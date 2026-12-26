#!/bin/bash
# The app with a log of the player and options from outside (only here)
set -e
cd android
sed -i '' 's|"terminal" to "no",|"terminal" to "no", "log-file" to (System.getenv("RUNNER_TEMP") + "/out/mpv.txt"), "msg-level" to "all=v", *(System.getenv("MPV_OPTS") ?: "").split(" ").filter { it.isNotEmpty() }.map { it.substringBefore("=") to it.substringAfter("=") }.toTypedArray(),|' desktop/src/main/kotlin/dev/streamdl/app/desktop/player/Mpv.kt
bash ./gradlew -p desktop --console=plain -q appJars
