import java.net.URI
import java.security.MessageDigest
import java.util.HexFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import org.gradle.process.ExecOperations

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.room)
}

val androidTargets = mapOf(
    "arm64-v8a" to "aarch64-linux-android",
    "x86_64" to "x86_64-linux-android",
)
val minimumSdk = 31

android {
    namespace = "com.moriafly.universeplayer"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }
    ndkVersion = libs.versions.ndk.get()

    defaultConfig {
        applicationId = "com.moriafly.universeplayer"
        minSdk = minimumSdk
        targetSdk = 37
        versionCode = 1
        versionName = "0.1.0"
        ndk.abiFilters.addAll(androidTargets.keys)
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    buildFeatures.compose = true
}

kotlin.compilerOptions.jvmTarget = JvmTarget.JVM_21

room {
    schemaDirectory("$projectDir/schemas")
}

dependencies {
    implementation(libs.activity.compose)
    implementation(libs.compose.foundation)
    implementation(libs.compose.ui)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.lifecycle.viewmodel)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.salt.ui)
    implementation(libs.glasmio.glass) {
        exclude(group = "io.github.neoruaa.glasmio", module = "glasmio-icons")
    }
    implementation(libs.room.runtime)
    ksp(libs.room.compiler)
    implementation(libs.media3.exoplayer)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.junit)
}

val windows = System.getProperty("os.name").startsWith("Windows", ignoreCase = true)
val ffmpegBash = providers.gradleProperty("ffmpegBash")
    .getOrElse(if (windows) "C:/msys64/usr/bin/bash.exe" else "bash")
val ffmpegVersion = "9.1"
val ffmpegSha256 = "1a4d394ae63d190a526cd052eb4415c156b5c5e2df37efab41a7de0b8fde2433"
val ffmpegArchive = layout.buildDirectory.file("downloads/ffmpeg-$ffmpegVersion.tar.xz")
val downloadFfmpeg = tasks.register("downloadFfmpeg") {
    inputs.property("sha256", ffmpegSha256)
    outputs.file(ffmpegArchive)

    doLast {
        val archive = ffmpegArchive.get().asFile
        fun checksum(file: File): String = HexFormat.of().formatHex(
            MessageDigest.getInstance("SHA-256").digest(file.readBytes())
        )

        if (!archive.isFile || checksum(archive) != ffmpegSha256) {
            val connection = URI.create("https://ffmpeg.org/releases/${archive.name}")
                .toURL()
                .openConnection()
                .apply {
                    connectTimeout = 30_000
                    readTimeout = 60_000
                }
            val download = temporaryDir.resolve(archive.name)
            connection.getInputStream().use { input ->
                download.outputStream().use { output -> input.copyTo(output) }
            }
            check(checksum(download) == ffmpegSha256) { "FFmpeg $ffmpegVersion SHA-256 mismatch" }
            download.copyTo(archive, overwrite = true)
        }
    }
}

val sdkNdkPath = androidComponents.sdkComponents.ndkDirectory.map { it.asFile.absolutePath }
val ffmpegScript = rootProject.layout.projectDirectory.file("scripts/build-ffmpeg-android.sh")
val ffmpegLibraries = layout.buildDirectory.dir("ffmpeg/libs")
val ffmpegTasks = androidTargets.keys.map { abi ->
    tasks.register<Exec>("buildFfmpeg${abi.replace('-', '_')}") {
        val workDirectory = layout.buildDirectory.dir("ffmpeg/work/$ffmpegVersion/$abi")
        val outputDirectory = ffmpegLibraries.map { it.dir(abi) }
        dependsOn(downloadFfmpeg)
        inputs.files(ffmpegScript, ffmpegArchive)
        inputs.property("ndkPath", sdkNdkPath)
        inputs.property("minimumSdk", minimumSdk)
        inputs.property("bash", ffmpegBash)
        outputs.dir(outputDirectory)
        localState.register(workDirectory)

        doFirst {
            commandLine(
                ffmpegBash,
                ffmpegScript.asFile.absolutePath,
                abi,
                minimumSdk.toString(),
                sdkNdkPath.get(),
                ffmpegArchive.get().asFile.absolutePath,
                workDirectory.get().asFile.absolutePath,
                outputDirectory.get().asFile.absolutePath,
            )
        }
    }
}

val buildRustAndroid = tasks.register<BuildRustAndroid>("buildRustAndroid") {
    dependsOn(ffmpegTasks)
    rustSources.set(rootProject.layout.projectDirectory.dir("rust/player-core"))
    ffmpegLibs.set(ffmpegLibraries)
    ndkPath.set(sdkNdkPath)
    apiLevel.set(minimumSdk)
    targets.set(androidTargets)
    cargoOutput.set(layout.buildDirectory.dir("cargo"))
    jniLibs.set(layout.buildDirectory.dir("generated/rustJniLibs"))
}

androidComponents.onVariants { variant ->
    variant.sources.jniLibs?.addGeneratedSourceDirectory(buildRustAndroid, BuildRustAndroid::jniLibs)
}

abstract class BuildRustAndroid : DefaultTask() {
    @get:Inject abstract val execOperations: ExecOperations
    @get:InputDirectory @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val rustSources: DirectoryProperty
    @get:InputDirectory @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val ffmpegLibs: DirectoryProperty
    @get:Input abstract val ndkPath: Property<String>
    @get:Input abstract val apiLevel: Property<Int>
    @get:Input abstract val targets: MapProperty<String, String>
    @get:LocalState abstract val cargoOutput: DirectoryProperty
    @get:OutputDirectory abstract val jniLibs: DirectoryProperty

    @TaskAction
    fun build() {
        val os = System.getProperty("os.name").lowercase()
        val host = when {
            os.startsWith("windows") -> "windows-x86_64"
            os.startsWith("mac") -> "darwin-x86_64"
            else -> "linux-x86_64"
        }
        val suffix = if (os.startsWith("windows")) ".cmd" else ""
        val toolchain = File(ndkPath.get(), "toolchains/llvm/prebuilt/$host/bin")
        val targetDirectory = cargoOutput.get().asFile
        for ((abi, target) in targets.get()) {
            val linker = toolchain.resolve("$target${apiLevel.get()}-clang$suffix")
            check(linker.isFile) { "Android NDK linker not found at $linker" }
            val linkerVariable = "CARGO_TARGET_${target.uppercase().replace('-', '_')}_LINKER"
            val libraryDirectory = ffmpegLibs.dir(abi).get().asFile
            execOperations.exec {
                workingDir(rustSources.get().asFile)
                environment(linkerVariable, linker.absolutePath)
                environment("FFMPEG_LIB_DIR", libraryDirectory.absolutePath)
                environment("CARGO_ENCODED_RUSTFLAGS", "-Clink-arg=-Wl,-z,max-page-size=16384")
                commandLine("cargo", "build", "--locked", "--release", "--target", target,
                    "--target-dir", targetDirectory.absolutePath)
            }
            val library = "libuniverse_player_core.so"
            targetDirectory.resolve("$target/release/$library")
                .copyTo(jniLibs.file("$abi/$library").get().asFile, overwrite = true)
        }
    }
}
