import org.jetbrains.changelog.markdownToHTML
import org.jetbrains.intellij.platform.gradle.IntelliJPlatformType
import org.jetbrains.intellij.platform.gradle.TestFrameworkType
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.changelog")
    id("org.jetbrains.intellij.platform")
}

val platformVersion = providers.gradleProperty("platformVersion").get()

kotlin {
    jvmToolchain(21)
    compilerOptions { jvmTarget = JvmTarget.JVM_21 }
}

// Read more: https://plugins.jetbrains.com/docs/intellij/tools-intellij-platform-gradle-plugin.html
dependencies {
    testImplementation(libs.junit)
    testImplementation("org.opentest4j:opentest4j:1.3.0")

    intellijPlatform {
        intellijIdeaCommunity(platformVersion)
        testFramework(TestFrameworkType.Platform)
    }
}

intellijPlatform {
    pluginConfiguration {
        name = "Plist Support"
        version = providers.gradleProperty("version")

        description = providers.fileContents(layout.projectDirectory.file("README.md")).asText.map {
            val start = "<!-- Plugin description -->"
            val end = "<!-- Plugin description end -->"
            with(it.lines()) {
                if (!containsAll(listOf(start, end))) {
                    throw GradleException("Plugin description section not found in README.md")
                }
                subList(indexOf(start) + 1, indexOf(end)).joinToString("\n").let(::markdownToHTML)
            }
        }

        // Latest section of CHANGELOG.md (first "## [" block), rendered as HTML.
        changeNotes = providers.fileContents(layout.projectDirectory.file("CHANGELOG.md")).asText.map {
            val lines = it.lines()
            val start = lines.indexOfFirst { l -> l.startsWith("## [") }
            val end = lines.drop(start + 1).indexOfFirst { l -> l.startsWith("## [") }
                .let { i -> if (i < 0) lines.size else start + 1 + i }
            markdownToHTML(lines.subList(start + 1, end).joinToString("\n"))
        }

        ideaVersion {
            sinceBuild = providers.gradleProperty("pluginSinceBuild")
            untilBuild = provider { null }
        }
    }

    signing {
        certificateChain = providers.environmentVariable("CERTIFICATE_CHAIN")
        privateKey = providers.environmentVariable("PRIVATE_KEY")
        password = providers.environmentVariable("PRIVATE_KEY_PASSWORD")
    }

    publishing {
        token = providers.environmentVariable("PUBLISH_TOKEN")
        channels = providers.gradleProperty("version").map {
            listOf(it.substringAfter('-', "").substringBefore('.').ifEmpty { "default" })
        }
    }

    pluginVerification {
        ides {
            // Oldest supported, a mid release and the newest one. Add more locally when needed.
            create(IntelliJPlatformType.IntellijIdeaCommunity, "2024.3.5")
            create(IntelliJPlatformType.IntellijIdeaCommunity, "2025.2.4")
            create(IntelliJPlatformType.IntellijIdea, "2026.2.7")
        }
    }
}

changelog {
    groups.empty()
    repositoryUrl = providers.gradleProperty("pluginRepositoryUrl")
}

tasks {
    wrapper { gradleVersion = providers.gradleProperty("gradleVersion").get() }
    test { useJUnit() }
}
