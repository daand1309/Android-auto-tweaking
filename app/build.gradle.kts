plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val robolectricRuntime: Configuration by configurations.creating
val robolectricDir = layout.buildDirectory.dir("robolectric-runtime")
val syncRobolectricRuntime = tasks.register<Sync>("syncRobolectricRuntime") {
    from(robolectricRuntime)
    into(robolectricDir)
}

// The Rust engine (rust/): for the phone into the APK, and for this computer to compare with Kotlin in the unit tests.
val rustLibs = layout.buildDirectory.dir("rust/jniLibs")
val buildRust = tasks.register<Exec>("buildRust") {
    val rust = rootProject.layout.projectDirectory.dir("rust")
    inputs.files(fileTree(rust) { exclude("target/**") })
    outputs.dir(rustLibs)
    workingDir = rust.asFile
    environment("ANDROID_NDK_HOME", android.ndkDirectory.absolutePath)
    commandLine("cargo", "ndk", "-t", "arm64-v8a", "-t", "x86_64", "--platform", "29", "-o", rustLibs.get().asFile.absolutePath,
        "build", "--release", "--locked", "-p", "bridge")
}
val buildRustForTests = tasks.register<Exec>("buildRustForTests") {
    val rust = rootProject.layout.projectDirectory.dir("rust")
    inputs.files(fileTree(rust) { exclude("target/**") })
    outputs.file(rust.file("target/debug/libbijrijder.so"))
    workingDir = rust.asFile
    commandLine("cargo", "build", "--locked", "-p", "bridge")
}
tasks.configureEach { if (Regex("merge(Debug|Release)JniLibFolders").matches(name)) dependsOn(buildRust) }

android {
    namespace = "com.daand.drivemusic"
    compileSdk = 35
    ndkVersion = "28.2.13676358"
    sourceSets.getByName("main").jniLibs.srcDir(rustLibs)

    defaultConfig {
        applicationId = "com.daand.drivemusic"
        minSdk = 29
        targetSdk = 35
        // CI sets VERSION_CODE to the build number, so every release is newer than the last.
        val buildNumber = System.getenv("VERSION_CODE")?.toIntOrNull() ?: 1
        versionCode = buildNumber
        versionName = "1.$buildNumber"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // Use a real, stable key when the CI secrets are set (see README); otherwise the debug key.
    val keystoreFile = System.getenv("KEYSTORE_FILE")?.let { file(it) }?.takeIf { it.exists() }
    signingConfigs {
        if (keystoreFile != null) {
            create("stable") {
                storeFile = keystoreFile
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = System.getenv("KEY_ALIAS")
                keyPassword = System.getenv("KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            ndk { abiFilters += "arm64-v8a" }   // the phone; the emulator (x86_64) tests the debug build
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("stable") ?: signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    // The map test packs live with the core tests; the app's own tests read the same files.
    sourceSets.getByName("test").resources.srcDir("../core/src/test/resources")
    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all { test ->
            // Use the Android runtime jar Gradle downloaded (cached + retried) instead of letting
            // Robolectric fetch it itself at test time, which is flaky on rate-limited networks.
            test.dependsOn(syncRobolectricRuntime, buildRustForTests)
            test.systemProperty("bijrijder.library", buildRustForTests.get().outputs.files.singleFile.absolutePath)
            test.systemProperty("robolectric.offline", "true")
            test.systemProperty("robolectric.dependency.dir", robolectricDir.get().asFile.absolutePath)
            for (k in listOf("preview", "maps", "shots", "photo", "moment", "route", "speech")) project.findProperty(k)?.let { test.systemProperty(k, it) }
            if (!project.hasProperty("preview")) test.exclude("**/LookPreview*")   // really draws: needs the runtime left out below
        }
    }
    // New lint issues fail the build; the ones already there are recorded in lint-baseline.xml.
    lint {
        baseline = file("lint-baseline.xml")
        warningsAsErrors = true
        // "A newer version is out" checks depend on the day the build runs, not on the code.
        disable += setOf("AndroidGradlePluginVersion", "GradleDependency", "NewerVersionAvailable")
        disable += "ChromeOsAbiSupport"   // one phone, no Chromebook
    }
    packaging.jniLibs.excludes += "**/libmediapipe_tasks_jni.so"   // MediaPipe's pictures and text: 12 MB nobody calls
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation(project(":core"))
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.car.app:app:1.7.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    // The natural voices (LocalVoice). Without what only its other parts use: usage reports to Google (datatransport), Play's
    // model delivery and background jobs (litert-api), the graphics chip.
    implementation("com.google.mediapipe:tasks-audio:1.5.0") {
        exclude(group = "com.google.android.datatransport")
        exclude(group = "com.google.ai.edge.litert", module = "litert-api")
        exclude(group = "com.google.ai.edge.litert", module = "litert-gpu")
    }

    testImplementation("junit:junit:4.13.2")
    testImplementation(testFixtures(project(":core")))
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.8.1")
    testImplementation("org.robolectric:robolectric:4.14.1") {
        // Large native runtime only needed to really draw (LookPreview: -Ppreview=<folder>); the tests use legacy mode instead.
        if (!project.hasProperty("preview")) exclude(group = "org.robolectric", module = "nativeruntime-dist-compat")
    }
    testImplementation("androidx.test:core:1.6.1")
    // Android 15 runtime used by Robolectric (matches targetSdk 35).
    robolectricRuntime("org.robolectric:android-all-instrumented:15-robolectric-12650502-i7")

    androidTestImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test:core:1.6.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
}
