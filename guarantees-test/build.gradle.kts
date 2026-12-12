// The documentation, run against real Redis, RabbitMQ and NATS brokers: what docs/guarantees.md
// states (delivery, order, failures, threads, broker restarts and freezes), docs/tls.md against
// brokers that only accept TLS, the snippets of README.md and of the topic pages of docs/
// (UsageTest), and the 4.0 code of MIGRATING.md. Not published.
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
    // TlsTest: the JVM trusts the test CA, as an application would with -Djavax.net.ssl.trustStore
    systemProperty("javax.net.ssl.trustStore", file("src/test/resources/tls/truststore.p12").absolutePath)
    systemProperty("javax.net.ssl.trustStorePassword", "changeit")
    systemProperty("javax.net.ssl.trustStoreType", "PKCS12")
    testLogging {
        events("passed", "skipped", "failed", "standardOut")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
