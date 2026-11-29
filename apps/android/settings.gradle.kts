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

rootProject.name = "SushrutAI"

include(":app")
include(":core:designsystem")
include(":domain:clinical")
include(":domain:conversation")
include(":core:data")
include(":data:ai")
include(":voice")
include(":baselineprofile")
