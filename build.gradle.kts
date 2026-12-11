import com.vanniktech.maven.publish.JavaLibrary
import com.vanniktech.maven.publish.JavaPlatform
import com.vanniktech.maven.publish.JavadocJar
import com.vanniktech.maven.publish.MavenPublishBaseExtension
import com.vanniktech.maven.publish.SourcesJar

plugins {
    `java-library`
    id("com.vanniktech.maven.publish") version "0.37.0" apply false
}

// Published modules: Gradle project name -> (Java module name, description). The artifactId is the project name.
val publishedModules = mapOf(
    "conduit-core" to ("fr.traqueur.conduit" to
            "Typed messages between the instances of a service: broadcast, unicast and acknowledgments over a " +
            "pluggable transport, with an in-memory transport for tests (core)"),
    "conduit-redis" to ("fr.traqueur.conduit.redis" to "Redis Pub/Sub transport for Conduit (Lettuce)"),
    "conduit-rabbitmq" to ("fr.traqueur.conduit.rabbitmq" to "RabbitMQ transport for Conduit (AMQP client)"),
    "conduit-nats" to ("fr.traqueur.conduit.nats" to "NATS transport for Conduit (jnats)"),
    "conduit-bom" to (null to "Conduit Bill of Materials: aligns the versions of the Conduit modules"),
)

allprojects {
    group = "dev.traqueur.conduit"
    version = property("version") as String

    repositories {
        mavenCentral()
    }
}

subprojects {
    apply(plugin = "com.vanniktech.maven.publish")

    if (name != "conduit-bom") {
        apply(plugin = "java-library")

        // Bytecode and API level of Java 21, whatever JDK runs the build (the CI also builds on 25).
        tasks.withType<JavaCompile>().configureEach {
            options.release = 21
            options.encoding = "UTF-8"
        }

        // A published module documents its whole public API: a Javadoc warning fails the build.
        // The internal packages are not part of the API: the published Javadoc leaves them out.
        tasks.withType<Javadoc>().configureEach {
            options.encoding = "UTF-8"
            (options as StandardJavadocDocletOptions).addBooleanOption("Werror", true)
            exclude("**/internal/**")
        }

        tasks.named<Jar>("jar") {
            manifest {
                attributes(
                    "Automatic-Module-Name" to publishedModules.getValue(project.name).first!!,
                    "Implementation-Version" to project.version.toString(),
                )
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
    val summary = publishedModules.getValue(project.name).second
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
