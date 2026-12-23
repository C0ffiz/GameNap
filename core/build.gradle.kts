import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}
kotlin {
    compilerOptions { jvmTarget = JvmTarget.JVM_17 }
}

dependencies {
    api(libs.coroutines)
    api(libs.serialization.json)
    api(libs.okhttp)
    implementation(libs.javasteam) {
        exclude(group = "io.ktor") // only its default websocket uses ktor; we plug an OkHttp one
    }
    implementation(libs.protobuf.java)
    implementation(libs.jsoup)
    implementation(libs.zxing)
    runtimeOnly(libs.bouncycastle)
    testImplementation(libs.junit)
    testImplementation(libs.okhttp.mockwebserver)
}

