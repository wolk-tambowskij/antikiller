import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

/** Постоянный ключ подписи. Без него обновление не встанет поверх, а переустановка сотрёт ключ сопряжения. */
val keystoreFile = providers.environmentVariable("ANTIKILLER_KEYSTORE_FILE").orNull?.takeIf { it.isNotBlank() }

android {
    namespace = "ru.antikiller.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "ru.antikiller.app"
        minSdk = 26
        targetSdk = 36
        // Номер сборки в CI, чтобы каждая следующая ставилась поверх предыдущей.
        versionCode = providers.environmentVariable("ANTIKILLER_VERSION_CODE").orNull?.toIntOrNull() ?: 1
        versionName = "0.1.${providers.environmentVariable("ANTIKILLER_VERSION_CODE").orNull ?: "dev"}"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
    }
    signingConfigs {
        if (keystoreFile != null) {
            create("permanent") {
                storeFile = file(keystoreFile)
                storePassword = providers.environmentVariable("ANTIKILLER_KEYSTORE_PASSWORD").get()
                keyAlias = providers.environmentVariable("ANTIKILLER_KEY_ALIAS").getOrElse("antikiller")
                keyPassword = storePassword
            }
        }
    }
    buildTypes {
        val signing = signingConfigs.getByName(if (keystoreFile != null) "permanent" else "debug")
        debug {
            signingConfig = signing
        }
        // Код не сжимается: часть его вызывается по имени, а разбирать падение по сжатому неудобно.
        release {
            signingConfig = signing
        }
    }
    // Сборка на GitHub проверяет на эмуляторах тот самый APK, который потом выпускается.
    testBuildType = providers.gradleProperty("testBuildType").getOrElse("debug")
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    androidResources {
        // Выбор языка для одного приложения в настройках Android 13 и новее.
        generateLocaleConfig = true
        localeFilters += listOf("en", "ru")
    }
    // Язык ищется и в чужих ресурсах, а установщик оставил бы на телефоне только один.
    bundle.language.enableSplit = false
    packaging {
        resources.excludes += listOf("META-INF/versions/*/OSGI-INF/MANIFEST.MF", "META-INF/{AL2.0,LGPL2.1}")
        // ARSCLib возит с собой ресурсы Android разных версий для сборки APK. Чтению они не нужны.
        resources.excludes += "frameworks/**"
        // Три одинаковых файла лицензии BouncyCastle: в APK остаётся текст, а не конфликт.
        resources.pickFirsts += "META-INF/LICENSE.md"
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
    lint {
        abortOnError = true
        // Оба языка обязаны быть полными.
        error += listOf("MissingTranslation", "ExtraTranslation", "HardcodedText")
    }
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_17
    }
}

dependencies {
    implementation(project(":adb"))
    implementation(project(":analyzer"))
    implementation(libs.androidx.core)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.compose)
    implementation(libs.androidx.lifecycle.viewmodel)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.coroutines.android)

    testImplementation(libs.junit)
    testImplementation(libs.kotlin.test)

    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.uiautomator)
    androidTestImplementation(libs.kotlin.test)
    debugImplementation(libs.compose.ui.test.manifest)
}

// Тесты читают эти файлы напрямую: без пометки Gradle не заметит, что они изменились.
tasks.withType<Test>().configureEach {
    inputs.files(fileTree("src/main/assets"), "src/main/res/values-ru/strings.xml", rootProject.file("README.ru.md"))
        .withPathSensitivity(PathSensitivity.RELATIVE)
}
