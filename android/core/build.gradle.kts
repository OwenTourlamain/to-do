plugins {
    kotlin("jvm")
}

kotlin {
    jvmToolchain(21)
    compilerOptions {
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17
        allWarningsAsErrors = true
    }
}

java {
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    testImplementation(kotlin("test"))
    testImplementation("org.json:json:20261213")
}

tasks.test {
    useJUnitPlatform()
    // The cases that the server's tests use too.
    val fixtures = rootDir.resolve("../server/tests/fixtures")
    inputs.dir(fixtures)
    systemProperty("fixtures", fixtures.path)
}
