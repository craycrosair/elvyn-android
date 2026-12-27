pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "ELVYN"

include(":app")
include(":core:common")
include(":core:security")
include(":core:database")
include(":core:inference")
include(":core:models")
include(":core:memory")
include(":core:documents")
include(":core:agent")
include(":core:designsystem")
