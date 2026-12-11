dependencies {
    api("com.google.code.gson:gson:2.13.2")
    api("org.slf4j:slf4j-api:2.0.17")
}

// The shared transport suite (BaseConduitIntegrationTest), for the transport modules' tests.
val testJar = tasks.register<Jar>("testJar") {
    archiveClassifier.set("tests")
    from(sourceSets.test.get().output)
}

configurations {
    create("testArtifacts")
}

artifacts {
    add("testArtifacts", testJar)
}
