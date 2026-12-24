plugins {
  id("com.android.application") version "9.1.1"
}

val wallet = providers.gradleProperty("wallet").getOrElse("20.0.0")

android {
  namespace = "dev.apksim.wallet"
  compileSdk = 36

  defaultConfig {
    applicationId = "dev.apksim.wallet"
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

  // The older clients have no callbacks.
  if (!wallet.startsWith("19.")) {
    sourceSets["main"].java.srcDir("src/callbacks/java")
    sourceSets["androidTest"].java.srcDir("src/androidTestCallbacks/java")
  }
}

dependencies {
  implementation("com.google.android.gms:play-services-wallet:$wallet")
  implementation("com.google.android.gms:play-services-pay:${providers.gradleProperty("pay").getOrElse("16.5.0")}")
  androidTestImplementation("junit:junit:4.13.2")
  androidTestImplementation("androidx.test:runner:1.6.2")
  androidTestImplementation("androidx.test.ext:junit:1.2.1")
}
