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

// Spoken answers (Features.SPEECH); -Pmitten.speech=false builds without them, for testing that state.
fun speech(default: Boolean): String {
    val v = (findProperty("mitten.speech") as String?)?.trim() ?: return default.toString()
    if (v != "true" && v != "false") throw GradleException("mitten.speech must be true or false, got \"$v\"")
    return v
}

// PostHog tokens are public (they can only send events) but they are kept in android/local.properties (gitignored); a non-empty Gradle property wins.
val localProps = Properties().apply { file("local.properties").takeIf { it.isFile }?.reader(Charsets.UTF_8)?.use { load(it) } }

fun setting(name: String): String? =
    (findProperty(name) as String?)?.trim()?.ifEmpty { null } ?: localProps.getProperty(name)?.trim()?.ifEmpty { null }

// An empty token turns analytics off completely: the SDK is never set up and nothing is sent. scripts/release.sh asks for one, so
// that a build people get can't go without by accident.
fun posthogKey(name: String): String {
    val v = setting(name).orEmpty()
    if (v.isEmpty() && findProperty("mitten.posthog.required") == name)
        throw GradleException("$name is empty, so this build would count nothing. Put it in android/local.properties of this checkout (ALLOW_NO_POSTHOG=1 scripts/release.sh builds anyway, for testing only).")
    if (v.isNotEmpty() && !Regex("^phc_[A-Za-z0-9_-]+$").matches(v)) throw GradleException("$name must be a PostHog project token (phc_…) or empty")
    return "\"$v\""
}

fun url(name: String, default: String): String {
    val v = setting(name)?.trimEnd('/')?.ifEmpty { null } ?: default
    if (!Regex("^https?://[A-Za-z0-9.:\\[\\]_-]+(/[A-Za-z0-9._~/-]*)?$").matches(v)) throw GradleException("$name must be an http(s) URL")
    return "\"$v\""
}

android {
    namespace = "com.askmitten.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.askmitten.app"
        // 14 is the floor: the built-in shell's hidden screen (#57) needs 14's display focus flags.
        minSdk = 34
        targetSdk = 34
        versionCode = versionParts[0] * 1_000_000 + versionParts[1] * 1_000 + versionParts[2]
        versionName = mittenVersion
        buildConfigField("String", "POSTHOG_HOST", url("mitten.posthog.host", "https://eu.i.posthog.com"))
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
        // The hosted proxy each build type talks to: debug builds use the dev proxy and its own records.
        // Mitten Dev (.dev) installs and runs beside the release app.
        debug {
            applicationIdSuffix = ".dev"
            buildConfigField("boolean", "SPEECH", speech(true))
            buildConfigField("String", "POSTHOG_KEY", posthogKey("mitten.posthog.dev"))
            buildConfigField("String", "HOSTED_BASE", "\"https://api-dev.askmitten.com/v1\"")
        }
        release {
            buildConfigField("boolean", "SPEECH", speech(true))
            buildConfigField("String", "POSTHOG_KEY", posthogKey("mitten.posthog.prod"))
            buildConfigField("String", "HOSTED_BASE", "\"https://api.askmitten.com/v1\"")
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

// ClientNotesTest reads the sample's files, which Gradle otherwise doesn't see change.
tasks.withType<Test>().configureEach { inputs.dir("src/main/assets/sample") }

dependencies {
    implementation("com.posthog:posthog-android:4.3.0")
    testImplementation("junit:junit:4.13.2")
    // Android's org.json is a stub in local unit tests; the app itself uses the platform's copy.
    testImplementation("org.json:json:20240303")
}


// -Pmitten.minSdk=29 lowers the floor for the debug build only, for the Android 10 test phone; release variants never see it.
val testMinSdk = (findProperty("mitten.minSdk") as String?)?.trim()?.ifEmpty { null }?.let { v ->
    v.toIntOrNull()?.takeIf { it in 29..34 } ?: throw GradleException("mitten.minSdk must be 29 to 34, got '$v'")
}
androidComponents {
    beforeVariants(selector().withBuildType("debug")) { variant -> testMinSdk?.let { variant.minSdk = it } }
}
