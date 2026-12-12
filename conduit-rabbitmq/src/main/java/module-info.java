/**
 * The RabbitMQ transport for Conduit, on the AMQP client.
 *
 * <p>Its public API takes the client's own types, so the client's module is required transitively,
 * although it is an automatic module.
 */
@SuppressWarnings("requires-transitive-automatic")
module fr.traqueur.conduit.rabbitmq {
    requires transitive fr.traqueur.conduit;
    requires transitive com.rabbitmq.client;
    requires org.slf4j;

    exports fr.traqueur.conduit.rabbitmq;
}
