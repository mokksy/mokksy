import com.vanniktech.maven.publish.JavaLibrary
import com.vanniktech.maven.publish.JavadocJar
import com.vanniktech.maven.publish.KotlinJvm
import com.vanniktech.maven.publish.KotlinMultiplatform
import com.vanniktech.maven.publish.SourcesJar
import org.jetbrains.dokka.gradle.tasks.DokkaGenerateModuleTask

/*
 * Publishing convention for Java, Kotlin/JVM and Kotlin Multiplatform modules.
 * Configures Maven Central publishing; Kotlin modules ship HTML docs as javadoc.jar.
 */
plugins {
    `maven-publish`
    id("com.vanniktech.maven.publish")
}

/**
 * Task that provides HTML documentation directory for javadoc jar creation.
 * Dokka Javadoc doesn't support KMP, so HTML format is used.
 * Maven Central accepts HTML docs in the javadoc JAR.
 *
 * This is a Sync task that copies Dokka output to a staging directory,
 * which Vanniktech uses to create the javadoc jar.
 */
tasks.register<Sync>("dokkaHtmlForJavadoc") {
    group = "dokka"
    description = "Prepares Dokka HTML output for javadoc jar."
    from(
        tasks
            .named<DokkaGenerateModuleTask>("dokkaGenerateModuleHtml")
            .flatMap { it.outputDirectory },
    )
    into(layout.buildDirectory.dir("dokka-javadoc"))
}

mavenPublishing {
    // Local publishing is used for development and sample builds; do not wire signing into that task graph.
    // Keep signing enabled for any non-local publish invocation.
    val shouldSignPublications =
        gradle.startParameter.taskNames.any { taskName ->
            val requestedTask = taskName.substringAfterLast(':')
            requestedTask.startsWith("publish", ignoreCase = true) &&
                !requestedTask.endsWith("ToMavenLocal", ignoreCase = true)
        }
    if (shouldSignPublications) {
        signAllPublications()
    }
    publishToMavenCentral(automaticRelease = false)

    // a module renames its artifact in its own gradle.properties (artifactId=...): signing reads it right after this
    coordinates(project.group.toString(), findProperty("artifactId")?.toString() ?: project.name, project.version.toString())

    val dokkaJar = JavadocJar.Dokka("dokkaHtmlForJavadoc")
    when {
        pluginManager.hasPlugin("org.jetbrains.kotlin.multiplatform") ->
            configure(KotlinMultiplatform(javadocJar = dokkaJar, sourcesJar = SourcesJar.Sources()))
        pluginManager.hasPlugin("org.jetbrains.kotlin.jvm") ->
            configure(KotlinJvm(javadocJar = dokkaJar, sourcesJar = SourcesJar.Sources()))
        else -> configure(JavaLibrary(javadocJar = JavadocJar.Javadoc(), sourcesJar = SourcesJar.Sources()))
    }

    pom {
        name = project.name
        // lazy: a module's build script sets its description after this plugin is applied
        description = provider { project.description }
        url = "https://mokksy.dev"
        inceptionYear = "2025"

        licenses {
            license {
                name = "Apache License, Version 2.0"
                url = "https://www.apache.org/licenses/LICENSE-2.0.txt"
            }
        }

        developers {
            developer {
                id = "kpavlov"
                roles = setOf("author", "developer")
                name = "Konstantin Pavlov"
                url = "https://github.com/kpavlov"
            }
        }

        scm {
            connection = "scm:git:git://github.com/mokksy/mokksy.git"
            developerConnection = "scm:git:ssh://github.com/mokksy/mokksy.git"
            url = "https://github.com/mokksy/mokksy"
        }

        issueManagement {
            url = "https://github.com/mokksy/mokksy/issues"
            system = "GitHub"
        }
    }
}
