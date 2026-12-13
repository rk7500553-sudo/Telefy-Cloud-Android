import java.util.Base64

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}
android {
    namespace = "app.telefy.cloud"
    compileSdk = 36
    defaultConfig {
        applicationId = "app.telefy.cloud"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "TELEGRAM_API_ID", "\"${providers.environmentVariable("TELEGRAM_API_ID").orElse("0").get()}\"")
        buildConfigField("String", "TELEGRAM_API_HASH", "\"${providers.environmentVariable("TELEGRAM_API_HASH").orElse("").get()}\"")
    }
    buildTypes { release { isMinifyEnabled = false; proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro") } }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true; buildConfig = true }
}
dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.10.00"))
    implementation("androidx.activity:activity-compose:1.12.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.10.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.10.0")
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.annotation:annotation:1.9.1")
    implementation("androidx.documentfile:documentfile:1.1.0")
    debugImplementation("androidx.compose.ui:ui-tooling")
    testImplementation("junit:junit:4.13.2")
}


// Decode the supplied Telefy Cloud artwork into Android launcher resources before resource processing.
val decodeLauncherIcon by tasks.registering {
    doLast {
        val encoded = file("src/main/launcher/telefy_logo.webp.b64")
        if (!encoded.isFile) throw GradleException("Missing launcher artwork: ${encoded.path}")
        val imageBytes = Base64.getDecoder().decode(encoded.readText().trim())
        listOf(
            file("src/main/res/mipmap-nodpi/ic_launcher.webp"),
            file("src/main/res/drawable-nodpi/ic_launcher_foreground.webp")
        ).forEach { output ->
            output.parentFile.mkdirs()
            output.writeBytes(imageBytes)
        }
    }
}
tasks.named("preBuild").configure { dependsOn(decodeLauncherIcon) }
