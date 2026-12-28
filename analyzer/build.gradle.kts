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
    implementation(libs.dexlib2)
    implementation(libs.arsclib)
    implementation(libs.serialization.json)

    testImplementation(libs.kotlin.test)
    testImplementation(libs.junit)
    testImplementation(libs.smali)
}

tasks.test {
    // Чужие APK с эталонного телефона в репозиторий не входят, см. docs/testing.md.
    systemProperty("antikiller.testdata", rootDir.resolve("testdata").path)
    systemProperty("antikiller.codes", rootDir.resolve("app/src/main/assets/codes").path)
    systemProperty("antikiller.killers", rootDir.resolve("app/src/main/assets/killers").path)
    maxHeapSize = "1g"
}
