pluginManagement {
    repositories {
        google()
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

rootProject.name = "SwissKnife"

include(":app")
include(":core:pipeline")
include(":engine:media")
include(":engine:vision")
include(":engine:speech")
include(":feature:download") // linked into the `full` flavor only (see app/build.gradle.kts)
