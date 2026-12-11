rootProject.name = "Conduit"

pluginManagement {
    repositories {
        gradlePluginPortal()
    }
}

include("conduit-core")
include("conduit-redis")
include("conduit-rabbitmq")
include("conduit-nats")
include("conduit-bom")
include("jpms-test")
