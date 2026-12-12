// A modular application that uses the published modules the way a user's application does: its own
// module-info, its packets opened to Gson, run on the module path. Not published.
plugins {
    application
}

dependencies {
    implementation(project(":conduit-redis"))
    implementation(project(":conduit-rabbitmq"))
    implementation(project(":conduit-nats"))
    runtimeOnly("org.slf4j:slf4j-simple:2.0.17")

    testImplementation("org.junit.jupiter:junit-jupiter:6.0.1")
    testImplementation("org.assertj:assertj-core:3.27.6")
    testImplementation("org.testcontainers:testcontainers:2.0.2")
    testImplementation("org.testcontainers:testcontainers-junit-jupiter:2.0.2")
    testImplementation("org.testcontainers:testcontainers-rabbitmq:2.0.2")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:6.0.1")
}

application {
    mainModule = "fr.traqueur.conduit.jpms"
    mainClass = "fr.traqueur.conduit.jpms.app.Main"
}

tasks.withType<JavaCompile>().configureEach {
    options.release = 21
    options.encoding = "UTF-8"
}

tasks.javadoc {
    enabled = false
}

// The test starts the brokers and runs the application on the module path, in its own JVM.
tasks.test {
    useJUnitPlatform()
    val modulePath = sourceSets.main.get().runtimeClasspath
    inputs.files(modulePath)
    jvmArgumentProviders.add(CommandLineArgumentProvider {
        listOf("-Djpms.modulePath=" + modulePath.filter { it.exists() }.asPath)
    })
}
