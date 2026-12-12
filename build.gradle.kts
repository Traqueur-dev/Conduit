import com.vanniktech.maven.publish.JavaLibrary
import com.vanniktech.maven.publish.JavaPlatform
import com.vanniktech.maven.publish.JavadocJar
import com.vanniktech.maven.publish.MavenPublishBaseExtension
import com.vanniktech.maven.publish.SourcesJar

plugins {
    `java-library`
    id("com.vanniktech.maven.publish") version "0.37.0" apply false
}

// Published modules: Gradle project name (the artifactId) -> description. Java module names are in each module-info.
val publishedModules = mapOf(
    "conduit-core" to
            "Typed messages between the instances of a service: broadcast, unicast and acknowledgments over a " +
            "pluggable transport, with an in-memory transport for tests (core)",
    "conduit-redis" to "Redis Pub/Sub transport for Conduit (Lettuce)",
    "conduit-rabbitmq" to "RabbitMQ transport for Conduit (AMQP client)",
    "conduit-nats" to "NATS transport for Conduit (jnats)",
    "conduit-transport-tck" to "The test suite every Conduit transport must pass (JUnit)",
    "conduit-bom" to "Conduit Bill of Materials: aligns the versions of the Conduit modules",
)

allprojects {
    group = "dev.traqueur.conduit"
    version = property("version") as String

    repositories {
        mavenCentral()
    }
}

// jpms-test and guarantees-test are not published: they check the modules from an application that
// uses them, and what docs/GUARANTEES.md states.
configure(subprojects.filter { it.name in publishedModules }) {
    apply(plugin = "com.vanniktech.maven.publish")

    if (name != "conduit-bom") {
        apply(plugin = "java-library")

        // Bytecode and API level of Java 21, whatever JDK runs the build (the CI also builds on 25).
        tasks.withType<JavaCompile>().configureEach {
            options.release = 21
            options.encoding = "UTF-8"
        }

        // A published module documents its whole public API: a Javadoc warning fails the build.
        tasks.withType<Javadoc>().configureEach {
            options.encoding = "UTF-8"
            (options as StandardJavadocDocletOptions).addBooleanOption("Werror", true)
        }

        tasks.named<Jar>("jar") {
            manifest {
                attributes("Implementation-Version" to project.version.toString())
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
    }

    // Maven Central (Central Portal) and the POM, for every published module.
    // Credentials and signing key come from Gradle properties, in the CI from the environment:
    // ORG_GRADLE_PROJECT_mavenCentralUsername, ORG_GRADLE_PROJECT_mavenCentralPassword,
    // ORG_GRADLE_PROJECT_signingInMemoryKey, ORG_GRADLE_PROJECT_signingInMemoryKeyPassword.
    val summary = publishedModules.getValue(project.name)
    configure<MavenPublishBaseExtension> {
        // The bom applies java-platform in its own script, after this block runs
        plugins.withId("java-platform") {
            configure(JavaPlatform())
        }
        plugins.withId("java-library") {
            configure(JavaLibrary(javadocJar = JavadocJar.Javadoc(), sourcesJar = SourcesJar.Sources()))
        }

        coordinates(project.group.toString(), project.name, project.version.toString())
        publishToMavenCentral()
        // Signed when a key is given: always in the release workflow, never needed for a local build
        if (providers.gradleProperty("signingInMemoryKey").isPresent) {
            signAllPublications()
        }

        pom {
            name.set(project.name)
            description.set(summary)
            inceptionYear.set("2025")
            url.set("https://github.com/Traqueur-dev/Conduit")
            licenses {
                license {
                    name.set("MIT License")
                    url.set("https://opensource.org/licenses/MIT")
                    distribution.set("repo")
                }
            }
            developers {
                developer {
                    id.set("traqueur")
                    name.set("Traqueur")
                    url.set("https://github.com/Traqueur-dev")
                }
            }
            scm {
                connection.set("scm:git:git://github.com/Traqueur-dev/Conduit.git")
                developerConnection.set("scm:git:ssh://git@github.com/Traqueur-dev/Conduit.git")
                url.set("https://github.com/Traqueur-dev/Conduit")
            }
            issueManagement {
                system.set("GitHub")
                url.set("https://github.com/Traqueur-dev/Conduit/issues")
            }
        }
    }
}

// examples/ is documentation: every `check` compiles the examples and runs them against real brokers
// (examples/test, with Testcontainers), so that they cannot drift from the API nor stop working.
sourceSets {
    create("examples") {
        java.srcDir("examples")
        java.exclude("test/**")
    }
    create("examplesTest") {
        java.srcDir("examples")
        java.include("test/**")
        compileClasspath += sourceSets["examples"].output
        runtimeClasspath += sourceSets["examples"].output
    }
}

tasks.withType<JavaCompile>().configureEach {
    options.release = 21
    options.encoding = "UTF-8"
}

dependencies {
    "examplesImplementation"(project(":conduit-redis"))
    "examplesImplementation"(project(":conduit-rabbitmq"))
    "examplesImplementation"(project(":conduit-nats"))

    "examplesTestImplementation"(project(":conduit-redis"))
    "examplesTestImplementation"(project(":conduit-rabbitmq"))
    "examplesTestImplementation"(project(":conduit-nats"))
    "examplesTestImplementation"("org.junit.jupiter:junit-jupiter:6.0.1")
    "examplesTestImplementation"("org.testcontainers:testcontainers:2.0.2")
    "examplesTestImplementation"("org.testcontainers:testcontainers-rabbitmq:2.0.2")
    "examplesTestRuntimeOnly"("org.junit.platform:junit-platform-launcher:6.0.1")
}

val examplesTest = tasks.register<Test>("examplesTest") {
    description = "Runs every example against Redis and RabbitMQ in containers."
    group = "verification"
    testClassesDirs = sourceSets["examplesTest"].output.classesDirs
    classpath = sourceSets["examplesTest"].runtimeClasspath
    useJUnitPlatform()
    testLogging {
        events("passed", "skipped", "failed", "standardOut", "standardError")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

// ./gradlew runExample -Pexample=basic.UnicastExample, against the brokers that examples/support/Brokers finds
tasks.register<JavaExec>("runExample") {
    description = "Runs one example: -Pexample=basic.UnicastExample (a class of examples/, without the 'examples.' prefix)."
    group = "application"
    classpath = sourceSets["examples"].runtimeClasspath
    mainClass = providers.gradleProperty("example").map { "examples.$it" }
    doFirst {
        require(mainClass.isPresent) { "Name the example: ./gradlew runExample -Pexample=basic.UnicastExample" }
    }
}

tasks.named("check") {
    dependsOn(examplesTest)
}
