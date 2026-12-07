plugins {
    id("com.android.application") version "8.7.3"
    id("org.jetbrains.kotlin.android") version "2.1.0"
}

android {
    namespace = "com.askmitten.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.askmitten.app"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "0.1"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    // Android's org.json is a stub in local unit tests; the app itself uses the platform's copy.
    testImplementation("org.json:json:20240303")
}

// SkillsTest reads the bundled cards and AGENTS.md from src/main/assets, so an edited card must rerun the tests.
tasks.withType<Test>().configureEach { inputs.dir("src/main/assets") }
