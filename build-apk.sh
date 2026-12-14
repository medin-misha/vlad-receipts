#!/bin/sh
set -eu
cd "$(dirname "$0")"

# Prefer the project-local tools on this Mac, otherwise use the normal Android environment.
tools="$PWD/.gradle/android-local"
if [ -x "$tools/jdk/Contents/Home/bin/java" ]; then
    export JAVA_HOME="$tools/jdk/Contents/Home"
fi
if [ -f "$tools/sdk/platforms/android-35/android.jar" ]; then
    export ANDROID_HOME="$tools/sdk"
fi

./gradlew assembleDebug "$@"
printf '\nAPK %s/app/build/outputs/apk/debug/app-debug.apk\n' "$PWD"
