dependencies {
    api(project(":conduit-core"))

    api("com.rabbitmq:amqp-client:5.28.0")

    testImplementation(project(path = ":conduit-core", configuration = "testArtifacts"))
    testImplementation("org.testcontainers:testcontainers:2.0.2")
    testImplementation("org.testcontainers:testcontainers-junit-jupiter:2.0.2")
    testImplementation("org.testcontainers:testcontainers-rabbitmq:2.0.2")
}
