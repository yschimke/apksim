plugins {
  id("com.android.application") version "9.1.1"
}

android {
  namespace = "dev.apksim.nearby"
  compileSdk = 37

  defaultConfig {
    applicationId = "dev.apksim.nearby"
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
  implementation("com.google.android.gms:play-services-nearby:${providers.gradleProperty("nearby").getOrElse("19.5.1")}")
  androidTestImplementation("junit:junit:4.13.2")
  androidTestImplementation("androidx.test:runner:1.6.2")
  androidTestImplementation("androidx.test.ext:junit:1.2.1")
}
