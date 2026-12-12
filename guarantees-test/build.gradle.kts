// What docs/GUARANTEES.md states, run against real Redis, RabbitMQ and NATS brokers: delivery,
// order, failures, threads, broker restarts and freezes. Not published.
plugins {
    java
}

dependencies {
    testImplementation(project(":conduit-redis"))
    testImplementation(project(":conduit-rabbitmq"))
    testImplementation(project(":conduit-nats"))
    testImplementation("org.junit.jupiter:junit-jupiter:6.0.1")
    testImplementation("org.assertj:assertj-core:3.27.6")
    testImplementation("org.testcontainers:testcontainers:2.0.2")
    testImplementation("org.testcontainers:testcontainers-rabbitmq:2.0.2")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:6.0.1")
}

tasks.withType<JavaCompile>().configureEach {
    options.release = 21
    options.encoding = "UTF-8"
}

tasks.test {
    useJUnitPlatform()
    // -Pguarantees.long=true also runs the slow measurements (a broker frozen for 75 s)
    systemProperty("guarantees.long", providers.gradleProperty("guarantees.long").getOrElse("false"))
    testLogging {
        events("passed", "skipped", "failed", "standardOut")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
