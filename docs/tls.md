# TLS

Conduit opens its connections through each broker's own Java client, so TLS is configured
on that client: Lettuce for Redis, the RabbitMQ Java client and jnats. This page shows how,
for each of the three transports, and what goes wrong when a setting is missing.

Every snippet and error message below is run by
[`TlsTest`](../guarantees-test/src/test/java/fr/traqueur/conduit/guarantees/TlsTest.java),
against `redis:7-alpine`, `rabbitmq:4.4-alpine` and `nats:2.15-alpine` brokers that only accept
TLS. Their certificate is signed by a private CA and issued for `localhost` only.

- [Which case is yours](#which-case-is-yours)
- [Redis](#redis)
- [RabbitMQ](#rabbitmq)
- [NATS](#nats)
- [An SSLContext that trusts your CA](#an-sslcontext-that-trusts-your-ca)
- [The brokers used by the tests](#the-brokers-used-by-the-tests)

## Which case is yours

The client must trust the CA that signed the broker's certificate. There are two ways to
arrange that:

- **The JVM already trusts it.** The CA is public, as with a managed broker, or you added
  your private CA to the JVM's truststore:

  ```
  java -Djavax.net.ssl.trustStore=/path/to/truststore.p12 \
       -Djavax.net.ssl.trustStorePassword=changeit -jar app.jar
  ```

  This setting applies to the whole JVM, and so to every TLS connection the application opens.

- **Only this connection should trust it.** You pass an `SSLContext` built on your CA
  (see [below](#an-sslcontext-that-trusts-your-ca)), or a PEM file for Redis.

In both cases, the client checks the CA and the host name. If the CA is not trusted,
`start()` fails with a `javax.net.ssl.SSLHandshakeException` in its chain of causes:

```
PKIX path building failed: sun.security.provider.certpath.SunCertPathBuilderException: unable to find valid certification path to requested target
```

If the address you connect to is not a name the certificate carries, for example the
IP 127.0.0.1 for a certificate issued for `localhost`, `start()` fails with:

```
No subject alternative names matching IP address 127.0.0.1 found
```

RabbitMQ is the exception: it checks the host name only if you ask it to.
[See below](#rabbitmq).

## Redis

**The JVM trusts the CA.** `ssl()` checks the certificate and the host name:

```java
Transport transport = new RedisTransport(RedisConfig.builder("redis.example.com", 6380)
        .ssl()
        .build());
```

**Only this connection trusts the CA.** Build a Lettuce `RedisClient` on your CA's PEM file
and give it to the transport:

```java
RedisClient client = RedisClient.create(RedisURI.builder()
        .withHost("redis.example.com")
        .withPort(6380)
        .withSsl(true)
        .build());
client.setOptions(ClientOptions.builder()
        .sslOptions(SslOptions.builder().trustManager(new File("ca.crt")).build())
        .build());

Transport transport = new RedisTransport(client);
```

The transport never closes a client it was given: call `client.shutdown()` after
`conduit.shutdown()`.

If the certificate is not trusted, or is issued for another name, `start()` throws a
`RedisConnectionException` (`Unable to connect to ...`), caused by the `SSLHandshakeException`.
Without `ssl()`, connecting to a TLS port also fails with a `RedisConnectionException`.

**`sslWithoutPeerVerification()`** encrypts the connection but checks nothing: neither the
CA nor the host name. The tests connect with it to a broker whose certificate is self-signed,
through an address the certificate does not carry. It does not protect against an attacker who
can intercept the connection. Use it only when you have another reason to trust the other end.

## RabbitMQ

`RabbitMQConfig` has no TLS option: configure a `ConnectionFactory` and give it to the
transport. The client's TLS port is 5671.

```java
ConnectionFactory factory = new ConnectionFactory();
factory.setHost("rabbitmq.example.com");
factory.setPort(5671);
factory.setUsername("conduit");
factory.setPassword("conduit");
factory.useSslProtocol(sslContext);
factory.enableHostnameVerification();

Transport transport = new RabbitMQTransport(factory);
```

Pass `SSLContext.getDefault()` as `sslContext` if the JVM trusts the CA. Otherwise build one on
your CA ([below](#an-sslcontext-that-trusts-your-ca)). If the CA is not trusted, `start()` throws
the `SSLHandshakeException` directly.

Two traps:

- **Without `enableHostnameVerification()`, the host name is not checked.** The tests connect
  to `127.0.0.1` with a certificate issued for `localhost`, and the connection succeeds. Any
  certificate signed by a CA you trust is then accepted, whatever server holds it.
- **`useSslProtocol()` with no argument trusts every certificate.** The tests connect with it
  to a broker whose certificate is self-signed, which the JVM refuses with the same
  `PKIX path building failed`. It encrypts, but does not authenticate the server. Always pass
  an `SSLContext`.

## NATS

`NatsConfig` has no TLS option: build jnats `Options` and give them to the transport. Use
`tls://` in the server URL:

```java
Transport transport = new NatsTransport(new Options.Builder()
        .server("tls://nats.example.com:4222")
        .sslContext(sslContext)
        .build());
```

Without `sslContext(...)`, `tls://` uses the JVM truststore. jnats checks the host name. If
the CA is not trusted, `start()` throws an `IOException`
(`Unable to connect to NATS servers: [tls://...]`), caused by the `SSLHandshakeException`.
When the host name does not match, the jnats message says so:

```
TLS certificate name check failed for 127.0.0.1:4222. The certificate is not issued for 127.0.0.1, which is the host of its url. ...
```

## An SSLContext that trusts your CA

This method builds an `SSLContext` that trusts one CA, read from a PEM file (`ca.crt`,
`-----BEGIN CERTIFICATE-----`). It uses only the JDK:

```java
static SSLContext trusting(Path caPem) throws Exception {
    KeyStore trusted = KeyStore.getInstance(KeyStore.getDefaultType());
    trusted.load(null, null);
    try (InputStream in = Files.newInputStream(caPem)) {
        trusted.setCertificateEntry("ca", CertificateFactory.getInstance("X.509").generateCertificate(in));
    }
    TrustManagerFactory trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
    trust.init(trusted);
    SSLContext context = SSLContext.getInstance("TLS");
    context.init(null, trust.getTrustManagers(), null);
    return context;
}
```

This context trusts **only** that CA, and no longer the JVM's public CAs.

## The brokers used by the tests

The certificate and key are in
[`guarantees-test/src/test/resources/tls`](../guarantees-test/src/test/resources/tls), with the
script that generated them. The brokers do not ask the client for a certificate.

Redis, TLS only:

```
redis-server --port 0 --tls-port 6379 \
    --tls-cert-file /tls/server.crt --tls-key-file /tls/server.key --tls-auth-clients no
```

RabbitMQ, in `/etc/rabbitmq/conf.d/90-tls.conf`:

```
listeners.tcp = none
listeners.ssl.default = 5671
ssl_options.certfile = /tls/server.crt
ssl_options.keyfile = /tls/server.key
ssl_options.verify = verify_none
ssl_options.fail_if_no_peer_cert = false
```

NATS:

```
nats-server --tls --tlscert=/tls/server.crt --tlskey=/tls/server.key
```
