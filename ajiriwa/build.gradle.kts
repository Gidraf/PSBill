plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// ── Compile-time modules (tick/untick in ../modules.properties) ─────────────
extra["featureModules.app"] = "ajiriwa"
extra["featureModules.catalogue"] = listOf(
    "dashboard", "orders", "sms", "wifi", "printing", "arcade",
    "customers", "catalogue", "properties", "marketing", "stock",
)
// These still live inside MainActivity: excluded builds hide + skip them at runtime.
extra["featureModules.builtIn"] = listOf("wifi", "arcade")
extra["featureModules.package"] = "com.example.psbill.core"
extra["featureModules.featurePkg"] = "com.example.psbill.modules"
extra["featureModules.baseClass"] = "FeatureModule"

// ── Who the build is for (owner 2026-12-01): -Pajiriwa.variant=attendant|owner ───────────────
// attendant (default) = the business phone: every module, SMS / call log / contacts / location.
// owner = owners' and admins' PERSONAL phones: the same screens, but NO sensitive permission at
// all. The phone-data modules are never compiled in and src/owner/AndroidManifest.xml removes
// anything left; the build fails if the merged manifest still has one (verify*OwnerPermissions).
val appVariant: String = (findProperty("ajiriwa.variant") as String?)?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: "attendant"
if (appVariant !in listOf("attendant", "owner")) throw GradleException("ajiriwa.variant must be attendant or owner, not '$appVariant'")
val ownerExcludedModules = listOf("sms")   // phone SMS gateway, M-Pesa capture, call log, contacts sync
extra["featureModules.variant"] = appVariant
if (appVariant == "owner") extra["featureModules.exclude"] = ownerExcludedModules
extra["featureModules.extraManifests"] = listOf(file("src/$appVariant/AndroidManifest.xml"))
apply(from = rootProject.file("gradle/feature-modules.gradle.kts"))

@Suppress("UNCHECKED_CAST")
val enabledModules = extra["featureModules.enabled"] as List<String>
val moduleManifest = extra["featureModules.manifest"] as File?
val moduleGenSrc = extra["featureModules.genSrc"] as File

// ── Brand: launcher icon + app name (src/brands/<brand>/res, made by tools/icons/make_icons.py) ──
// -Pajiriwa.brand=ajiriwa|housing|resume wins; otherwise a build with Properties but no Orders
// is a housing app, everything else is the Ajiriwa business app.
val appBrand: String = (findProperty("ajiriwa.brand") as String?)?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
    ?: if ("properties" in enabledModules && "orders" !in enabledModules) "housing" else "ajiriwa"
if (!file("src/brands/$appBrand/res").exists()) throw GradleException("Unknown ajiriwa.brand '$appBrand' (see src/brands/)")
logger.lifecycle("[ajiriwa] brand: $appBrand")

// Launcher name says who the APK is for, so an owner build is never mistaken for the business phone's app:
// "Ajiriwa Attendant" / "Ajiriwa Owner" (brand name from src/brands/<brand>/res/values/strings.xml).
val brandAppName: String = Regex("""<string name="app_name">([^<]+)</string>""")
    .find(file("src/brands/$appBrand/res/values/strings.xml").readText())?.groupValues?.get(1)?.trim() ?: "Ajiriwa"
val appLabel = "$brandAppName ${if (appVariant == "owner") "Owner" else "Attendant"}"
logger.lifecycle("[ajiriwa] launcher name: $appLabel")

// ── Release version + signing (set by tools/server-build; local builds stay 1 / unsigned) ──
val releaseVersionCode = (findProperty("appVersionCode") as String?)?.toIntOrNull() ?: 1
val releaseVersionName = (findProperty("appVersionName") as String?) ?: "1.0"
val releaseKeystore = System.getenv("ANDROID_KEYSTORE_PATH")?.let { file(it) }?.takeIf { it.exists() }

android {
    namespace = "com.example.psbill"
    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            it.systemProperty("roborazzi.test.record", "true")
            it.systemProperty("robolectric.graphicsMode", "NATIVE")
            // screenshot tests only run when asked: -Pscreens
            if (!project.hasProperty("screens")) it.exclude("**/screenshots/**")
            it.maxHeapSize = "3g"
            // behind a TLS-inspecting proxy Robolectric's runtime download needs the same trust store as Gradle
            System.getProperty("javax.net.ssl.trustStore")?.let { ts ->
                it.systemProperty("javax.net.ssl.trustStore", ts)
                it.systemProperty("javax.net.ssl.trustStorePassword", System.getProperty("javax.net.ssl.trustStorePassword") ?: "changeit")
            }
        }
    }
    compileSdk = 35

    defaultConfig {
        applicationId = "com.example.psbill.mobile"
        minSdk = 21
        targetSdk = 35
        versionCode = releaseVersionCode
        versionName = releaseVersionName
        manifestPlaceholders["appLabel"] = appLabel

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        if (releaseKeystore != null) create("release") {
            storeFile = releaseKeystore
            storePassword = System.getenv("ANDROID_KEYSTORE_PASSWORD")
            keyAlias = System.getenv("ANDROID_KEY_ALIAS")
            keyPassword = System.getenv("ANDROID_KEY_PASSWORD") ?: System.getenv("ANDROID_KEYSTORE_PASSWORD")
        }
    }

    buildTypes {
        release {
            signingConfigs.findByName("release")?.let { signingConfig = it }
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        compose = true
    }

    sourceSets {
        getByName("main") {
            kotlin.directories.add(moduleGenSrc.path)
            res.directories.add("src/brands/$appBrand/res")
            enabledModules.forEach { module ->
                kotlin.directories.add("src/module/$module/java")
                if (file("src/module/$module/res").exists()) res.directories.add("src/module/$module/res")
            }
        }
        // Module manifests (permissions, services, receivers) are merged as a
        // build-type overlay so the AGP manifest merger handles them normally.
        if (moduleManifest != null) {
            listOf("debug", "release").forEach { getByName(it).manifest.srcFile(moduleManifest) }
        }
    }
}

// Owner build: refuse an APK whose merged manifest still asks for a sensitive permission.
val ownerForbiddenPermissions = listOf(
    "READ_SMS", "RECEIVE_SMS", "SEND_SMS", "WRITE_SMS", "RECEIVE_MMS", "RECEIVE_WAP_PUSH",
    "READ_CALL_LOG", "WRITE_CALL_LOG", "PROCESS_OUTGOING_CALLS", "CALL_PHONE", "ANSWER_PHONE_CALLS",
    "READ_CONTACTS", "WRITE_CONTACTS", "GET_ACCOUNTS", "READ_PHONE_STATE", "READ_PHONE_NUMBERS",
    "ACCESS_FINE_LOCATION", "ACCESS_COARSE_LOCATION", "ACCESS_BACKGROUND_LOCATION", "FOREGROUND_SERVICE_LOCATION",
    "ACCESS_MEDIA_LOCATION", "BIND_NOTIFICATION_LISTENER_SERVICE", "BIND_ACCESSIBILITY_SERVICE",
    "QUERY_ALL_PACKAGES", "PACKAGE_USAGE_STATS", "RECORD_AUDIO", "BODY_SENSORS", "ACTIVITY_RECOGNITION",
    "MANAGE_EXTERNAL_STORAGE",
).map { "android.permission.$it" }

if (appVariant == "owner") {
    androidComponents {
        onVariants { v ->
            val manifest = v.artifacts.get(com.android.build.api.artifact.SingleArtifact.MERGED_MANIFEST)
            val forbidden = ownerForbiddenPermissions
            val verify = tasks.register("verify${v.name.replaceFirstChar(Char::uppercaseChar)}OwnerPermissions") {
                group = "verification"
                description = "Fails when the owner APK's merged manifest asks for a sensitive permission."
                inputs.file(manifest)
                doLast {
                    val text = manifest.get().asFile.readText()
                    val asked = Regex("<uses-permission[^>]*android:name=\"([^\"]+)\"").findAll(text).map { it.groupValues[1] }.toSet()
                    val found = forbidden.filter { it in asked } +
                        if (Regex("foregroundServiceType=\"[^\"]*location").containsMatchIn(text)) listOf("location foreground service") else emptyList()
                    if (found.isNotEmpty()) throw GradleException("Owner build must not ask for: ${found.joinToString()}")
                    logger.lifecycle("[ajiriwa] owner ${v.name}: no sensitive permission in the merged manifest")
                }
            }
            tasks.matching { it.name == "assemble${v.name.replaceFirstChar(Char::uppercaseChar)}" }.configureEach { dependsOn(verify) }
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.material)
    implementation(libs.androidx.activity)
    implementation(libs.androidx.constraintlayout)
    
    // Compose
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.activity.compose)
    implementation("androidx.compose.material3:material3:1.2.1")
    implementation("androidx.print:print:1.1.0-beta01")
    
    // Networking & Utilities
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    implementation("com.google.zxing:core:3.5.3")
    
    // CameraX and ML Kit Barcode Scanning
    implementation("androidx.camera:camera-camera2:1.3.1")
    implementation("androidx.camera:camera-lifecycle:1.3.1")
    implementation("androidx.camera:camera-view:1.3.1")
    implementation("com.google.mlkit:barcode-scanning:17.2.0")
    implementation("com.google.android.gms:play-services-location:21.3.0")
    // shared UI (shell, board, kit, meters) uses the extended icons in every build, not only with properties
    implementation("androidx.compose.material:material-icons-extended")
    
    // photos (customer page, WhatsApp, business photos) + OpenStreetMap (routes, houses) in every build
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("org.osmdroid:osmdroid-android:6.1.20")

    testImplementation(libs.junit)
    // UI pictures without an emulator: ./gradlew :ajiriwa:testDebugUnitTest -Pscreens (see docs/SCREENSHOTS.md)
    testImplementation("org.robolectric:robolectric:4.15.1")
    testImplementation("io.github.takahirom.roborazzi:roborazzi:1.46.1")
    testImplementation("io.github.takahirom.roborazzi:roborazzi-compose:1.46.1")
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    debugImplementation(libs.androidx.compose.ui.tooling)
}
