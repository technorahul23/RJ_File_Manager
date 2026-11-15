rootProject.name = "family-vault-web"

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories { mavenCentral() }
}
pluginManagement {
    repositories { gradlePluginPortal(); mavenCentral() }
}

include("core", "server", "web", "app")
