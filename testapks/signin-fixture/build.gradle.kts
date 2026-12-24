plugins {
  id("com.android.application") version "9.1.1"
}

android {
  namespace = "dev.apksim.signin"
  compileSdk = 36

  defaultConfig {
    applicationId = "dev.apksim.signin"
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
  // -PauthClient=20.7.0 for another release of the client; 22.0.0 dropped GoogleSignIn
  val client = providers.gradleProperty("authClient").getOrElse("21.6.0")
  implementation("com.google.android.gms:play-services-auth:$client")
  implementation("com.google.android.libraries.identity.googleid:googleid:1.2.1")
  implementation("androidx.credentials:credentials:1.5.0")
  implementation("androidx.credentials:credentials-play-services-auth:1.5.0")
  androidTestImplementation("junit:junit:4.13.2")
  androidTestImplementation("androidx.test:runner:1.6.2")
  androidTestImplementation("androidx.test.ext:junit:1.2.1")
}
