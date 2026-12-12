dependencies {
    api(project(":conduit-core"))
    // The API for the suite, and the engine that runs it, for the user's test runtime.
    api("org.junit.jupiter:junit-jupiter:6.0.1")
    implementation("org.assertj:assertj-core:3.27.6")
}
