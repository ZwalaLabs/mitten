import java.util.Properties

plugins {
    id("com.android.application") version "8.7.3"
    id("org.jetbrains.kotlin.android") version "2.1.0"
}

// The release key lives outside the repo: ~/.config/mitten/release.properties (scripts/make-keystore.sh writes it) or
// MITTEN_* environment variables, which win. Without all four the release APK is built unsigned.
var signingProblem = "no release key (~/.config/mitten/release.properties, or MITTEN_STORE_FILE, MITTEN_STORE_PASSWORD, MITTEN_KEY_ALIAS and MITTEN_KEY_PASSWORD)"
val releaseSigning: Map<String, String>? = run {
    val file = File(System.getenv("MITTEN_RELEASE_PROPERTIES") ?: "${System.getProperty("user.home")}/.config/mitten/release.properties")
    val props = Properties()
    // UTF-8, not load(InputStream)'s ISO-8859-1; make-keystore.sh escapes backslashes and leading spaces the way Properties expects.
    if (file.isFile) file.reader(Charsets.UTF_8).use(props::load)
    val keys = mapOf(
        "storeFile" to "MITTEN_STORE_FILE",
        "storePassword" to "MITTEN_STORE_PASSWORD",
        "keyAlias" to "MITTEN_KEY_ALIAS",
        "keyPassword" to "MITTEN_KEY_PASSWORD",
    )
    // Passwords are taken exactly as written; only the path and alias are trimmed.
    val found = keys.mapValues { (prop, env) ->
        val v = System.getenv(env)?.takeIf { it.isNotEmpty() } ?: props.getProperty(prop)
        (if (prop.endsWith("Password")) v else v?.trim())?.takeIf { it.isNotEmpty() }
    }
    if (found.values.any { it == null }) return@run null
    val store = found.getValue("storeFile")!!.replaceFirst(Regex("^~(?=/|$)"), System.getProperty("user.home"))
    val resolved = File(store).let { if (it.isAbsolute) it else File(file.parentFile, store) }
    if (!resolved.isFile) {
        signingProblem = "the release keystore $resolved does not exist"
        return@run null
    }
    found.mapValues { it.value!! } + ("storeFile" to resolved.path)
}

// One place for the version: versionName is MAJOR.MINOR.PATCH and versionCode follows from it, so each higher version installs over the last.
val mittenVersion = (findProperty("mitten.version") as String?)?.trim().orEmpty()
val versionParts = Regex("""^(\d+)\.(\d+)\.(\d+)$""").matchEntire(mittenVersion)?.groupValues?.drop(1)?.map(String::toInt)
    ?: throw GradleException("mitten.version must be MAJOR.MINOR.PATCH, got \"$mittenVersion\"")
if (versionParts[1] >= 1000 || versionParts[2] >= 1000) throw GradleException("mitten.version: minor and patch must be below 1000")

// Spoken answers (Features.SPEECH) are on in the dev build and off in release until they ship: flip the release default here.
// -Pmitten.speech=true|false overrides both, for testing either state.
fun speech(default: Boolean): String {
    val v = (findProperty("mitten.speech") as String?)?.trim() ?: return default.toString()
    if (v != "true" && v != "false") throw GradleException("mitten.speech must be true or false, got \"$v\"")
    return v
}

android {
    namespace = "com.askmitten.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.askmitten.app"
        // Testing only: -Pmitten.idSuffix=.rc installs a release build beside the debug one instead of over it. While the debug
        // build's screen access is on it holds 127.0.0.1:8765, so the .rc build's service can't start its server and setup's
        // first step won't move on; turn the debug one off in Accessibility settings for that test.
        (findProperty("mitten.idSuffix") as String?)?.let { applicationIdSuffix = it }
        minSdk = 26
        targetSdk = 34
        versionCode = versionParts[0] * 1_000_000 + versionParts[1] * 1_000 + versionParts[2]
        versionName = mittenVersion
    }
    signingConfigs {
        if (releaseSigning != null) create("release") {
            storeFile = file(releaseSigning.getValue("storeFile"))
            storePassword = releaseSigning.getValue("storePassword")
            keyAlias = releaseSigning.getValue("keyAlias")
            keyPassword = releaseSigning.getValue("keyPassword")
        }
    }
    buildFeatures {
        buildConfig = true
    }
    buildTypes {
        debug {
            buildConfigField("boolean", "SPEECH", speech(true))
        }
        release {
            buildConfigField("boolean", "SPEECH", speech(false))
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

if (releaseSigning == null && gradle.startParameter.taskNames.any { it.contains("release", ignoreCase = true) }) {
    // Quiet level, so it shows even under -q.
    logger.quiet("mitten: $signingProblem, so the release APK is unsigned and won't install. Run scripts/make-keystore.sh once to make the key.")
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    // Android's org.json is a stub in local unit tests; the app itself uses the platform's copy.
    testImplementation("org.json:json:20240303")
}

