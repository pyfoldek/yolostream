import javax.inject.Inject

plugins { alias(libs.plugins.android.library) }

val protoc: Configuration by configurations.creating { isTransitive = false }
val machine = run {
    val os = System.getProperty("os.name").lowercase()
    val arm = System.getProperty("os.arch") in setOf("aarch64", "arm64")
    (if (os.contains("mac")) "osx-" else "linux-") + if (arm) "aarch_64" else "x86_64"
}

/** The messages of the core as light Java classes. */
abstract class Messages @Inject constructor(private val exec: ExecOperations, private val files: FileSystemOperations) : DefaultTask() {
    @get:InputFiles abstract val compiler: ConfigurableFileCollection
    @get:InputDirectory abstract val protos: DirectoryProperty
    @get:InputDirectory abstract val known: DirectoryProperty
    @get:OutputDirectory abstract val out: DirectoryProperty

    @TaskAction
    fun run() {
        val tool = temporaryDir.resolve("protoc")
        compiler.singleFile.copyTo(tool, true).setExecutable(true)
        files.delete { delete(out) }
        out.get().asFile.mkdirs()
        val list = protos.get().asFile.walk().filter { it.extension == "proto" }.map { it.path }.sorted().toList()
        exec.exec {
            commandLine(listOf(tool.path, "--java_out=lite:" + out.get().asFile, "-I" + protos.get().asFile, "-I" + known.get().asFile) + list)
        }
    }
}

val messages = tasks.register<Messages>("messages") {
    compiler.from(protoc)
    protos.set(rootProject.layout.projectDirectory.dir("stremio-core-protobuf/proto"))
    known.set(layout.projectDirectory.dir("src/main/proto-wkt"))
}

kotlin { jvmToolchain(21) }
android {
    namespace = "org.pyfold.yolostream.engine"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig {
        minSdk = 26
        consumerProguardFiles("keep.pro")
    }
}
androidComponents.onVariants { it.sources.java?.addGeneratedSourceDirectory(messages, Messages::out) }
dependencies {
    protoc("com.google.protobuf:protoc:${libs.versions.protobuf.get()}:$machine@exe")
    api(libs.protobuf)
}
