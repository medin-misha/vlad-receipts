#!/bin/sh
set -eu
project=$(CDPATH= cd -- "$(dirname "$0")" && pwd)
if [ -x "$project/.gradle/android-local/jdk/Contents/Home/bin/java" ]; then
    export JAVA_HOME="$project/.gradle/android-local/jdk/Contents/Home"
fi

# This standalone JVM tool has no Android build tasks. Launch cached classes directly.
runner="$project/preview/build/install/receipt-preview/bin/receipt-preview"
sources="$project/app/src/main/java/dev/vlad/receipts"
for source in "$project"/preview/*.kts "$project"/preview/src/main/kotlin/*.kt \
    "$sources"/ReceiptDetector.kt "$sources"/ReceiptCorners.kt \
    "$sources"/ReceiptRectifier.kt "$sources"/SafeCorners.kt "$sources"/Sharpness.kt; do
    if [ ! -x "$runner" ] || [ "$source" -nt "$runner" ]; then
        "$project/gradlew" -p "$project/preview" --console=plain installDist
        break
    fi
done
exec "$runner" "$project/details/receipt-test.jpg" "$@"
