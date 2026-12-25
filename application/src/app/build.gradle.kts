plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

val debugVersionCode = providers.gradleProperty("mjDebugVersionCode")
    .map { raw ->
        raw.toIntOrNull()?.takeIf { it > 0 }
            ?: throw GradleException("mjDebugVersionCode must be a positive Int")
    }
    .orElse(1)

val devBuild = providers.gradleProperty("mjDevBuild").orNull?.let { raw ->
    raw.toIntOrNull()?.takeIf { it > 0 }
        ?: throw GradleException("mjDevBuild must be a positive Int")
}

val releaseAbis = listOf("armeabi-v7a", "arm64-v8a", "x86", "x86_64")
val onlyAbi = providers.gradleProperty("mjAbi").orNull?.also { abi ->
    require(abi in releaseAbis) { "mjAbi must be one of $releaseAbis" }
}
val abiApks = providers.gradleProperty("mjAbiApks").isPresent || onlyAbi != null

android {
    namespace = "com.mudlej.mjgallery"
    testBuildType = providers.gradleProperty("mjTestBuildType")
        .map { value ->
            require(value == "debug" || value == "release") {
                "mjTestBuildType must be debug or release"
            }
            value
        }
        .orElse("debug")
        .get()
    compileSdk = 37
    buildToolsVersion = "36.0.0"
    resourcePrefix = "mj_"

    defaultConfig {
        applicationId = "com.mudlej.mjgallery"
        minSdk = 30
        targetSdk = 36
        versionCode = 50
        versionName = "1.2.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        if (!abiApks) {
            ndk {
                abiFilters += releaseAbis
            }
        }
    }

    splits {
        abi {
            isEnable = abiApks
            reset()
            include(*(onlyAbi?.let(::listOf) ?: releaseAbis).toTypedArray())
            isUniversalApk = false
        }
    }

    dependenciesInfo {
        includeInApk = false
    }

    buildFeatures {
        compose = true
        buildConfig = true
        resValues = true
    }

    androidResources {
        generateLocaleConfig = true
        localeFilters += listOf("en", "ar")
    }

    packaging {
        dex { useLegacyPackaging = true }
    }

    sourceSets.getByName("main").assets.srcDir(
        rootProject.layout.buildDirectory.dir("generated/mjGalleryLicenses").get().asFile,
    )

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildTypes {
        getByName("debug") {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
            isDebuggable = true
        }
        getByName("release") {
            isDebuggable = false
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = null
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
                "release-control-rules.pro",
            )
            testProguardFiles("test-proguard-rules.pro")
        }
        create("benchmark") {
            initWith(getByName("release"))
            applicationIdSuffix = ".benchmark"
            versionNameSuffix = "-benchmark"
            isDebuggable = false
            isProfileable = true
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "release"
        }
        create("dev") {
            initWith(getByName("release"))
            applicationIdSuffix = ".dev"
            versionNameSuffix = "-dev" + devBuild?.let { ".$it" }.orEmpty()
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "release"
        }
    }
}

providers.gradleProperty("mjReleaseControlLockFile").orNull?.let { configuredPath ->
    require(providers.gradleProperty("mjTestBuildType").orNull == "release") {
        "mjReleaseControlLockFile is only valid for release instrumentation"
    }
    val lockFile = file(configuredPath).canonicalFile
    require(lockFile.isFile) {
        "mjReleaseControlLockFile must name an existing regular file"
    }
    val repositoryRoot = rootProject.projectDir.canonicalFile
    require(!lockFile.toPath().startsWith(repositoryRoot.toPath())) {
        "mjReleaseControlLockFile must remain outside the repository"
    }
    dependencyLocking {
        this.lockFile = lockFile
    }
}


androidComponents {
    onVariants(selector().withBuildType("debug")) { variant ->
        variant.outputs.forEach { output ->
            output.versionCode.set(debugVersionCode)
        }
    }
    onVariants(selector().withBuildType("dev")) { variant ->
        variant.outputs.forEach { output ->
            output.versionCode.set(devBuild ?: 1)
        }
    }
    onVariants(selector().withBuildType("release")) { variant ->
        variant.outputs.forEach { output ->
            val abi = output.filters.find { it.filterType == com.android.build.api.variant.FilterConfiguration.FilterType.ABI }
            if (abi != null) {
                output.versionCode.set(android.defaultConfig.versionCode!! + releaseAbis.indexOf(abi.identifier) + 1)
            }
        }
    }
}

apply(from = rootProject.file("gradle/release-control-rules.gradle"))

kotlin {
    jvmToolchain(17)
    compilerOptions {
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17
    }
}

hilt {
    enableAggregatingTask = true
}

tasks.matching {
    (it.name.startsWith("merge") && it.name.endsWith("Assets")) || it.name.contains("lint", ignoreCase = true)
}.configureEach {
    dependsOn(rootProject.tasks.named("generateReleaseLicenseInventory"))
}


dependencies {
    implementation(project(":domain"))
    implementation(project(":preferences"))
    implementation(project(":diagnostics"))
    implementation(project(":library"))
    implementation(project(":media"))
    implementation(project(":design"))
    implementation(project(":feature:browse"))
    implementation(project(":feature:viewer"))
    implementation(project(":feature:memories"))
    implementation(project(":feature:editor"))
    implementation(project(":feature:settings"))

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.viewmodel.navigation3)
    implementation(libs.androidx.paging.compose)
    implementation(libs.androidx.navigation3.runtime)
    implementation(libs.androidx.navigation3.ui)
    implementation(libs.androidx.window)
    implementation(libs.androidx.profileinstaller)
    implementation(libs.arrow.core)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)


    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
    androidTestDebugImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestDebugImplementation(libs.androidx.test.espresso.core)
    androidTestDebugImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestDebugImplementation(libs.androidx.test.rules)
    androidTestImplementation(libs.androidx.test.uiautomator)
    androidTestDebugImplementation(libs.androidx.room.runtime)
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}
