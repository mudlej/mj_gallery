pluginManagement {
    resolutionStrategy {
        eachPlugin {
            val version = requested.version ?: return@eachPlugin
            check(
                !version.contains("+") &&
                    !version.contains("[") &&
                    !version.contains("]") &&
                    !version.contains("(") &&
                    !version.contains(")") &&
                    !version.equals("latest.release", ignoreCase = true) &&
                    !version.equals("latest.integration", ignoreCase = true) &&
                    !Regex("(?i)(^|[.\\-_])(alpha|beta|rc|snapshot)([.\\-_0-9]|$)").containsMatchIn(version),
            ) {
                "Plugin ${requested.id.id} must use an exact stable version, found $version"
            }
        }
    }
    repositories {
        google {
            mavenContent { releasesOnly() }
            content {
                includeGroupByRegex("androidx\\..*")
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google\\.android\\..*")
                includeGroupByRegex("com\\.google\\.testing\\.platform(?:\\..*)?")
            }
        }
        mavenCentral {
            mavenContent { releasesOnly() }
            content {
                excludeGroupByRegex("androidx\\..*")
                excludeGroupByRegex("com\\.android.*")
                excludeGroupByRegex("com\\.google\\.android\\..*")
                excludeGroupByRegex("com\\.google\\.testing\\.platform(?:\\..*)?")
            }
        }
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google {
            mavenContent { releasesOnly() }
            content {
                includeGroupByRegex("androidx\\..*")
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google\\.android\\..*")
                includeGroupByRegex("com\\.google\\.testing\\.platform(?:\\..*)?")
            }
        }
        mavenCentral {
            mavenContent { releasesOnly() }
            content {
                excludeGroupByRegex("androidx\\..*")
                excludeGroupByRegex("com\\.android.*")
                excludeGroupByRegex("com\\.google\\.android\\..*")
                excludeGroupByRegex("com\\.google\\.testing\\.platform(?:\\..*)?")
            }
        }
    }
}

gradle.beforeProject {
    buildscript.repositories {
        google {
            mavenContent { releasesOnly() }
            content {
                includeGroupByRegex("androidx\\..*")
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google\\.android\\..*")
                includeGroupByRegex("com\\.google\\.testing\\.platform(?:\\..*)?")
            }
        }
        mavenCentral {
            mavenContent { releasesOnly() }
            content {
                excludeGroupByRegex("androidx\\..*")
                excludeGroupByRegex("com\\.android.*")
                excludeGroupByRegex("com\\.google\\.android\\..*")
                excludeGroupByRegex("com\\.google\\.testing\\.platform(?:\\..*)?")
            }
        }
    }
}

rootProject.name = "MJGallery"

include(
    ":app",
    ":domain",
    ":preferences",
    ":diagnostics",
    ":library",
    ":media",
    ":design",
    ":feature:browse",
    ":feature:viewer",
    ":feature:memories",
    ":feature:editor",
    ":feature:settings",
    ":benchmark",
)

project(":app").projectDir = file("src/app")
project(":domain").projectDir = file("src/domain")
project(":preferences").projectDir = file("src/preferences")
project(":diagnostics").projectDir = file("src/diagnostics")
project(":library").projectDir = file("src/library")
project(":media").projectDir = file("src/media")
project(":design").projectDir = file("src/design")
project(":feature").projectDir = file("src/feature")
project(":feature:browse").projectDir = file("src/feature/browse")
project(":feature:viewer").projectDir = file("src/feature/viewer")
project(":feature:memories").projectDir = file("src/feature/memories")
project(":feature:editor").projectDir = file("src/feature/editor")
project(":feature:settings").projectDir = file("src/feature/settings")
project(":benchmark").projectDir = file("src/benchmark")
