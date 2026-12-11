/**
 * The test suite every Conduit transport must pass: extend {@link fr.traqueur.conduit.tck.TransportTck}.
 */
module fr.traqueur.conduit.tck {
    requires transitive fr.traqueur.conduit;
    requires transitive org.junit.jupiter.api;
    requires org.assertj.core;

    exports fr.traqueur.conduit.tck;
    // JUnit runs the tests, Gson builds the test packets.
    opens fr.traqueur.conduit.tck to org.junit.platform.commons, com.google.gson;
}
