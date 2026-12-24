plugins {
  id("com.android.application") version "9.1.1"
}

android {
  namespace = "dev.apksim.utilities"
  compileSdk = 36

  defaultConfig {
    applicationId = "dev.apksim.utilities"
    minSdk = 26
    targetSdk = 36
    versionCode = 1
    versionName = "1.0"
    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
  }

  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
  }
}

dependencies {
  implementation("com.google.android.gms:play-services-ads-identifier:18.3.0")
  implementation("com.google.android.gms:play-services-appset:16.1.0")
  implementation("com.google.android.gms:play-services-auth-api-phone:18.3.1")
  implementation("com.google.android.gms:play-services-auth-blockstore:16.4.0")
  implementation("com.google.android.gms:play-services-code-scanner:16.1.0")
  implementation("com.android.installreferrer:installreferrer:2.2")
  androidTestImplementation("junit:junit:4.13.2")
  androidTestImplementation("androidx.test:runner:1.6.2")
  androidTestImplementation("androidx.test.ext:junit:1.2.1")
}
