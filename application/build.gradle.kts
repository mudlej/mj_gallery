import org.gradle.api.tasks.testing.Test
import org.gradle.api.artifacts.dsl.LockMode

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


allprojects {
    dependencyLocking {
        lockMode.set(LockMode.STRICT)
        lockAllConfigurations()
    }

    configurations.configureEach {
        resolutionStrategy.eachDependency {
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
