plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.feedglance.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.feedglance.app"
        minSdk = 26
        targetSdk = 35
        // Each GitHub build gets the next number, which the in-app update check compares.
        val build = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1
        versionCode = build
        versionName = "1.0 (build $build)"
    }

    // Release signing: GitHub decrypts app/release.jks.enc with the SIGNING_PASSPHRASE secret
    // and passes the file and passphrase in. Builds without them are signed with a debug key.
    val keystorePath = System.getenv("SIGNING_KEYSTORE")
    val keystorePass = System.getenv("SIGNING_PASSPHRASE")
    signingConfigs {
        if (keystorePath != null && keystorePass != null) {
            create("release") {
                storeFile = file(keystorePath)
                storePassword = keystorePass
                keyAlias = "feedglance"
                keyPassword = keystorePass
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.work:work-runtime-ktx:2.10.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.swiperefreshlayout:swiperefreshlayout:1.1.0")
    implementation("androidx.dynamicanimation:dynamicanimation:1.0.0")   // spring motion
    implementation("io.coil-kt:coil:2.7.0")                                // pictures in lists and the viewer
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jsoup:jsoup:1.18.1")                               // finding feeds on web pages, cleaning articles
    implementation("androidx.browser:browser:1.8.0")                       // browser tabs inside the app
    implementation("androidx.media3:media3-exoplayer:1.5.1")               // podcasts
    implementation("androidx.media3:media3-session:1.5.1")                 // podcast controls in notifications
}
