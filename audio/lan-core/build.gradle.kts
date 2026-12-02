plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}

// Núcleo do modo Multicaixas Wi-Fi: protocolo, criptografia, relógio, DSP por caixa e reprodução agendada.
// minSdk 24 para que celulares antigos possam rodar o SLT Receiver.
android {
    namespace = "br.com.smellsliketech.audiohub.audio.lan"
    compileSdk = 36

    defaultConfig {
        minSdk = 24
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
    implementation(libs.androidx.core.ktx)
    api(libs.kotlinx.coroutines.android)
    testImplementation(libs.junit)
}
