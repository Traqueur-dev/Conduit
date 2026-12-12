# Signed envelopes

When instances must not trust each other: every envelope is signed, and checked before its handler runs. Every snippet of this page runs in [`UsageTest`](../guarantees-test/src/test/java/fr/traqueur/conduit/guarantees/UsageTest.java) against a real broker.


```java
Conduit.builder()
    .transport(transport)
    .signer(HmacSigner.sha256("paper-lobby-1", secret))
    .verifier(HmacVerifier.sha256(keysById).and((keyId, envelope) ->
            envelope.channel().equals("admin") && !keyId.equals("proxy")
                    ? EnvelopeVerifier.Verdict.refuse(keyId + " may not send on admin")
                    : EnvelopeVerifier.Verdict.accept()))
    .maxClockSkew(Duration.ofSeconds(30))
    .build();
```

With a verifier, an envelope is refused (no handler, no answer, counted in `refused()`) if it is
unsigned, badly signed, too old or too far in the future, a replay, built for another channel or
target, or refused by the policy. Answers to ACK requests are signed too. The format and the
order of the checks are in [the envelope format](envelope.md).
