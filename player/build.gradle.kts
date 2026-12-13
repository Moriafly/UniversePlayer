import java.net.URI
import java.security.MessageDigest
import java.util.HexFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import org.gradle.process.ExecOperations

plugins {
    alias(libs.plugins.android.library)
}

val androidTargets = mapOf(
    "arm64-v8a" to "aarch64-linux-android",
    "x86_64" to "x86_64-linux-android",
)
val minimumSdk = 31

android {
    namespace = "com.moriafly.universeplayer.playback"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }
    ndkVersion = libs.versions.ndk.get()

    defaultConfig {
        minSdk = minimumSdk
        ndk.abiFilters.addAll(androidTargets.keys)
        consumerProguardFiles("consumer-rules.pro")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
}

kotlin.compilerOptions.jvmTarget = JvmTarget.JVM_21

dependencies {
    api(libs.kotlinx.coroutines.android)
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

val wimlibVersion = "1.14.5"
val wimlibSha256 = "84221a3abd5b91228f15f8e6065c335a336237b5738197b75bf419eea561a194"
val wimlibArchive = layout.buildDirectory.file("downloads/wimlib-$wimlibVersion.tar.gz")
val downloadWimlib = tasks.register("downloadWimlib") {
    inputs.property("sha256", wimlibSha256)
    outputs.file(wimlibArchive)
    doLast {
        val archive = wimlibArchive.get().asFile
        fun digest(file: File): String = HexFormat.of().formatHex(
            MessageDigest.getInstance("SHA-256").digest(file.readBytes())
        )
        if (!archive.isFile || digest(archive) != wimlibSha256) {
            val source = URI.create("https://wimlib.net/downloads/${archive.name}").toURL().openConnection()
            source.connectTimeout = 30_000
            source.readTimeout = 60_000
            val download = temporaryDir.resolve(archive.name)
            source.getInputStream().use { input ->
                download.outputStream().use { output -> input.copyTo(output) }
            }
            check(digest(download) == wimlibSha256) { "wimlib $wimlibVersion SHA-256 mismatch" }
            download.copyTo(archive, overwrite = true)
        }
    }
}
val wimlibScript = rootProject.layout.projectDirectory.file("scripts/build-wimlib-android.sh")
val wimlibLibraries = layout.buildDirectory.dir("wimlib/libs")
val wimlibTasks = androidTargets.keys.map { abi ->
    tasks.register<Exec>("buildWimlib${abi.replace('-', '_')}") {
        val workDirectory = layout.buildDirectory.dir("wimlib/work/$wimlibVersion/$abi")
        val outputDirectory = wimlibLibraries.map { it.dir(abi) }
        dependsOn(downloadWimlib)
        inputs.files(wimlibScript, wimlibArchive)
        inputs.property("ndkPath", sdkNdkPath)
        inputs.property("minimumSdk", minimumSdk)
        inputs.property("bash", ffmpegBash)
        outputs.dir(outputDirectory)
        localState.register(workDirectory)
        doFirst {
            commandLine(
                ffmpegBash,
                wimlibScript.asFile.absolutePath,
                abi,
                minimumSdk.toString(),
                sdkNdkPath.get(),
                wimlibArchive.get().asFile.absolutePath,
                workDirectory.get().asFile.absolutePath,
                outputDirectory.get().asFile.absolutePath,
            )
        }
    }
}

val buildRustAndroid = tasks.register<BuildRustAndroid>("buildRustAndroid") {
    dependsOn(ffmpegTasks, wimlibTasks)
    rustSources.set(rootProject.layout.projectDirectory.dir("rust/player-core"))
    ffmpegLibs.set(ffmpegLibraries)
    wimlibLibs.set(wimlibLibraries)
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
    @get:InputDirectory @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val wimlibLibs: DirectoryProperty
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
            val wimDirectory = wimlibLibs.dir(abi).get().asFile
            execOperations.exec {
                workingDir(rustSources.get().asFile)
                environment(linkerVariable, linker.absolutePath)
                val executable = if (suffix.isEmpty()) "" else ".exe"
                val compilerTarget = target.replace('-', '_')
                environment("CC_$compilerTarget", toolchain.resolve("clang$executable").absolutePath)
                environment("AR_$compilerTarget", toolchain.resolve("llvm-ar$executable").absolutePath)
                environment("CFLAGS_$compilerTarget", "--target=$target${apiLevel.get()}")
                environment("FFMPEG_LIB_DIR", libraryDirectory.absolutePath)
                environment("WIMLIB_LIB_DIR", wimDirectory.absolutePath)
                environment("CARGO_ENCODED_RUSTFLAGS", "-Clink-arg=-Wl,-z,max-page-size=16384")
                commandLine("cargo", "build", "--locked", "--release", "--target", target,
                    "--target-dir", targetDirectory.absolutePath)
            }
            wimDirectory.resolve("libwim.so")
                .copyTo(jniLibs.file("$abi/libwim.so").get().asFile, overwrite = true)
            val library = "libuniverse_player_core.so"
            targetDirectory.resolve("$target/release/$library")
                .copyTo(jniLibs.file("$abi/$library").get().asFile, overwrite = true)
        }
    }
}

// Optional DWG sibling: insert after androidTargets/minimumSdk/sdkNdkPath/ffmpegBash are defined.
// JVM-only DXF and normal playback do not use the LibreDWG binary.
if (providers.gradleProperty("enableDwgLyrics").map(String::toBooleanStrict).getOrElse(false)) {
    val version = "0.13.4"
    val hash = "7e153ea4dac4cbf3dc9c50b9ef7a5604e09cdd4c5520bcf8017877bbe1422cd5"
    val archive = layout.buildDirectory.file("downloads/libredwg-$version.tar.xz")
    val download = tasks.register("downloadLibreDwgLyrics") {
        inputs.property("sha256", hash)
        outputs.file(archive)
        doLast {
            val file = archive.get().asFile
            fun sha(source: File) = java.util.HexFormat.of().formatHex(
                java.security.MessageDigest.getInstance("SHA-256").digest(source.readBytes())
            )
            if (!file.isFile || sha(file) != hash) {
                val connection = java.net.URI.create("https://ftp.gnu.org/gnu/libredwg/${file.name}").toURL().openConnection()
                connection.connectTimeout = 30_000
                connection.readTimeout = 60_000
                val staged = temporaryDir.resolve(file.name)
                connection.getInputStream().use { input ->
                    staged.outputStream().use { output -> input.copyTo(output) }
                }
                check(sha(staged) == hash) { "GNU LibreDWG $version SHA-256 mismatch" }
                staged.copyTo(file, overwrite = true)
            }
        }
    }
    val buildDwg = tasks.register<BuildDwgLyricsAndroid>("buildDwgLyricsAndroid") {
        dependsOn(download)
        libraryArchive.set(archive)
        builder.set(rootProject.layout.projectDirectory.file("scripts/build-libredwg-android.sh"))
        bridgeSources.set(layout.projectDirectory.dir("src/main/cpp/dwg"))
        ndkHome.set(sdkNdkPath)
        androidLevel.set(minimumSdk)
        architectures.set(androidTargets.keys.joinToString(","))
        shellPath.set(ffmpegBash)
        workRoot.set(layout.buildDirectory.dir("dwg/work/$version"))
        sharedLibs.set(layout.buildDirectory.dir("generated/dwgJniLibs"))
    }
    androidComponents.onVariants { variant ->
        variant.sources.jniLibs?.addGeneratedSourceDirectory(buildDwg, BuildDwgLyricsAndroid::sharedLibs)
    }
}

abstract class BuildDwgLyricsAndroid : DefaultTask() {
    @get:Inject abstract val executor: org.gradle.process.ExecOperations
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE)
    abstract val libraryArchive: org.gradle.api.file.RegularFileProperty
    @get:InputFile @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val builder: org.gradle.api.file.RegularFileProperty
    @get:InputDirectory @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val bridgeSources: org.gradle.api.file.DirectoryProperty
    @get:Input abstract val ndkHome: org.gradle.api.provider.Property<String>
    @get:Input abstract val androidLevel: org.gradle.api.provider.Property<Int>
    @get:Input abstract val architectures: org.gradle.api.provider.Property<String>
    @get:Input abstract val shellPath: org.gradle.api.provider.Property<String>
    @get:LocalState abstract val workRoot: org.gradle.api.file.DirectoryProperty
    @get:OutputDirectory abstract val sharedLibs: org.gradle.api.file.DirectoryProperty

    @TaskAction
    fun build() {
        for (abi in architectures.get().split(',')) {
            val work = workRoot.dir(abi).get().asFile
            check(!work.exists() || work.deleteRecursively()) { "Unable to reset DWG build at $work" }
            executor.exec {
                commandLine(
                    shellPath.get(), builder.get().asFile.absolutePath, abi, androidLevel.get().toString(),
                    ndkHome.get(), libraryArchive.get().asFile.absolutePath, work.absolutePath,
                    sharedLibs.dir(abi).get().asFile.absolutePath, bridgeSources.get().asFile.absolutePath,
                )
            }
        }
    }
}
