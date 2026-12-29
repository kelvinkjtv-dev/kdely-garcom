import java.util.Base64
import java.util.Properties
import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}


// Logo verde aprovada do Garçom (ícone do app + tela de login).
// A integração do GitHub usada para publicar só envia texto UTF-8, então a
// imagem recortada (512x512, sem a margem branca) fica em
// app/logo/kdely_garcom_logo.jpg.b64 e esta tarefa simples decodifica o
// base64 para drawable-nodpi/kdely_garcom_logo.jpg na compilação.
// Para trocar a logo no futuro, basta substituir o arquivo .b64.
abstract class GenerateGarcomLogoTask : DefaultTask() {
    @get:InputFile
    abstract val source: RegularFileProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun generate() {
        val target = outputDir.get().asFile.resolve("drawable-nodpi/kdely_garcom_logo.jpg")
        target.parentFile.mkdirs()
        val encoded = source.get().asFile.readText().replace("\\s".toRegex(), "")
        target.writeBytes(Base64.getDecoder().decode(encoded))
    }
}

val generateGarcomLogo = tasks.register<GenerateGarcomLogoTask>("generateGarcomLogo") {
    source.set(layout.projectDirectory.file("logo/kdely_garcom_logo.jpg.b64"))
}

androidComponents {
    onVariants { variant ->
        variant.sources.res?.addGeneratedSourceDirectory(
            generateGarcomLogo,
            GenerateGarcomLogoTask::outputDir,
        )
    }
}

val localProperties = Properties()
val localPropertiesFile = rootProject.file("local.properties")
if (localPropertiesFile.exists()) {
    localPropertiesFile.inputStream().use { stream -> localProperties.load(stream) }
}

android {
    namespace = "com.kdely.garcom"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.kdely.garcom"
        minSdk = 26
        targetSdk = 35
        versionCode = providers.gradleProperty("VERSION_CODE").orNull?.toIntOrNull() ?: 1
        versionName = providers.gradleProperty("VERSION_NAME").orNull ?: "0.1.0"

        // Mesma configuração do Kdely Entregador: URL e chave publicável do
        // Supabase vêm dos secrets do GitHub (ou local.properties no dev).
        val supabaseUrl = providers.gradleProperty("SUPABASE_URL").orNull
            ?: localProperties.getProperty("SUPABASE_URL", "")
        val supabaseKey = providers.gradleProperty("SUPABASE_PUBLISHABLE_KEY").orNull
            ?: localProperties.getProperty("SUPABASE_PUBLISHABLE_KEY", "")
        buildConfigField("String", "SUPABASE_URL", "\"$supabaseUrl\"")
        buildConfigField("String", "SUPABASE_PUBLISHABLE_KEY", "\"$supabaseKey\"")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons)
}
