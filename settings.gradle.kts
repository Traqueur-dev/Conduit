rootProject.name = "Conduit"

pluginManagement {
    repositories {
        // The publishing plugin is on Maven Central too: try it first, the plugin portal failed
        // to serve it to the CI more than once.
        mavenCentral()
        gradlePluginPortal()
    }
}

include("conduit-core")
include("conduit-redis")
include("conduit-rabbitmq")
include("conduit-nats")
include("conduit-transport-tck")
include("conduit-bom")
include("jpms-test")
include("guarantees-test")
