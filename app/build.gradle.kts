import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// One permanent signing key for every build (debug and release), so updates can be installed over each other.
// Local: keystore.properties in the project root. CI: MATCHI_* environment variables (GitHub Secrets).
val ksProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.isFile) f.inputStream().use { load(it) }
}
// One source of truth for the version: version.properties in the project root (also read by scripts/build-web.js and the release workflow).
val versionProps = Properties().apply { rootProject.file("version.properties").inputStream().use { load(it) } }
fun ksValue(key: String, env: String): String? = (ksProps.getProperty(key) ?: System.getenv(env))?.takeIf { it.isNotBlank() }   // an empty secret counts as missing
val ksIncomplete = ksValue("storeFile", "MATCHI_KEYSTORE_FILE") != null &&
    (ksValue("storePassword", "MATCHI_KEYSTORE_PASSWORD") == null || ksValue("keyAlias", "MATCHI_KEY_ALIAS") == null || ksValue("keyPassword", "MATCHI_KEY_PASSWORD") == null)
android {
    namespace = "com.matchi.tool"
    compileSdk = 34
    defaultConfig {
        applicationId = "com.matchi.tool"
        minSdk = 26
        targetSdk = 28   // old target: keeps legacy /sdcard + exec behaviour working on router firmware
        versionCode = versionProps.getProperty("VERSION_CODE").trim().toInt()
        versionName = versionProps.getProperty("VERSION_NAME").trim()
    }
    signingConfigs {
        create("matchi") {
            val file = ksValue("storeFile", "MATCHI_KEYSTORE_FILE")
            if (file != null) {
                val sp = ksValue("storePassword", "MATCHI_KEYSTORE_PASSWORD")
                val ka = ksValue("keyAlias", "MATCHI_KEY_ALIAS")
                val kp = ksValue("keyPassword", "MATCHI_KEY_PASSWORD")
                // Incomplete settings are reported only when a task really signs (see the taskGraph check below), so unit tests
                // and other tasks that never sign still run when only the keystore file is set.
                if (sp != null && ka != null && kp != null) {
                // Paths in keystore.properties may start with "../" (relative to app/); they are resolved from the project root.
                    storeFile = rootProject.file(file.removePrefix("../"))
                    storePassword = sp
                    keyAlias = ka
                    keyPassword = kp
                }
            }
        }
    }
    buildTypes {
        // Releases must never be debuggable (a debuggable APK exposes the app's private data through `run-as`).
        // Release builds shrink unused code/resources, obfuscate (rename) MatchiTOOL's own classes and members, and optimise
        // (see proguard-rules.pro for what stays readable and why that's still safe). This means app/build/outputs/mapping/release/mapping.txt
        // from THIS EXACT build must be kept to read a crash trace pulled off a device; CI uploads it as a private artifact, named by
        // versionCode (never publish it - that undoes the obfuscation for anyone who downloads the public release). If a release build
        // ever misbehaves on the device and you need to rule shrinking/obfuscation out: set isMinifyEnabled and isShrinkResources to false here.
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            isDebuggable = false
            proguardFiles(getDefaultProguardFile("proguard-android.txt"), "proguard-rules.pro")
        }
        // A build without the keystore falls back to the default debug key (and cannot update a permanently signed install).
        // Without the keystore a RELEASE build used to come out unsigned (app-release-unsigned.apk), which the updater and Android both
        // reject ("The APK has no valid signature"). It now falls back to the debug key, like debug builds do.
        all {
            if (ksValue("storeFile", "MATCHI_KEYSTORE_FILE") != null) signingConfig = signingConfigs.getByName("matchi")
            else if (name == "release") {
                logger.warn("WARNING: no keystore configured - this release APK is signed with the DEBUG key and cannot update a permanently signed install.")
                signingConfig = signingConfigs.getByName("debug")
            }
        }
    }
    // targetSdk 28 is deliberate (router firmware); without this the release lint gate rejects it as "expired".
    // InvalidPackage: Netty (Ktor) names JDK classes Android does not have (java.lang.management, javax.naming); it never calls them on Android.
    lint { disable += listOf("ExpiredTargetSdkVersion", "OldTargetApi", "InvalidPackage") }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    // Ktor + Netty jars carry the same META-INF files; the build fails on duplicates without this.
    packaging {
        resources {
            excludes += setOf("META-INF/INDEX.LIST", "META-INF/io.netty.versions.properties", "META-INF/versions/9/previous-compilation-data.bin")
            pickFirsts += setOf("META-INF/DEPENDENCIES", "META-INF/LICENSE*", "META-INF/NOTICE*", "META-INF/{AL2.0,LGPL2.1}")
        }
    }
}

// Ktor 3.0.3 is the version the F50 proof ran (Netty + HTTPS). It is built for Kotlin 2.0.x, like the plugin in build.gradle.kts.
val ktorVersion = "3.0.3"
dependencies {
    implementation("io.ktor:ktor-server-core:$ktorVersion")
    implementation("io.ktor:ktor-server-netty:$ktorVersion")
    testImplementation("junit:junit:4.13.2")
    testImplementation("io.ktor:ktor-server-test-host:$ktorVersion")
    // android.jar only has stubs for org.json, which throw in JVM unit tests; NetPolicy.parse needs the real parser.
    testImplementation("org.json:json:20260814")
}

// Clear message instead of an obscure signing error: only when a signing task is part of this build.
gradle.taskGraph.whenReady {
    if (ksIncomplete && allTasks.any { it.name.startsWith("validateSigning") || it.name.startsWith("sign") })
        throw GradleException("Keystore file is set but MATCHI_KEYSTORE_PASSWORD, MATCHI_KEY_ALIAS or MATCHI_KEY_PASSWORD (or storePassword/keyAlias/keyPassword in keystore.properties) is missing or empty.")
}
