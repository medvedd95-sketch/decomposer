plugins { id("com.android.application") }
android { namespace = "ru.decomposer.app"; compileSdk = 35
 defaultConfig { applicationId = "ru.decomposer.app"; minSdk = 26; targetSdk = 35; versionCode = 31; versionName = "0.31" }
 compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
}
dependencies {
    implementation("com.google.android.gms:play-services-auth:21.5.0")
}
