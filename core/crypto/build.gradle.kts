plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "app.yunxia.core.crypto"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }
    defaultConfig {
        minSdk = 26
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    // Lightweight API only: XSalsa20, Poly1305 and SCrypt. Never registered as a JCA provider.
    implementation(libs.bouncycastle.prov)
    testImplementation(libs.junit)
}
