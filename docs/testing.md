# Testing

Testing an application without a broker, and checking a transport of your own. Every snippet of this page runs in [`UsageTest`](../guarantees-test/src/test/java/fr/traqueur/conduit/guarantees/UsageTest.java), in-process.


## Without a broker

An `InMemoryBus` connects instances in-process, with the semantics of the brokers:

```java
InMemoryBus bus = new InMemoryBus();                 // synchronous: delivered before send returns
Conduit a = Conduit.builder().transport(bus.transport()).instanceId("a").unregistered().build();
Conduit b = Conduit.builder().transport(bus.transport()).instanceId("b")
        .handlerExecutor(Runnable::run)              // handlers on the delivering thread too
        .unregistered().build();
// register, start, then:
a.send(new Chat("Steve", "hi"));                     // b's handler has already run here

bus.disconnect(a.transport());  // a's sends fail, a receives nothing
bus.dropNext(2);                // the next two messages are lost
bus.dropAcks(1);                // the next ACK never arrives: the request times out
InMemoryBus.async();            // a bus that delivers on a background thread, in order
```

## A transport of your own

To test a transport of your own, extend `TransportTck` (artifact `conduit-transport-tck`): see
[Writing a transport](custom-transport.md).
