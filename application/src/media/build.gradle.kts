plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

val libwebpInputs: File = file(providers.gradleProperty("mj.libwebp.inputs").orElse(rootDir.resolve("../source-inputs").path).get())
val libwebpArchive: File = libwebpInputs.resolve("libwebp-1.6.0.tar.gz")
val libwebpTree: File = libwebpInputs.resolve("libwebp-1.6.0")
val libwebpVerified = layout.buildDirectory.file("libwebp/verified-libwebp-1.6.0.txt")
val verifyLibwebpSource by tasks.registering(Exec::class) {
    group = "verification"
    description = "Proves the libwebp source tree is the unmodified, checksum-verified 1.6.0 archive before CMake reads it."
    val archive = libwebpArchive
    val tree = libwebpTree
    val stamp = libwebpVerified
    inputs.files(archive).withPropertyName("archive")
    inputs.files(fileTree(tree)).withPropertyName("tree")
    inputs.files(rootDir.resolve("scripts/libwebp-source.py"), rootDir.resolve("supply-chain/libwebp/patches/series"))
        .withPropertyName("verifier")
    outputs.file(stamp)
    commandLine("python3", rootDir.resolve("scripts/libwebp-source.py").path, "verify", archive.path, tree.path)
    doFirst {
        if (!archive.isFile || !tree.isDirectory) {
            throw GradleException("Missing libwebp 1.6.0 source input under ${archive.parent}; run `just libwebp-prepare` first")
        }
    }
    doLast { stamp.get().asFile.writeText("verified ${archive.name} ${tree.name}\n") }
}
tasks.configureEach {
    if (name.startsWith("configureCMake") || name.startsWith("buildCMake") || name.startsWith("externalNativeBuild")) {
        dependsOn(verifyLibwebpSource)
    }
}

android {
    namespace = "com.mudlej.mjgallery.media"
    compileSdk = 37
    buildToolsVersion = "36.0.0"
    resourcePrefix = "media_"

    ndkVersion = "28.2.13676358"

    defaultConfig {
        minSdk = 30
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64")
        }
        externalNativeBuild {
            cmake {
                arguments += listOf("-DMJ_LIBWEBP_SOURCE=${libwebpTree.path}", "-DANDROID_STL=none")
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    buildFeatures { compose = true }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    jvmToolchain(17)
    compilerOptions {
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17
    }
}

dependencies {
    implementation(project(":domain"))
    implementation(libs.arrow.core)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.coil)
    implementation(libs.coil.compose)
    implementation(libs.coil.video)
    implementation(libs.telephoto)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.ui.compose)
    implementation(libs.media3.common)
    implementation(libs.media3.transformer)
    implementation(libs.media3.effect)
    implementation(libs.androidx.exifinterface)
    implementation(libs.androidx.heifwriter)
    implementation(libs.gif)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.hilt.android)
    implementation(libs.kotlinx.coroutines.android)
    ksp(libs.hilt.compiler)
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
}
