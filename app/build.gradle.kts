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
        versionCode = 1
        versionName = "1.0"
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
    implementation("com.alphacephei:vosk-android:0.3.75")
    debugImplementation("androidx.compose.ui:ui-tooling")
}


// Fetch and package the official lightweight Russian Vosk model into the APK.
// The archive is downloaded by the build machine, never by the installed app.
val prepareVoskRussianModel by tasks.registering {
    val assetsDir = layout.projectDirectory.dir("src/main/assets/vosk-model-ru")
    outputs.dir(assetsDir)
    doLast {
        val modelRoot = assetsDir.asFile
        val modelFile = modelRoot.resolve("am/final.mdl")
        if (!modelFile.isFile) {
            val archive = layout.buildDirectory.file("downloads/vosk-model-small-ru-0.22.zip").get().asFile
            archive.parentFile.mkdirs()
            val connection = (URL("https://alphacephei.com/vosk/models/vosk-model-small-ru-0.22.zip")
                .openConnection() as HttpURLConnection).apply {
                    connectTimeout = 60000
                    readTimeout = 180000
                    setRequestProperty("User-Agent", "ZhivoyDialog-Gradle")
                }
            connection.getInputStream().use { input -> archive.outputStream().buffered().use { input.copyTo(it) } }
            val temp = layout.buildDirectory.dir("tmp/vosk-model-ru").get().asFile
            temp.deleteRecursively()
            temp.mkdirs()
            ZipInputStream(archive.inputStream().buffered()).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val name = entry.name.substringAfter('/', "")
                    if (name.isNotBlank()) {
                        val target = temp.resolve(name)
                        if (!target.canonicalPath.startsWith(temp.canonicalPath + File.separator)) {
                            throw GradleException("Unsafe path in Vosk model archive")
                        }
                        if (entry.isDirectory) target.mkdirs()
                        else {
                            target.parentFile.mkdirs()
                            target.outputStream().buffered().use { zip.copyTo(it) }
                        }
                    }
                    zip.closeEntry()
                }
            }
            if (!temp.resolve("am/final.mdl").isFile) throw GradleException("Invalid Russian Vosk model archive")
            modelRoot.deleteRecursively()
            if (!temp.renameTo(modelRoot)) {
                temp.copyRecursively(modelRoot, overwrite = true)
                temp.deleteRecursively()
            }
        }
        if (!modelFile.isFile) throw GradleException("Russian Vosk model was not packaged")
        println("Bundled Russian Vosk model: ${modelRoot.walkTopDown().filter { it.isFile }.count()} files")
    }
}
tasks.named("preBuild").configure { dependsOn(prepareVoskRussianModel) }
