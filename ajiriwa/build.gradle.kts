import java.awt.Color as AwtColor
import java.awt.GradientPaint
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.util.Properties
import javax.imageio.ImageIO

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
// ── What the business switched off (CVPAP phone_features; -Pajiriwa.modules=...,no_sms,no_contacts,no_location) ──
// The permission is not in the APK at all, so Android never asks. Both SMS and contacts off = CVPAP leaves the sms
// module out too. READ_PHONE_STATE picks the SIM for sending SMS, so it goes only with the call log AND SMS off.
val limitMap = mapOf(
    "no_sms" to listOf("READ_SMS", "RECEIVE_SMS", "SEND_SMS", "WRITE_SMS", "RECEIVE_MMS", "RECEIVE_WAP_PUSH").map { "android.permission.$it" } +
        listOf(".ComposeSmsActivity", ".HeadlessSmsSendService", ".AllSmsReceiver", ".MmsReceiver", ".SmsDispatcherService"),
    "no_contacts" to listOf("READ_CONTACTS", "WRITE_CONTACTS", "READ_CALL_LOG", "WRITE_CALL_LOG").map { "android.permission.$it" },
    "no_location" to listOf("ACCESS_FINE_LOCATION", "ACCESS_COARSE_LOCATION", "ACCESS_BACKGROUND_LOCATION",
        "FOREGROUND_SERVICE_LOCATION").map { "android.permission.$it" },
)
extra["featureModules.limits"] = limitMap
val askedLimits = (findProperty("ajiriwa.modules") as String?).orEmpty().split(',').map { it.trim() }.filter { it in limitMap }
extra["featureModules.extraManifests"] = listOf(file("src/$appVariant/AndroidManifest.xml")) +
    (if (appVariant != "owner" && "no_location" in askedLimits) listOf(file("src/no_location/AndroidManifest.xml")) else emptyList())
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
// ── White label (owner 2026-12-05): -Pajiriwa.brandFile=<brand.properties> (written by the builder agent from
// CVPAP app_brand: name, color #RRGGBB, icon = the partner's logo PNG). Generates a res dir that REPLACES
// src/brands/<brand>/res: app_name, a background in the partner's colour, the logo as the launcher foreground (no
// logo = the brand's own mark on their colour). Launcher: "<Name>" on the business phone, "<Name> Owner" on the
// owner build. Same applicationId + signing key, so it installs over the shared build.
val brandProps: Properties? = (findProperty("ajiriwa.brandFile") as String?)?.trim()?.takeIf { it.isNotEmpty() }
    ?.let { path -> file(path).takeIf { it.exists() } ?: throw GradleException("ajiriwa.brandFile not found: $path") }
    ?.let { f -> Properties().apply { f.reader(Charsets.UTF_8).use { load(it) } } }
val whiteLabelName: String? = brandProps?.getProperty("name")?.trim()?.replace(Regex("[^A-Za-z0-9 &'.\\-]"), "")
    ?.take(30)?.trim()?.takeIf { it.isNotEmpty() }
val whiteLabelRes: File? = brandProps?.let { props ->
    System.setProperty("java.awt.headless", "true")
    val out = layout.buildDirectory.dir("generated/whiteLabel/res").get().asFile
    out.deleteRecursively()
    val hex = props.getProperty("color")?.trim()?.removePrefix("#")?.takeIf { Regex("[0-9a-fA-F]{6}").matches(it) } ?: "1B5FD0"
    val base = AwtColor(hex.toInt(16))
    val dark = AwtColor((base.red * 0.55).toInt(), (base.green * 0.55).toInt(), (base.blue * 0.55).toInt())
    fun argb(c: AwtColor) = "#FF%02X%02X%02X".format(c.red, c.green, c.blue)
    fun put(rel: String, text: String) = File(out, rel).apply { parentFile.mkdirs(); writeText(text) }
    val esc = (whiteLabelName ?: brandAppName).replace("&", "&amp;").replace("'", "\\'").replace("<", "&lt;")
    put("values/strings.xml", "<resources>\n    <string name=\"app_name\">$esc</string>\n</resources>\n")
    put("drawable-v24/ic_launcher_background.xml", """<?xml version="1.0" encoding="utf-8"?>
<!-- GENERATED (white label) by ajiriwa/build.gradle.kts -->
<vector xmlns:android="http://schemas.android.com/apk/res/android" xmlns:aapt="http://schemas.android.com/aapt"
    android:width="108dp" android:height="108dp" android:viewportWidth="108" android:viewportHeight="108">
    <path android:pathData="M0,0 H108 V108 H0 Z">
        <aapt:attr name="android:fillColor">
            <gradient android:type="linear" android:startX="0" android:startY="0" android:endX="108" android:endY="108">
                <item android:offset="0" android:color="${argb(base)}"/>
                <item android:offset="1" android:color="${argb(dark)}"/>
            </gradient>
        </aapt:attr>
    </path>
</vector>
""")
    val logo: BufferedImage? = props.getProperty("icon")?.trim()?.takeIf { it.isNotEmpty() }
        ?.let { File(it) }?.takeIf { it.exists() }
        ?.let { runCatching { ImageIO.read(it) }.getOrNull() }
    val densities = mapOf("mdpi" to 1.0, "hdpi" to 1.5, "xhdpi" to 2.0, "xxhdpi" to 3.0, "xxxhdpi" to 4.0)
    fun draw(img: BufferedImage, size: Int, box: Double, bg: Boolean, round: Boolean): BufferedImage {
        val o = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
        val g = o.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
        if (bg) {
            g.paint = GradientPaint(0f, 0f, base, size.toFloat(), size.toFloat(), dark)
            if (round) g.fillOval(0, 0, size, size) else g.fillRoundRect(0, 0, size, size, size / 4, size / 4)
        }
        // the logo sits on a white rounded plate so dark and light logos both read on any colour
        val plate = (size * box).toInt()
        val px = (size - plate) / 2
        g.color = AwtColor.WHITE
        g.fillRoundRect(px, px, plate, plate, plate / 3, plate / 3)
        val inner = plate * 0.80
        val scale = minOf(inner / img.width, inner / img.height)
        val w = (img.width * scale).toInt(); val h = (img.height * scale).toInt()
        g.drawImage(img, (size - w) / 2, (size - h) / 2, w, h, null)
        g.dispose()
        return o
    }
    val brandRes = file("src/brands/$appBrand/res")
    if (logo != null) {
        for ((d, f) in densities) {
            val fg = File(out, "mipmap-$d/ic_launcher_fg.png").apply { parentFile.mkdirs() }
            ImageIO.write(draw(logo, (108 * f).toInt(), 0.56, bg = false, round = false), "png", fg)
            ImageIO.write(draw(logo, (48 * f).toInt(), 0.70, bg = true, round = false), "png", File(out, "mipmap-$d/ic_launcher.png"))
            ImageIO.write(draw(logo, (48 * f).toInt(), 0.66, bg = true, round = true), "png", File(out, "mipmap-$d/ic_launcher_round.png"))
        }
        val adaptive = """<?xml version="1.0" encoding="utf-8"?>
<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@drawable/ic_launcher_background" />
    <foreground android:drawable="@mipmap/ic_launcher_fg" />
</adaptive-icon>
"""
        put("mipmap-anydpi-v26/ic_launcher.xml", adaptive)
        put("mipmap-anydpi-v26/ic_launcher_round.xml", adaptive)
    } else {
        // no logo yet: the brand's own white mark on the partner's colour (old launchers keep the brand's pictures)
        brandRes.walkTopDown().filter { it.isFile && (it.name.startsWith("ic_launcher.") || it.name.startsWith("ic_launcher_round.") || it.name == "ic_launcher_foreground.xml") }
            .forEach { it.copyTo(File(out, it.relativeTo(brandRes).path), overwrite = true) }
    }
    logger.lifecycle("[ajiriwa] white label: ${whiteLabelName ?: brandAppName}, #$hex, logo ${if (logo != null) "yes" else "no"}")
    out
}
val appLabel = if (whiteLabelName != null) {
    if (appVariant == "owner") "$whiteLabelName Owner" else whiteLabelName
} else "$brandAppName ${if (appVariant == "owner") "Owner" else "Attendant"}"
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
            res.directories.add(whiteLabelRes?.path ?: "src/brands/$appBrand/res")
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

// A limited build is checked the same way, for what it leaves out.
val limitedPermissions = askedLimits.flatMap { limitMap.getValue(it) }.filter { it.startsWith("android.permission.") }
if (appVariant == "owner" || limitedPermissions.isNotEmpty()) {
    androidComponents {
        onVariants { v ->
            val manifest = v.artifacts.get(com.android.build.api.artifact.SingleArtifact.MERGED_MANIFEST)
            val forbidden = if (appVariant == "owner") ownerForbiddenPermissions else limitedPermissions
            val noLocation = "android.permission.ACCESS_FINE_LOCATION" in forbidden
            val who = if (appVariant == "owner") "Owner build" else "Build with ${askedLimits.joinToString()}"
            val verify = tasks.register("verify${v.name.replaceFirstChar(Char::uppercaseChar)}OwnerPermissions") {
                group = "verification"
                description = "Fails when the owner APK's merged manifest asks for a sensitive permission."
                inputs.file(manifest)
                doLast {
                    val text = manifest.get().asFile.readText()
                    val asked = Regex("<uses-permission[^>]*android:name=\"([^\"]+)\"").findAll(text).map { it.groupValues[1] }.toSet()
                    val found = forbidden.filter { it in asked } +
                        if (noLocation && Regex("foregroundServiceType=\"[^\"]*location").containsMatchIn(text)) listOf("location foreground service") else emptyList()
                    if (found.isNotEmpty()) throw GradleException("$who must not ask for: ${found.joinToString()}")
                    logger.lifecycle("[ajiriwa] $who ${v.name}: none of its left-out permissions in the merged manifest")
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
    // the meter scanner (stock): finds the meter's number window on the phone, offline (model bundled in the APK)
    implementation("com.google.mlkit:text-recognition:16.0.1")
    implementation("androidx.exifinterface:exifinterface:1.3.7")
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
