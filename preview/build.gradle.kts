plugins {
    kotlin("jvm") version "2.1.20"
    application
}

repositories { mavenCentral() }
kotlin {
    jvmToolchain(17)
    sourceSets.main {
        kotlin.srcDir("../app/src/main/java")
        kotlin.include("Preview.kt", "**/ReceiptDetector.kt", "**/ReceiptCorners.kt",
            "**/ReceiptRectifier.kt", "**/SafeCorners.kt", "**/Sharpness.kt")
    }
}
application { mainClass.set("PreviewKt") }
