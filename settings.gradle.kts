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

rootProject.name = "atom"

include(
    ":core",
    ":llm:cloud",
    ":linked",
    ":desktop",
    ":engine:litert",
    ":engine:llamacpp",
    ":device",
    ":context",
    ":models",
    ":voice",
    ":ui",
    ":characters",
    ":overlay",
    ":linux",
    ":web",
    ":extend",
    ":automation",
    ":vdisplay",
    ":xposed",
    ":general",
    ":app",
    ":ondevice-pack",
)
