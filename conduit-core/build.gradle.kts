dependencies {
    api("com.google.code.gson:gson:2.13.2")
    api("org.slf4j:slf4j-api:2.0.17")
}

// fr.traqueur.conduit.internal is not exported: the published Javadoc leaves it out, and reads its
// compiled classes for the references the public classes make to it.
tasks.named<Javadoc>("javadoc") {
    exclude("fr/traqueur/conduit/internal/**")
    val classes = sourceSets.main.get().output.classesDirs
    inputs.files(classes)
    doFirst {
        (options as StandardJavadocDocletOptions).addStringOption("-patch-module", "fr.traqueur.conduit=${classes.asPath}")
    }
}

// The shared transport suite, run on the in-memory transport.
dependencies {
    testImplementation(project(":conduit-transport-tck"))
}
