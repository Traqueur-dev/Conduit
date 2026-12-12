dependencies {
    api(project(":conduit-core"))

    api("io.nats:jnats:2.27.0")

    testImplementation(project(":conduit-transport-tck"))
    testImplementation("org.testcontainers:testcontainers:2.0.2")
    testImplementation("org.testcontainers:testcontainers-junit-jupiter:2.0.2")
}
