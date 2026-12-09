pluginManagement {
    repositories {
        // Optional local repository (used by the sandbox build; inert when
        // the environment variable is unset). See ../BUILD.md.
        val localRepo = System.getenv("LOCAL_MAVEN_REPO")
        if (localRepo != null) {
            maven { url = uri(localRepo) }
        }
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        val localRepo = System.getenv("LOCAL_MAVEN_REPO")
        if (localRepo != null) {
            maven { url = uri(localRepo) }
        }
        google()
        mavenCentral()
    }
}
rootProject.name = "NutritionBridge"
