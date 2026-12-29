plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

val buildSha = providers.environmentVariable("BUILD_SHA").orNull.orEmpty()
if (buildSha.isNotEmpty() && !buildSha.matches(Regex("[0-9a-fA-F]{7,64}"))) {
    throw GradleException("BUILD_SHA must be empty or 7-64 hexadecimal characters")
}

val releaseStoreFile = providers.environmentVariable("MAILFLOW_RELEASE_STORE_FILE").orNull.orEmpty().trim()
val releaseStorePassword = providers.environmentVariable("MAILFLOW_RELEASE_STORE_PASSWORD").orNull.orEmpty()
val releaseKeyAlias = providers.environmentVariable("MAILFLOW_RELEASE_KEY_ALIAS").orNull.orEmpty().trim()
val releaseKeyPassword = providers.environmentVariable("MAILFLOW_RELEASE_KEY_PASSWORD").orNull.orEmpty()
val releaseSigningValues = listOf(
    "MAILFLOW_RELEASE_STORE_FILE" to releaseStoreFile,
    "MAILFLOW_RELEASE_STORE_PASSWORD" to releaseStorePassword,
    "MAILFLOW_RELEASE_KEY_ALIAS" to releaseKeyAlias,
    "MAILFLOW_RELEASE_KEY_PASSWORD" to releaseKeyPassword
)
val releaseProvided = releaseSigningValues.count { it.second.isNotEmpty() }
if (releaseProvided in 1..3) {
    val missing = releaseSigningValues.filter { it.second.isEmpty() }.joinToString(", ") { it.first }
    throw GradleException("Release signing is partially configured. Set all four variables or none. Missing: $missing")
}
val releaseSigning = releaseProvided == 4
val releaseKeystoreFile = if (releaseSigning) rootProject.file(releaseStoreFile) else null
if (releaseKeystoreFile != null && (!releaseKeystoreFile.isFile || !releaseKeystoreFile.canRead())) {
    throw GradleException("MAILFLOW_RELEASE_STORE_FILE does not point to a readable keystore file")
}

android {
    namespace = "dev.mailflow.m3"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    defaultConfig {
        applicationId = "dev.mailflow.m3"
        minSdk = 26
        targetSdk = 37
        versionCode = 10
        versionName = "0.5.0-alpha.4"
        buildConfigField("String", "BUILD_SHA", "\"$buildSha\"")
        testInstrumentationRunner = "dev.mailflow.m3.MailFlowTestRunner"
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    signingConfigs {
        if (releaseSigning) {
            create("release") {
                storeFile = checkNotNull(releaseKeystoreFile)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Never fall back to the debug key: no credentials leaves the release unsigned.
            if (releaseSigning) signingConfig = signingConfigs.getByName("release")
        }
    }
}

dependencies {
    val bom = platform("androidx.compose:compose-bom:2026.12.00")
    implementation(bom)
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.10.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.10.0")
    implementation("androidx.compose.material3:material3:1.5.0")
    implementation("androidx.compose.animation:animation")
    implementation("org.jsoup:jsoup:1.21.2")
    implementation("androidx.window:window:1.5.0")
    implementation("androidx.browser:browser:1.9.0")
    implementation("org.unifiedpush.android:connector:3.3.6")
    implementation("org.unifiedpush.android:embedded-fcm-distributor:3.1.0")
    implementation("androidx.exifinterface:exifinterface:1.4.2")
    implementation("com.materialkolor:material-kolor:3.0.1")
    implementation("androidx.compose.material:material-icons-extended:1.7.8")
    implementation("androidx.compose.ui:ui")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    androidTestImplementation(bom)
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.7.0")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
