import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}
android {
    namespace = "ru.zhivoydialog.app"
    compileSdk = 35
    defaultConfig {
        applicationId = "ru.zhivoydialog.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 2
        versionName = "1.1"
    }
    buildTypes { release { isMinifyEnabled = false } }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.activity:activity-compose:1.10.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("com.github.k2-fsa.sherpa-onnx:sherpa-onnx:v2.0.4")
    debugImplementation("androidx.compose.ui:ui-tooling")
}


// Download and package the independent Russian GigaAM v2 model for sherpa-onnx.
// Model files are added to the APK by the CI build; the installed app never downloads them.
val prepareGigaAmRussianModel by tasks.registering {
    val assetsDir = layout.projectDirectory.dir("src/main/assets/gigaam-v2")
    outputs.dir(assetsDir)
    doLast {
        val modelRoot = assetsDir.asFile
        val required = listOf("encoder.int8.onnx", "decoder.onnx", "joiner.onnx", "tokens.txt")
        if (!required.all { modelRoot.resolve(it).isFile }) {
            val archive = layout.buildDirectory.file("downloads/sherpa-onnx-giga-am-v2-russian.tar.bz2").get().asFile
            archive.parentFile.mkdirs()
            if (!archive.isFile) {
                val connection = (URL("https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-nemo-transducer-giga-am-v2-russian-2025-04-19.tar.bz2")
                    .openConnection() as HttpURLConnection).apply {
                        connectTimeout = 60000
                        readTimeout = 300000
                        setRequestProperty("User-Agent", "ZhivoyDialog-Gradle")
                    }
                connection.getInputStream().use { input -> archive.outputStream().buffered().use { input.copyTo(it) } }
                connection.disconnect()
            }
            val temp = layout.buildDirectory.dir("tmp/gigaam-v2").get().asFile
            temp.deleteRecursively()
            temp.mkdirs()
            val process = ProcessBuilder("tar", "-xjf", archive.absolutePath, "-C", temp.absolutePath)
                .redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().readText()
            val exitCode = process.waitFor()
            if (exitCode != 0) throw GradleException("Cannot extract GigaAM model archive: $output")
            val extracted = temp.resolve("sherpa-onnx-nemo-transducer-giga-am-v2-russian-2025-04-19")
            if (!required.all { extracted.resolve(it).isFile }) throw GradleException("GigaAM model archive is incomplete")
            modelRoot.deleteRecursively()
            modelRoot.mkdirs()
            required.forEach { extracted.resolve(it).copyTo(modelRoot.resolve(it), overwrite = true) }
        }
        if (!required.all { modelRoot.resolve(it).isFile }) throw GradleException("GigaAM model was not packaged")
        println("Bundled GigaAM v2 Russian model: " + modelRoot.walkTopDown().filter { it.isFile }.sumOf { it.length() } + " bytes")
    }
}
tasks.named("preBuild").configure { dependsOn(prepareGigaAmRussianModel) }
