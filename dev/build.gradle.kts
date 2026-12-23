import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    application
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}
kotlin {
    compilerOptions { jvmTarget = JvmTarget.JVM_17 }
}

dependencies {
    implementation(project(":core"))
}

application {
    // The phone's engine on a computer, with the same UI on http://localhost:8787 (see tools/dev.sh)
    mainClass = "io.github.c0ffiz.gamenap.dev.DevServerKt"
}
