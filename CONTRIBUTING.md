# Contributing to Conduit

Thanks for your interest in Conduit. Bug reports, questions, documentation fixes and pull
requests are all welcome.

## Reporting a bug or asking for a feature

Open an issue with the matching template. For a bug, the most useful things are the Conduit
version, the transport and broker version, the Java version, and the smallest code that shows
the problem.

Security issues are the exception: do not open a public issue, follow [SECURITY.md](SECURITY.md).

## Development setup

- Java 21 or newer.
- Docker, for the Redis, RabbitMQ and NATS tests (they start real brokers with Testcontainers).
  The core and in-memory tests need no Docker.

```bash
./gradlew build                  # compile, test every module, run the examples against Docker brokers
./gradlew :conduit-core:test     # core and in-memory tests only, no Docker
./gradlew :conduit-redis:test    # likewise :conduit-rabbitmq:test, :conduit-nats:test
./gradlew javadoc
```

## Branches and pull requests

- Branch from `develop` and name the branch `feature/<topic>` (or `fix/<topic>`).
- Open the pull request against `develop`. `main` only receives release merges.
- A release is a pull request from `develop` to `main` that sets `version` in
  `gradle.properties` and dates its section of `CHANGELOG.md`, then a `vX.Y.Z` tag on `main`.
  The tag runs the release workflow: it checks the tag against `gradle.properties`, builds,
  publishes the signed artifacts to Maven Central and creates the GitHub release from the
  changelog. A tag with a `-` (such as `v4.1.0-rc1`) only uploads the deployment, to be checked
  and released by hand on central.sonatype.com.
- Keep a pull request to one subject, and make sure `./gradlew build javadoc` passes.
- Commit messages follow [Conventional Commits](https://www.conventionalcommits.org/):
  `feat:`, `fix:`, `docs:`, `test:`, `build:`, `refactor:`, with `!` for a breaking change
  (`feat!:`).

## What a change is expected to include

- **Tests.** Behaviour shared by every transport belongs in `TransportTck`
  (`conduit-transport-tck`), which runs on the in-memory, Redis, RabbitMQ and NATS transports.
  Transport-specific behaviour goes in that transport's own tests.
- **Symmetry across transports.** What one transport offers (channel prefix, provided
  client or connection, failing futures, `NoRouteException` on a unicast without recipient,
  nothing published after `close()`), the others offer too.
- **No swallowed errors.** A send failure fails its future; every `catch` logs or propagates.
- **Documentation.** Javadoc on public API, and the README or `docs/` when behaviour visible to
  users changes. Code examples in the documentation must compile and work.
- **Changelog.** An entry in `CHANGELOG.md` for anything users will notice.

## Code of conduct

This project follows the [Contributor Covenant](CODE_OF_CONDUCT.md). By taking part, you agree
to uphold it.

## License

By contributing, you agree that your contributions are licensed under the
[MIT License](LICENSE).
