import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_17
        allWarningsAsErrors = true
    }
}

dependencies {
    testImplementation(libs.junit)
}

tasks.test {
    testLogging { events("failed"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}

// Streams a file through the real protocol stack from a PC. See docs/TESTING.md.
tasks.register<JavaExec>("demoSource") {
    group = "application"
    description = "Casts a raw H.264 file to a receiver, for testing without a phone"
    classpath = sourceSets["test"].runtimeClasspath
    mainClass = "org.miracastbridge.core.DemoSourceKt"
}
