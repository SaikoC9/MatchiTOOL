import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val ksProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.isFile) f.inputStream().use { load(it) }
}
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
        targetSdk = 28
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
                if (sp != null && ka != null && kp != null) {
                    storeFile = rootProject.file(file.removePrefix("../"))
                    storePassword = sp
                    keyAlias = ka
                    keyPassword = kp
                }
            }
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            isDebuggable = false
            proguardFiles(getDefaultProguardFile("proguard-android.txt"), "proguard-rules.pro")
        }
        all {
            if (ksValue("storeFile", "MATCHI_KEYSTORE_FILE") != null) signingConfig = signingConfigs.getByName("matchi")
            else if (name == "release") {
                logger.warn("WARNING: no keystore configured - this release APK is signed with the DEBUG key and cannot update a permanently signed install.")
                signingConfig = signingConfigs.getByName("debug")
            }
        }
    }
    testOptions { unitTests.isReturnDefaultValues = true }   // android.util.Log etc. are no-ops in JVM unit tests instead of throwing "not mocked"
    lint { disable += listOf("ExpiredTargetSdkVersion", "OldTargetApi", "InvalidPackage") }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    packaging {
        resources {
            excludes += setOf("META-INF/INDEX.LIST", "META-INF/io.netty.versions.properties", "META-INF/versions/9/previous-compilation-data.bin")
            pickFirsts += setOf("META-INF/DEPENDENCIES", "META-INF/LICENSE*", "META-INF/NOTICE*", "META-INF/{AL2.0,LGPL2.1}")
        }
    }
}

val ktorVersion = "3.0.3"
dependencies {
    implementation("io.ktor:ktor-server-core:$ktorVersion")
    implementation("io.ktor:ktor-server-netty:$ktorVersion")
    implementation("dev.mobile:dadb:2.0.0")
    implementation("eu.agno3.jcifs:jcifs-ng:2.1.10") { exclude(group = "org.slf4j") }

    testImplementation("junit:junit:4.13.2")
    testImplementation("io.ktor:ktor-server-test-host:$ktorVersion")   // testApplication + the test HTTP client
    testImplementation("org.json:json:20240303")                       // android.jar's org.json is a stub that throws in unit tests
}

gradle.taskGraph.whenReady {
    if (ksIncomplete && allTasks.any { it.name.startsWith("validateSigning") || it.name.startsWith("sign") })
        throw GradleException("Keystore file is set but MATCHI_KEYSTORE_PASSWORD, MATCHI_KEY_ALIAS or MATCHI_KEY_PASSWORD (or storePassword/keyAlias/keyPassword in keystore.properties) is missing or empty.")
}
