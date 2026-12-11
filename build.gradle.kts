plugins {
    `java-library`
}

allprojects {
    group = "dev.traqueur.conduit"
    version = "4.0.0"

    repositories {
        mavenCentral()
    }
}

subprojects {
    if (name == "conduit-bom") return@subprojects

    apply(plugin = "java-library")
    apply(plugin = "maven-publish")

    java {
        withSourcesJar()
        withJavadocJar()
    }

    // Bytecode and API level of Java 21, whatever JDK runs the build.
    tasks.withType<JavaCompile>().configureEach {
        options.release = 21
    }

    tasks.named<Jar>("jar") {
        manifest {
            // conduit-core -> dev.traqueur.conduit.core
            attributes("Automatic-Module-Name" to "dev.traqueur.conduit." + project.name.removePrefix("conduit-"))
        }
    }

    tasks.withType<Test>().configureEach {
        useJUnitPlatform()

        testLogging {
            events("passed", "skipped", "failed", "standardOut", "standardError")
            exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
            showExceptions = true
            showCauses = true
            showStackTraces = true
        }
    }

    dependencies {
        "testImplementation"("org.junit.jupiter:junit-jupiter:6.0.1")
        "testImplementation"("org.assertj:assertj-core:3.27.6")
        "testImplementation"("org.awaitility:awaitility:4.3.0")
        "testRuntimeOnly"("org.junit.platform:junit-platform-launcher:6.0.1")
    }

    extensions.configure<PublishingExtension> {
        publications {
            create<MavenPublication>("maven") {
                from(components["java"])
            }
        }
    }
}

// examples/ is documentation: compiled by every `check`, so that it cannot drift from the API.
sourceSets {
    create("examples") {
        java.srcDir("examples")
    }
}

tasks.named<JavaCompile>("compileExamplesJava") {
    options.release = 21
}

dependencies {
    "examplesImplementation"(project(":conduit-redis"))
    "examplesImplementation"(project(":conduit-rabbitmq"))
    "examplesImplementation"(project(":conduit-nats"))
}

tasks.named("check") {
    dependsOn("compileExamplesJava")
}
