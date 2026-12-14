pluginManagement {
    includeBuild("build-logic")
}

rootProject.name = "mokksy"

include(
    ":a2a-client",
    ":a2a-models",
    ":conformance",
    ":mokksy-client-kotlin",
    ":mokksy-client",
    ":mokksy-server",
    ":test-utils",
    ":docs",
)
