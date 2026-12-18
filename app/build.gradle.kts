import org.gradle.api.tasks.testing.Test

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
    id("com.google.dagger.hilt.android")
}

val stableKeystorePath = System.getenv("HORCHESTRA_KEYSTORE_PATH")
val stableKeystorePassword = System.getenv("HORCHESTRA_KEYSTORE_PASSWORD")
val stableKeyAlias = System.getenv("HORCHESTRA_KEY_ALIAS")
val stableKeyPassword = System.getenv("HORCHESTRA_KEY_PASSWORD")
val hasStableSigning = listOf(
    stableKeystorePath,
    stableKeystorePassword,
    stableKeyAlias,
    stableKeyPassword
).all { !it.isNullOrBlank() }

android {
    // Namespace остаётся прежним: он соответствует пакетам Kotlin и компонентам Manifest.
    namespace = "com.horchestra"
    compileSdk = 35

    defaultConfig {
        // Зафиксированное решение проекта: идентификатор устанавливаемого приложения.
        applicationId = "com.horchestra"
        minSdk = 35
        targetSdk = 35
        versionCode = 2
        versionName = "2.7.1"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        if (hasStableSigning) {
            create("stableDebug") {
                storeFile = file(stableKeystorePath!!)
                storePassword = stableKeystorePassword
                keyAlias = stableKeyAlias
                keyPassword = stableKeyPassword
            }
        }
    }

    buildTypes {
        debug {
            // Use the stable project key when configured. Without it, keep the
            // standard debug signature so CI can still compile, lint and run tests.
            if (hasStableSigning) {
                signingConfig = signingConfigs.getByName("stableDebug")
            }
        }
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
        buildConfig = true
    }

    // Run Room/SQLite persistence tests on the JVM through Robolectric.
    testOptions {
        unitTests.isIncludeAndroidResources = true
    }

    // MigrationTestHelper loads the checked-in Room v5 schema from androidTest assets.
    sourceSets {
        getByName("androidTest").assets.srcDir("$projectDir/schemas")
    }
}

// Keep Room schema snapshots under version control for reproducible migrations.
ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

// Russian OCR model is downloaded and validated by CI before Gradle tasks run.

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
    testImplementation("androidx.sqlite:sqlite-framework:2.4.0")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    androidTestImplementation("androidx.test:core:1.6.1")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.6.1")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.3.0")
    androidTestImplementation("androidx.room:room-testing:2.6.1")
    androidTestImplementation(platform("androidx.compose:compose-bom:2024.11.00"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
}


// Keep Robolectric/Room tests deterministic and make failures actionable in CI.
tasks.withType<Test>().configureEach {
    maxParallelForks = 1
    // Robolectric downloads its Android SDK jar outside Gradle's normal dependency resolver.
    // Use Google's Maven Central mirror to avoid repo1.maven.org HTTP 429 throttling in CI.
    systemProperty("robolectric.dependency.repo.url", "https://maven-central.storage-download.googleapis.com/maven2")
    systemProperty("robolectric.dependency.repo.id", "google-maven-central-mirror")
    testLogging {
        events("failed", "skipped")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        showCauses = true
        showStackTraces = true
    }
}


// Room export is part of the release contract: the schema must be generated
// from the actual Room compiler, never hand-authored or relabelled as history.
tasks.register("verifyRoomSchemaExport") {
    dependsOn("kspDebugKotlin")
    doLast {
        val schemaRoot = project.layout.projectDirectory.dir("schemas").asFile
        val snapshots = project.fileTree(schemaRoot).matching {
            include("**/6.json")
        }.files
        check(snapshots.size == 1) {
            "Expected exactly one generated Room v6 schema under app/schemas; found ${snapshots.size}"
        }
        val snapshot = snapshots.single().readText()
        check(snapshot.contains("\"version\": 6") || snapshot.contains("\"version\":6")) {
            "Generated Room schema does not declare version 6"
        }
        val relativePath = snapshots.single().relativeTo(project.projectDir).invariantSeparatorsPath
        check(relativePath.contains("com.horchestra.data.AppDatabase")) {
            "Generated Room schema is not under the AppDatabase package directory: $relativePath"
        }
        println("Verified generated Room schema: $relativePath")
    }
}
