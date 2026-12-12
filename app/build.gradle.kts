import java.net.URL

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val generatedDotFontRes = layout.buildDirectory.dir("generated/dotfont/res")

android {
    namespace = "com.nothingmacrostack"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.nothingmacrostack"
        minSdk = 26
        targetSdk = 35
        versionCode = 2
        versionName = "0.2.0"
    }
    buildFeatures { compose = true }
    sourceSets.getByName("main").res.srcDir(generatedDotFontRes)
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

val downloadDotMatrixFont by tasks.registering {
    outputs.dir(generatedDotFontRes)
    doLast {
        val root = generatedDotFontRes.get().asFile
        val fontDir = root.resolve("font").apply { mkdirs() }
        val rawDir = root.resolve("raw").apply { mkdirs() }
        val fontFile = fontDir.resolve("dotgothic16.ttf")
        val licenseFile = rawDir.resolve("dotgothic16_license.txt")
        if (!fontFile.exists() || fontFile.length() < 100_000L) {
            URL("https://raw.githubusercontent.com/google/fonts/main/ofl/dotgothic16/DotGothic16-Regular.ttf").openStream().use { input ->
                fontFile.outputStream().use { output -> input.copyTo(output) }
            }
        }
        if (!licenseFile.exists()) {
            URL("https://raw.githubusercontent.com/google/fonts/main/ofl/dotgothic16/OFL.txt").openStream().use { input ->
                licenseFile.outputStream().use { output -> input.copyTo(output) }
            }
        }
        check(fontFile.length() > 100_000L) { "DotGothic16 font download was incomplete." }
        check(licenseFile.length() > 1_000L) { "DotGothic16 OFL license download was incomplete." }
    }
}

tasks.named("preBuild").configure { dependsOn(downloadDotMatrixFont) }

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2025.02.00")
    implementation(composeBom)
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.10.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    debugImplementation("androidx.compose.ui:ui-tooling")
    testImplementation("junit:junit:4.13.2")
    testImplementation("junit:junit:4.13.2")
}
