pluginManagement {
    repositories {
        // Pass -Pyunxia.mirror=aliyun (or set it in ~/.gradle/gradle.properties) to resolve through
        // Aliyun's public Maven mirror, e.g. on networks where Maven Central is slow or unreachable.
        if (settings.providers.gradleProperty("yunxia.mirror").orNull == "aliyun") {
            google()
            maven("https://maven.aliyun.com/repository/gradle-plugin")
            maven("https://maven.aliyun.com/repository/public")
        } else {
            google()
            mavenCentral()
            gradlePluginPortal()
        }
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        if (providers.gradleProperty("yunxia.mirror").orNull == "aliyun") {
            google()
            maven("https://maven.aliyun.com/repository/public")
        } else {
            google()
            mavenCentral()
        }
    }
}

rootProject.name = "Yunxia"

include(
    ":app",
    ":core:designsystem",
    ":core:oss",
    ":core:crypto",
    ":core:data",
    ":feature:onboarding",
    ":feature:browser",
    ":feature:upload",
    ":feature:preview",
    ":feature:transfer",
    ":feature:settings",
    ":feature:security",
    ":feature:backup",
    ":feature:vault",
)
