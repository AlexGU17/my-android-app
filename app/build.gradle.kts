import org.gradle.api.tasks.testing.Test

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
    id("com.google.dagger.hilt.android")
}

android {
    // Namespace остаётся прежним: он соответствует пакетам Kotlin и компонентам Manifest.
    namespace = "com.horchestra"
    compileSdk = 35

    defaultConfig {
        // Зафиксированное решение проекта: идентификатор устанавливаемого приложения.
        applicationId = "app.horchestra"
        minSdk = 35
        targetSdk = 35
        versionCode = 1
        versionName = "2.7"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
    }

    // Run Room/SQLite persistence tests on the JVM through Robolectric.
    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
}

// Keep Room schema snapshots under version control for reproducible migrations.
ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

// Russian Tesseract model is bundled into the APK so OCR works offline after installation.
val downloadRussianOcrModel by tasks.registering {
    val modelFile = layout.projectDirectory.file("src/main/assets/tessdata/rus.traineddata")
    outputs.file(modelFile)
    doLast {
        val target = modelFile.asFile
        if (!target.exists() || target.length() < 5_000_000L) {
            target.parentFile.mkdirs()
            val connection = java.net.URL("https://raw.githubusercontent.com/tesseract-ocr/tessdata_fast/4.1.0/rus.traineddata").openConnection()
            connection.connectTimeout = 30_000
            connection.readTimeout = 120_000
            connection.getInputStream().use { input -> target.outputStream().use { output -> input.copyTo(output) } }
            check(target.length() > 5_000_000L) { "Downloaded Russian OCR model is incomplete" }
        }
    }
}
tasks.named("preBuild").configure { dependsOn(downloadRussianOcrModel) }

dependencies {
    implementation("cz.adaptech.tesseract4android:tesseract4android:4.9.0")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.hilt:hilt-navigation-compose:1.2.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation(platform("androidx.compose:compose-bom:2024.11.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.navigation:navigation-compose:2.8.4")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    implementation("androidx.room:room-runtime:2.6.1")
    implementation("androidx.room:room-ktx:2.6.1")
    ksp("androidx.room:room-compiler:2.6.1")

    implementation("androidx.datastore:datastore-preferences:1.1.1")
    implementation("androidx.documentfile:documentfile:1.0.1")
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.32.0")
    implementation("androidx.work:work-runtime-ktx:2.10.0")

    implementation("com.google.dagger:hilt-android:2.52")
    ksp("com.google.dagger:hilt-compiler:2.52")

    implementation("androidx.security:security-crypto:1.1.0-alpha06")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
    testImplementation("androidx.test:core:1.6.1")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    androidTestImplementation("androidx.test:core:1.6.1")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.6.1")
    androidTestImplementation(platform("androidx.compose:compose-bom:2024.11.00"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
}


// Keep Robolectric/Room tests deterministic and make failures actionable in CI.
tasks.withType<Test>().configureEach {
    maxParallelForks = 1
    testLogging {
        events("failed", "skipped")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        showCauses = true
        showStackTraces = true
    }
}
