plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.compose.compiler)
  alias(libs.plugins.kotlin.serialization)
}

// Package only the reviewed examples. Other local scripts may contain private configuration.
val exampleAssets = layout.buildDirectory.dir("generated/notiwatcher/exampleAssets")
val bundleExamples by tasks.registering(Sync::class) {
  from(rootProject.file("examples")) { include("weverse.js", "xiaohongshu-order.js") }
  into(exampleAssets)
}

android {
  namespace = "com.example.notiwatcher"
  compileSdk = 36
  defaultConfig {
    applicationId = "com.example.notiwatcher"
    minSdk = 24
    targetSdk = 36
    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    versionCode = 1
    versionName = "1.0"
  }

  sourceSets.getByName("main").assets.directories.add(exampleAssets.get().asFile.absolutePath)
  sourceSets.getByName("test").resources.directories.add("../examples")

  buildTypes {
    release {
      isMinifyEnabled = false
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
    }
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
  }
  buildFeatures {
    compose = true
    aidl = false
    buildConfig = false
    shaders = false
  }

  packaging {
    resources {
      excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
  }
}

tasks.named("preBuild") { dependsOn(bundleExamples) }

kotlin {
  jvmToolchain(17)
}

dependencies {
  val composeBom = platform(libs.androidx.compose.bom)
  implementation(composeBom)
  androidTestImplementation(composeBom)

  // Core Android dependencies
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.work.runtime)
  implementation(libs.quickjs.android)
  implementation(libs.kotlinx.serialization.json)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.activity.compose)

  // Arch Components
  implementation(libs.androidx.lifecycle.runtime.compose)

  // Compose
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.compose.material3)
  // Tooling
  debugImplementation(libs.androidx.compose.ui.tooling)
  // Instrumented tests
  androidTestImplementation(libs.androidx.compose.ui.test.junit4)
  debugImplementation(libs.androidx.compose.ui.test.manifest)

  // Local tests
  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)

  // Instrumented tests: jUnit rules and runners
  androidTestImplementation(libs.androidx.test.core)
  androidTestImplementation(libs.androidx.test.ext.junit)
  androidTestImplementation(libs.androidx.test.runner)
  androidTestImplementation(libs.androidx.test.espresso.core)
}

val quickJsVersion = libs.versions.quickjs.get()
configurations.matching { it.name.endsWith("UnitTestRuntimeClasspath") }.configureEach {
  resolutionStrategy.dependencySubstitution {
    substitute(module("io.github.dokar3:quickjs-kt-android"))
      .using(module("io.github.dokar3:quickjs-kt-jvm:$quickJsVersion"))
  }
}
