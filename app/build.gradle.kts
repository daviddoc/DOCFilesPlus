plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "es.doc.docfilesplus"
    compileSdk = 35

    defaultConfig {
        applicationId = "es.doc.docfilesplus"
        minSdk = 29
        targetSdk = 34
        // La única fuente es version.properties. El número de compilación y el commit los da el flujo de Android;
        // sin ellos es una compilación local, que no se actualiza.
        val version = providers.fileContents(rootProject.layout.projectDirectory.file("version.properties")).asText.get()
            .let { Regex("(?m)^version=(\\d+)\\.(\\d+)\\.(\\d+)$").find(it)!!.groupValues }
        val number = version.drop(1).joinToString(".")
        val (major, minor, patch) = version.drop(1).map { it.toInt() }
        // Igual que scripts/version.py. Sube en cada versión para que Android la acepte como actualización.
        versionCode = major * 1_000_000 + minor * 10_000 + patch * 100
        val build = System.getenv("DOC_COMPILACION")
        versionName = if (build == null) "$number · compilación local" else "$number · compilación $build · ${System.getenv("DOC_COMMIT")}"
        // Dónde se publica. Las pruebas ponen su propio servidor.
        val tests = System.getenv("ACTUALIZAR_DESDE")
        resValue("string", "update_api", tests?.let { it + "latest" } ?: "https://api.github.com/repos/daviddoc/DOCFilesPlus/releases/latest")
        resValue("string", "update_files", tests ?: "https://github.com/daviddoc/DOCFilesPlus/releases/download/")
        ndk { abiFilters += System.getenv("ABI") ?: "arm64-v8a" }
    }
    signingConfigs {
        // Clave fija: si cambia, Android obliga a desinstalar la versión anterior.
        create("release") {
            storeFile = file("docfilesplus.keystore")
            storePassword = "docfilesplus"
            keyAlias = "docfilesplus"
            keyPassword = "docfilesplus"
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
        }
    }
    // El servidor de las pruebas no va cifrado. En lo publicado, Android solo admite conexiones cifradas.
    if (System.getenv("ACTUALIZAR_DESDE") != null) sourceSets["release"].manifest.srcFile("../tests/emulador/sin-cifrar.xml")
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    lint { disable += "ExpiredTargetSdkVersion" }
    // Comprime el motor para que el APK pese menos.
    packaging {
        jniLibs { useLegacyPackaging = true }
        resources { excludes += setOf("META-INF/**", "org/apache/commons/**/*.properties", "**/*.txt") }
    }
}

// Bibliotecas de los comprimidos, para probarlos sin Android.
val pruebas: Configuration by configurations.creating
val pruebasLibs by tasks.registering(Copy::class) {
    from(pruebas)
    into(layout.buildDirectory.dir("pruebas"))
}

dependencies {
    pruebas("net.lingala.zip4j:zip4j:2.11.5")
    pruebas("org.apache.commons:commons-compress:1.27.1")
    pruebas("org.tukaani:xz:1.10")

    // Lo genera gomobile a partir de engine/ (ver README).
    implementation(files("libs/engine.aar"))
    // ZIP con contraseña y 7Z.
    implementation("net.lingala.zip4j:zip4j:2.11.5")
    implementation("org.apache.commons:commons-compress:1.27.1")
    implementation("org.tukaani:xz:1.10")
}
