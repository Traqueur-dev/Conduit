# Security policy

## Supported versions

Only the latest release receives security fixes.

## Reporting a vulnerability

Please do not report security issues in public issues or pull requests.

Report them privately, either through GitHub's
[private vulnerability reporting](https://github.com/Traqueur-dev/Conduit/security/advisories/new)
(the **Report a vulnerability** button in the **Security** tab), or by email to
traqueur.dev@gmail.com.

Include the affected version, the transport, and a description or proof of concept. You will
get an answer within a week. Once a fix is released, the issue is disclosed in a GitHub
security advisory, crediting you unless you prefer otherwise.

## Scope

Conduit moves messages between instances through a broker. Issues in scope include, for
example: a way to make a receiver run code or instantiate a class it did not register, a bypass
of envelope signature, clock skew or replay checks, or a crafted message that exhausts memory
or crashes the receiver. Vulnerabilities in the brokers themselves, or in Lettuce, the
RabbitMQ client or jnats, should be reported to those projects.

By default envelopes are not signed: anyone who can publish on the broker can send packets.
That is documented behaviour, not a vulnerability; use `signer`/`verifier` or broker
permissions to restrict who can publish.
