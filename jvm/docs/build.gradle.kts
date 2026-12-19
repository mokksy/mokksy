plugins {
    base
    id("dokka-convention")
}

dependencies {
    dokka(project(":a2a-client"))
    dokka(project(":a2a-models"))
    dokka(project(":mokksy-client"))
    dokka(project(":mokksy-client-kotlin"))
    dokka(project(":mokksy-server"))
}

dokka {
    moduleName.set("Mokksy")

    pluginsConfiguration.html {
        homepageLink = "https://mokksy.github.io/mokksy/"
        footerMessage = "Copyright © 2025-2026 Konstantin Pavlov"
    }

    dokkaPublications.html {
        // the Hugo site lives in docs/ at the repository root
        outputDirectory = rootDir.parentFile.resolve("docs/public/apidocs")
    }
}
