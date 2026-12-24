plugins {
  id("com.android.application") version "9.1.1"
}

android {
  namespace = "dev.apksim.playstore"
  compileSdk = 36

  defaultConfig {
    applicationId = "dev.apksim.playstore"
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
  // -PbillingClient=7.1.1 for another release of the client, 7 or later
  val billing = providers.gradleProperty("billingClient").getOrElse("9.2.1")
  implementation("com.android.billingclient:billing:$billing")
  implementation("com.google.android.play:app-update:2.1.0")
  implementation("com.google.android.play:review:2.0.2")
  implementation("com.google.android.play:integrity:${providers.gradleProperty("integrity").getOrElse("1.7.0")}")
  androidTestImplementation("junit:junit:4.13.2")
  androidTestImplementation("androidx.test:runner:1.6.2")
  androidTestImplementation("androidx.test.ext:junit:1.2.1")
}
