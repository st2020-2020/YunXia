plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.ksp) apply false
}

// Robolectric fetches the Android runtime itself, outside Gradle's repositories. Send it to the same mirror.
if (providers.gradleProperty("yunxia.mirror").orNull == "aliyun") {
    subprojects {
        tasks.withType<Test>().configureEach {
            systemProperty("robolectric.dependency.repo.url", "https://maven.aliyun.com/repository/public")
            systemProperty("robolectric.dependency.repo.id", "aliyun")
        }
    }
}
