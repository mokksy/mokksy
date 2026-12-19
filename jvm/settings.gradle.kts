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
    ":examples",
)

// The code behind the mokksy.dev documentation lives beside the other languages' examples
project(":examples").projectDir = file("../examples/jvm")
