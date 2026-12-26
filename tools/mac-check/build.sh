#!/bin/bash
# The app with a log of the player and options from outside (only here)
set -e
cd android
sed -i '' 's|"terminal" to "no", "msg-level" to "all=no",|"terminal" to "no", "log-file" to (System.getenv("RUNNER_TEMP") + "/out/mpv.txt"), "msg-level" to "all=v", *(System.getenv("MPV_OPTS") ?: "").split(" ").filter { it.isNotEmpty() }.map { it.substringBefore("=") to it.substringAfter("=") }.toTypedArray(),|' desktop/src/main/kotlin/dev/streamdl/app/desktop/player/Mpv.kt
cp ../tools/mac-check/Watch.kt desktop/src/main/kotlin/dev/streamdl/app/desktop/mac/
sed -i '' 's|MacApp.setUp()$|{ MacApp.setUp(); dev.streamdl.app.desktop.mac.Watch.start() }|' desktop/src/main/kotlin/dev/streamdl/app/desktop/Main.kt
bash ./gradlew -p desktop --console=plain -q appJars
bash ./gradlew -p desktop --console=plain jvmTest 2>&1 | grep -E "Test|BUILD|FAILED|at dev" | head -40
sed -E "s/<testcase/\n<testcase/g" desktop/build/test-results/jvmTest/*.xml | grep testcase
