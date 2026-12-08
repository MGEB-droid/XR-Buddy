// Artemis (ClassicOldSong's Moonlight fork, GPL-3.0) built as a library from the submodule in
// third_party/artemis (our fork, branch xr-buddy). Sources, resources and the native core come
// from there unchanged; only the manifest is ours (src/main/AndroidManifest.xml): no launcher
// entry, no Application class, and its screens kept in their own task for the glasses display.
plugins {
    alias(libs.plugins.android.library)
}

val artemis = rootProject.file("third_party/artemis/app")

android {
    namespace = "com.limelight"
    ndkVersion = "27.3.13750724"
    compileSdk {
        version = release(36) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        minSdk = 35
        ndk { abiFilters += "arm64-v8a" }
        externalNativeBuild { ndkBuild { arguments += "PRODUCT_FLAVOR=nonRoot" } }

        // What the app module's BuildConfig and flavors gave Artemis.
        buildConfigField("boolean", "ROOT_BUILD", "false")
        buildConfigField("String", "VERSION_NAME", "\"20.2.6-xrbuddy\"")
        resValue("string", "app_label", "Moonlight")
        resValue("string", "app_label_root", "Moonlight (Root)")
        resValue("string", "app_label_game", "Moonlight (Game)")
        resValue("string", "obtainium_app_url", "https://github.com/Nargarnd/moonlight-android")
    }

    // The id of the app this library ends up in (its provider authorities and accessibility filter
    // use it): the debug app has its own id, see app/build.gradle.kts.
    val baseId = providers.gradleProperty("xrbuddy.applicationId").get()
    buildTypes {
        debug { buildConfigField("String", "APPLICATION_ID", "\"$baseId${providers.gradleProperty("xrbuddy.debugSuffix").get()}\"") }
        release { buildConfigField("String", "APPLICATION_ID", "\"$baseId\"") }
    }

    buildFeatures {
        buildConfig = true
        resValues = true
    }

    sourceSets {
        getByName("main") {
            manifest.srcFile("src/main/AndroidManifest.xml")
            java.directories += artemis.resolve("src/main/java").path
            res.directories += artemis.resolve("src/main/res").path
            assets.directories += artemis.resolve("src/main/assets").path
        }
    }

    externalNativeBuild {
        ndkBuild {
            path = artemis.resolve("src/main/jni/Android.mk")
        }
    }

    compileOptions {
        encoding = "UTF-8"
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    lint {
        disable += "MissingTranslation"
    }
}

dependencies {
    implementation("org.bouncycastle:bcprov-jdk18on:1.81")
    implementation("org.bouncycastle:bcpkix-jdk18on:1.81")
    implementation("org.jcodec:jcodec:0.2.5")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jmdns:jmdns:3.6.1")
    implementation("com.github.cgutman:ShieldControllerExtensions:1.0.1")
    implementation("com.google.code.gson:gson:2.13.1")
    implementation("androidx.annotation:annotation:1.9.1")
    implementation("androidx.cardview:cardview:1.0.0")
    // Game is an AppCompatActivity, and the app works with it directly (its in-stream menu).
    api("androidx.appcompat:appcompat:1.7.1")
    implementation("androidx.preference:preference:1.2.1")
    implementation("androidx.recyclerview:recyclerview:1.4.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("com.github.ByteHamster:SearchPreference:v2.5.1")
}
