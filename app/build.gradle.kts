plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.example.screenrec"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.vortice.app2"   // app aparte de la v1 (com.vortice.rec): se pueden tener las dos
        minSdk = 26          // Android 8+. El audio interno solo existe desde Android 10 (se desactiva antes)
        targetSdk = 34
        versionCode = 20
        versionName = "2.0.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Firma con la clave de depuración para poder instalarlo directamente.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
}

dependencies {
    // Editor de video y reproductor (Media3). Todo el trabajo pesado lo hace el hardware del teléfono.
    implementation("androidx.media3:media3-transformer:1.3.1")
    implementation("androidx.media3:media3-effect:1.3.1")
    implementation("androidx.media3:media3-common:1.3.1")
    implementation("androidx.media3:media3-exoplayer:1.3.1")
    implementation("androidx.media3:media3-ui:1.3.1")
    // Código QR para abrir el enlace de la transmisión
    implementation("com.google.zxing:core:3.5.3")
    // Reconocimiento de voz sin internet para los subtítulos automáticos (Apache-2.0)
    implementation("com.alphacephei:vosk-android:0.3.47")
    implementation("net.java.dev.jna:jna:5.13.0@aar")
}
