package fr.traqueur.conduit.core;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.ToolProvider;
import java.net.URI;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** What the API forbids at compile time: each snippet is given to the Java compiler. */
class CompileTimeSafetyTest {

    private static final String HEADER = """
            import fr.traqueur.conduit.core.*;
            import fr.traqueur.conduit.packet.*;
            import fr.traqueur.conduit.transport.Transport;
            import java.time.Duration;
            class Snippet {
                record Cast() implements BroadcastPacket {}
                record Direct() implements TargetablePacket {}
                record Ask() implements AcknowledgeablePacket<String> {}
                record AskOne() implements TargetableAcknowledgeablePacket<String> {}
            """;

    @ParameterizedTest
    @DisplayName("Every packet is sent by the methods of its kind")
    @ValueSource(strings = {
            "conduit.send(new Cast()); new Cast().send();",
            "conduit.sendTo(new Direct(), \"b\"); new Direct().sendTo(\"b\");",
            "conduit.sendWithAck(new Ask(), timeout); new Ask().sendWithAck(); new Ask().sendWithAck(timeout);",
            "conduit.sendWithAck(new AskOne(), \"b\", timeout); new AskOne().sendWithAck(\"b\");",
            "conduit.registerHandler(Ask.class, (p, reply) -> reply.ok(\"\"));",
            "conduit.registerHandler(AskOne.class, (p, reply) -> reply.ok(\"\"));",
    })
    void acceptedSends(String statements) {
        assertThat(errorsIn(statements)).isEmpty();
    }

    @ParameterizedTest
    @DisplayName("A packet sent by the method of another kind does not compile")
    @ValueSource(strings = {
            "conduit.send(new Direct());",
            "conduit.send(new Ask());",
            "conduit.send(new AskOne());",
            "conduit.sendTo(new Cast(), \"b\");",
            "conduit.sendTo(new Ask(), \"b\");",
            "conduit.sendTo(new AskOne(), \"b\");",
            "conduit.sendWithAck(new Cast(), timeout);",
            "conduit.sendWithAck(new AskOne(), timeout);",
            "conduit.sendWithAck(new Ask(), \"b\", timeout);",
            "new Direct().send();",
            "new Ask().send();",
            "new AskOne().send();",
            "new AskOne().sendTo(\"b\");",
            "new AskOne().sendWithAck();",
            "new AskOne().sendWithAck(timeout);",
    })
    void refusedSends(String statement) {
        assertThat(errorsIn(statement)).hasSize(1);
    }

    @ParameterizedTest
    @DisplayName("A packet is of one kind: mixing two, or implementing the sealed roots, does not compile")
    @ValueSource(strings = {
            "Packet",
            "RequestPacket<String>",
            "BroadcastPacket, TargetablePacket",
            "BroadcastPacket, AcknowledgeablePacket<String>",
            "TargetablePacket, AcknowledgeablePacket<String>",
            "TargetablePacket, TargetableAcknowledgeablePacket<String>",
            "AcknowledgeablePacket<String>, TargetableAcknowledgeablePacket<String>",
    })
    void refusedPackets(String interfaces) {
        assertThat(errorsIn("record Mixed() implements " + interfaces + " {}")).isNotEmpty();
    }

    @ParameterizedTest
    @DisplayName("The builder takes the transport, then its options in any order, and a name or unregistered()")
    @ValueSource(strings = {
            "Conduit.builder().transport(transport).build();",
            "Conduit.builder().transport(transport).instanceId(\"a\").name(\"n\").requireWireNames().build();",
            "Conduit.builder().transport(transport).unregistered().instanceId(\"a\").build();",
            "ConduitOptions<?> any = Conduit.builder().transport(transport).unregistered(); any.build();",
    })
    void acceptedBuilders(String statement) {
        assertThat(errorsIn(statement)).isEmpty();
    }

    @ParameterizedTest
    @DisplayName("A builder without transport, or with both a name and unregistered(), does not compile")
    @ValueSource(strings = {
            "Conduit.builder().build();",
            "Conduit.builder().instanceId(\"a\");",
            "Conduit.builder().transport(transport).name(\"n\").unregistered();",
            "Conduit.builder().transport(transport).unregistered().name(\"n\");",
            "Conduit.builder().transport(transport).name(\"n\").instanceId(\"a\").unregistered();",
    })
    void refusedBuilders(String statement) {
        assertThat(errorsIn(statement)).hasSize(1);
    }

    @Test
    @DisplayName("A switch over the four kinds is exhaustive")
    void exhaustiveSwitch() {
        assertThat(errorsIn("""
                Packet packet = new Cast();
                int kind = switch (packet) {
                    case BroadcastPacket p -> 1;
                    case TargetablePacket p -> 2;
                    case AcknowledgeablePacket<?> p -> 3;
                    case TargetableAcknowledgeablePacket<?> p -> 4;
                };
                """)).isEmpty();
    }

    private static List<String> errorsIn(String statements) {
        String source = HEADER + "void run(Conduit conduit, Transport transport, Duration timeout) {\n" + statements + "\n}\n}\n";
        JavaFileObject file = new SimpleJavaFileObject(URI.create("string:///Snippet.java"), JavaFileObject.Kind.SOURCE) {
            @Override
            public CharSequence getCharContent(boolean ignoreEncodingErrors) {
                return source;
            }
        };
        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        // Stops after the type and flow checks: no class file is written.
        compiler.getTask(null, null, diagnostics,
                List.of("-proc:none", "-XDshould-stop.ifNoError=FLOW", "-classpath", System.getProperty("java.class.path")),
                null, List.of(file)).call();
        return diagnostics.getDiagnostics().stream()
                .filter(d -> d.getKind() == Diagnostic.Kind.ERROR)
                .map(d -> d.getMessage(null))
                .toList();
    }
}
