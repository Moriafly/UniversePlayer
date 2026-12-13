import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.room)
}

android {
    namespace = "com.moriafly.universeplayer"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }
    ndkVersion = libs.versions.ndk.get()

    defaultConfig {
        applicationId = "com.moriafly.universeplayer"
        minSdk = 31
        targetSdk = 37
        versionCode = 1
        versionName = "0.1.0"
        ndk.abiFilters.addAll(listOf("arm64-v8a", "x86_64"))
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    // Several archive backends contribute their own notices at the same resource paths.
    packaging.resources.merges += setOf("META-INF/LICENSE.txt", "META-INF/NOTICE.txt")

    buildFeatures.compose = true
    sourceSets.getByName("androidTest").assets.srcDir("schemas")
}

kotlin.compilerOptions.jvmTarget = JvmTarget.JVM_21

room {
    schemaDirectory("$projectDir/schemas")
}

val checkUiLayout by tasks.registering(Exec::class) {
    group = "verification"
    description = "Check Screen packages and Compose layout contracts. Supports --continuous."
    val script = rootProject.layout.projectDirectory.file("scripts/UiLayoutCheck.java")
    inputs.file(script)
    inputs.dir(layout.projectDirectory.dir("src/main/kotlin"))
    workingDir(rootProject.projectDir)
    executable = File(System.getProperty("java.home"), "bin/java").absolutePath
    args(script.asFile.absolutePath)
}

tasks.named("preBuild") { dependsOn(checkUiLayout) }
tasks.named("check") { dependsOn(checkUiLayout) }

dependencies {
    implementation(libs.accompanist.lyrics.ui)
    implementation(libs.accompanist.lyrics.core)
    implementation(libs.activity.compose)
    implementation(libs.compose.foundation)
    implementation(libs.compose.ui)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.lifecycle.viewmodel)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.androidx.mediarouter)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.glasmio.scaffold)
    implementation(libs.glasmio.preference)
    implementation(libs.room.runtime)
    implementation(libs.taglib)
    implementation(libs.tesseract)
    implementation(libs.vosk)
    ksp(libs.room.compiler)
    implementation(project(":player"))
    implementation(project(":lyrics"))
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.junit)
}
