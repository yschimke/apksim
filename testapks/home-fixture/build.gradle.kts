plugins {
  id("com.android.application") version "9.1.1"
}

android {
  namespace = "dev.apksim.home"
  compileSdk = 37

  defaultConfig {
    applicationId = "dev.apksim.home"
    minSdk = 26
    targetSdk = 36
    versionCode = 1
    versionName = "1.0"
    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
  }

  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
    isCoreLibraryDesugaringEnabled = true
  }
}

dependencies {
  coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")
  implementation("com.google.android.gms:play-services-home:${providers.gradleProperty("home").getOrElse("16.0.0")}")
  implementation("com.google.android.gms:play-services-threadnetwork:${providers.gradleProperty("thread").getOrElse("16.3.0")}")
  implementation("androidx.lifecycle:lifecycle-process:2.8.7")  // suppressHalfSheetNotification uses it
  androidTestImplementation("junit:junit:4.13.2")
  androidTestImplementation("androidx.test:runner:1.6.2")
  androidTestImplementation("androidx.test.ext:junit:1.2.1")
}
