plugins {
    `java-platform`
    `maven-publish`
}

// Aligns the versions of Conduit's own modules only: the versions of Lettuce, the RabbitMQ
// client, jnats and Gson stay the application's choice (each module declares the one it needs).
dependencies {
    constraints {
        api(project(":conduit-core"))
        api(project(":conduit-redis"))
        api(project(":conduit-rabbitmq"))
        api(project(":conduit-nats"))
    }
}

publishing {
    publications {
        create<MavenPublication>("maven") {
            from(components["javaPlatform"])
        }
    }
}
