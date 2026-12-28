// Google's copy of Maven Central comes first, as in build.gradle.kts: Central answers 429 (Too Many Requests) to busy CI runners.
pluginManagement { repositories { google(); maven("https://maven-central.storage-download.googleapis.com/maven2/"); mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement { repositories { google(); maven("https://maven-central.storage-download.googleapis.com/maven2/"); mavenCentral() } }
rootProject.name = "wear-tile-host"
