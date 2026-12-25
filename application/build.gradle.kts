import com.mudlej.mjgallery.architecture.ProjectDependencyArchitectureTask
import org.gradle.api.artifacts.ProjectDependency
import org.gradle.api.artifacts.dsl.LockMode
import org.gradle.api.tasks.testing.Test

private val GRAPH_FIELD_SEPARATOR = "\u001f"
private val ARCHITECTURE_LIFECYCLE_TASK_NAMES = setOf(
    "assembleDebug",
    "assembleDebugAndroidTest",
    "assembleBenchmark",
    "assembleDev",
    "assembleRelease",
    "assembleReleaseAndroidTest",
    "connectedDebugAndroidTest",
    "connectedReleaseAndroidTest",
    "lintDebug",
    "testDebugUnitTest",
)

buildscript {
    dependencies {
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.4.0")
    }
    configurations.classpath {
        resolutionStrategy.activateDependencyLocking()
    }
}

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.android.test) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.hilt) apply false
}

apply(from = rootProject.file("gradle/supply-chain.gradle"))
fun isReviewedToolPrerelease(group: String?, version: String): Boolean =
    group == "com.google.testing.platform" && version == "0.0.9-alpha04"

val navigationEventVersion: String = libs.versions.navigationevent.get()


allprojects {
    dependencyLocking {
        lockMode.set(LockMode.STRICT)
        lockAllConfigurations()
    }

    configurations.configureEach {
        resolutionStrategy.eachDependency {
            if (requested.group == "androidx.navigationevent") useVersion(navigationEventVersion)
            val selector = requested.version ?: return@eachDependency
            val singletonExact = Regex("^\\[([^,\\]]+)]$").matchEntire(selector)?.groupValues?.get(1)
            val exact = singletonExact ?: selector
            check(
                singletonExact != null ||
                    (
                        !selector.contains("+") &&
                            !selector.contains("[") &&
                            !selector.contains("]") &&
                            !selector.contains("(") &&
                            !selector.contains(")") &&
                            !selector.contains(",") &&
                            !selector.equals("latest.release", ignoreCase = true) &&
                            !selector.equals("latest.integration", ignoreCase = true)
                    ),
            ) {
                "Non-exact dependency selector is prohibited: ${requested.group}:${requested.name}:$selector"
            }
            val prerelease = Regex("(?i)(^|[.\\-_])(alpha|beta|rc|snapshot)([.\\-_0-9]|$)")
                .containsMatchIn(exact)
            val reviewedToolException =
                isReviewedToolPrerelease(requested.group, exact) &&
                    name.startsWith("_internal-unified-test-platform")
            check(!prerelease || reviewedToolException) {
                "Prerelease dependency is prohibited: ${requested.group}:${requested.name}:$selector in $path:$name"
            }
        }

        resolutionStrategy.componentSelection {
            all {
                val version = candidate.version
                val prerelease = Regex("(?i)(^|[.\\-_])(alpha|beta|rc|snapshot)([.\\-_0-9]|$)")
                    .containsMatchIn(version)
                val reviewedToolException =
                    isReviewedToolPrerelease(candidate.group, version) &&
                        name.startsWith("_internal-unified-test-platform")
                if (prerelease && !reviewedToolException) {
                    reject("MJ Gallery admits stable dependencies only")
                }
            }
        }
    }

    tasks.withType<Test>().configureEach {
        useJUnitPlatform()
        val filteredRun = providers.gradleProperty("mjFilteredTestTask").orNull == path
        onlyIf("an explicit test filter must have test classes") { task ->
            val test = task as Test
            if (filteredRun && test.candidateClassFiles.isEmpty) {
                throw GradleException("No test classes in ${test.path} for the requested --tests filter")
            }
            true
        }
    }
}

val verifyProjectDependencyArchitecture = tasks.register<ProjectDependencyArchitectureTask>(
    "verifyProjectDependencyArchitecture",
) {
    group = "verification"
    description = "Checks configured project dependencies against the approved module boundaries."
    runNegativeControls.set(false)
}

val verifyProjectDependencyArchitectureNegativeControls =
    tasks.register<ProjectDependencyArchitectureTask>("verifyProjectDependencyArchitectureNegativeControls") {
        group = "verification"
        description = "Exercises the project dependency guard against the configured graph and controlled deltas."
        runNegativeControls.set(true)
    }

val architectureWiredTaskPaths = mutableSetOf<String>()
subprojects {
    tasks.matching { task ->
        task.name in ARCHITECTURE_LIFECYCLE_TASK_NAMES
    }.configureEach {
        dependsOn(verifyProjectDependencyArchitecture)
        architectureWiredTaskPaths += path
    }
}

gradle.projectsEvaluated {
    val configuredProjects = rootProject.allprojects.sortedBy { it.path }
    val declarations = configuredProjects.flatMap { source ->
        source.configurations.sortedBy { it.name }.flatMap { configuration ->
            configuration.dependencies.withType(ProjectDependency::class.java).map { dependency ->
                listOf(source.path, configuration.name, dependency.path)
                    .joinToString(GRAPH_FIELD_SEPARATOR)
            }
        }
    }.distinct().sorted()
    val inheritance = configuredProjects.flatMap { source ->
        source.configurations.sortedBy { it.name }.flatMap { configuration ->
            configuration.extendsFrom.map { parent ->
                listOf(source.path, configuration.name, parent.name)
                    .joinToString(GRAPH_FIELD_SEPARATOR)
            }
        }
    }.distinct().sorted()
    val names = configuredProjects.flatMap { source ->
        source.configurations.map { configuration ->
            listOf(source.path, configuration.name).joinToString(GRAPH_FIELD_SEPARATOR)
        }
    }.distinct().sorted()
    val production = listOf("debugRuntimeClasspath", "benchmarkRuntimeClasspath", "releaseRuntimeClasspath")
        .map { configuration -> listOf(":app", configuration).joinToString(GRAPH_FIELD_SEPARATOR) }
    val requiredLifecycleTasks = configuredProjects.flatMap { project ->
        project.tasks.matching { it.name in ARCHITECTURE_LIFECYCLE_TASK_NAMES }.map { it.path }
    }.distinct().sorted()
    val wiredLifecycleTasks = architectureWiredTaskPaths.sorted()
    val architectureTasks = listOf(
        verifyProjectDependencyArchitecture,
        verifyProjectDependencyArchitectureNegativeControls,
    )
    architectureTasks.forEach { task ->
        task.configure {
            this.declarations.set(declarations)
            configurationInheritance.set(inheritance)
            configurationNames.set(names)
            appProductionConfigurations.set(production)
            projectNames.set(configuredProjects.map { it.path })
            this.requiredLifecycleTasks.set(requiredLifecycleTasks)
            this.wiredLifecycleTasks.set(wiredLifecycleTasks)
        }
    }
}
