import java.util.Base64

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
val decodeRufusLauncherIcon by tasks.registering {
    val sourceFile = layout.projectDirectory.file("src/main/assets/ic_launcher_foreground.webp.b64")
    val generatedDir = layout.buildDirectory.dir("generated/res/rufusIcon")
    outputs.files(
        generatedDir.map { it.file("drawable-nodpi/ic_launcher_foreground.webp") },
        generatedDir.map { it.file("mipmap-nodpi/ic_launcher.webp") }
    )
    doLast {
        val bytes = Base64.getDecoder().decode(sourceFile.asFile.readText().trim())
        val root = generatedDir.get().asFile
        val foreground = root.resolve("drawable-nodpi/ic_launcher_foreground.webp")
        val fallback = root.resolve("mipmap-nodpi/ic_launcher.webp")
        foreground.parentFile.mkdirs()
        fallback.parentFile.mkdirs()
        foreground.writeBytes(bytes)
        fallback.writeBytes(bytes)
    }
}

android {
    namespace = "org.qemugd.andfus"
    sourceSets.getByName("main").res.srcDir(layout.buildDirectory.dir("generated/res/rufusIcon"))
    compileSdk = 35
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    defaultConfig {
        applicationId = "org.qemugd.andfus"
        minSdk = 23
        targetSdk = 35
        versionCode = 3
        versionName = "0.3.0"
    }
}

tasks.named("preBuild").configure { dependsOn(decodeRufusLauncherIcon) }
