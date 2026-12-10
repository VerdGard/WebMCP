import java.io.File

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.webmcp.browser"
    compileSdk = 36
    ndkVersion = "27.2.12479018"

    defaultConfig {
        applicationId = "com.webmcp.browser"
        minSdk = 23
        targetSdk = 36
        versionCode = 1
        versionName = libs.versions.versionName.get()

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        ndk {
            // arm64 covers every device that can realistically run an MCP client;
            // x86_64 keeps emulators usable for development. armeabi-v7a would need
            // a second Rust target and triple the CI time.
            abiFilters += listOf("arm64-v8a", "x86_64")
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    sourceSets {
        getByName("main") {
            kotlin.srcDirs("src/main/kotlin")
            jniLibs.srcDirs("src/main/jniLibs")
            assets.srcDirs("src/main/assets")
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            // Signed with the local debug key unless CI injects a keystore. Stated
            // in the README so artifacts are not mistaken for store-ready builds.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    testOptions {
        unitTests {
            // android.util/android.net stubs return defaults instead of throwing;
            // the pure-logic tests (URL resolution, tool coverage) need no more.
            isReturnDefaultValues = true
        }
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.webkit)
    implementation(libs.androidx.documentfile)
    implementation(libs.kotlinx.coroutines.android)

    debugImplementation(libs.androidx.ui.tooling)
    debugImplementation(libs.androidx.ui.test.manifest)

    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.core)
}

// Cross-compile the Rust core before the APK is packaged. The task is skipped
// (not failed) when cargo/NDK are absent, so UI-only builds still work.
val buildRustCore by tasks.registering(Exec::class) {
    description = "Cross-compile the Rust MCP core into app/src/main/jniLibs."
    group = "build"
    workingDir = rootProject.projectDir
    commandLine("bash", "scripts/build-rust.sh")
    inputs.dir(rootProject.layout.projectDirectory.dir("core/src"))
    inputs.file(rootProject.layout.projectDirectory.file("core/Cargo.toml"))
    inputs.file(rootProject.layout.projectDirectory.file("scripts/build-rust.sh"))
    outputs.dir(layout.projectDirectory.dir("src/main/jniLibs"))
    outputs.file(layout.projectDirectory.file("src/main/assets/mcp/tools.json"))
    isIgnoreExitValue = false
    onlyIf {
        // Gradle cannot see the Rust toolchain in the sandbox, so check here.
        val cargo = System.getenv("PATH").orEmpty()
            .split(File.pathSeparator)
            .any { File(it, "cargo").canExecute() }
        cargo
    }
}

tasks.named("preBuild") { dependsOn(buildRustCore) }

// The catalog asset is generated from the Rust registry; a missing file means the
// two sides can drift, so fail fast with the exact command to run.
val checkToolCatalog by tasks.registering {
    val asset = layout.projectDirectory.file("src/main/assets/mcp/tools.json")
    doLast {
        val f = asset.asFile
        if (!f.exists() || f.length() < 64L) {
            throw GradleException(
                "missing " + f.path + "; run " +
                    "`cargo run --bin webmcp-gen-tools -- ../app/src/main/assets/mcp/tools.json` in core/",
            )
        }
    }
}

tasks.named("preBuild") { dependsOn(checkToolCatalog) }
