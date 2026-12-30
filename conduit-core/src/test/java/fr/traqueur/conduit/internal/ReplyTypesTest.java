package fr.traqueur.conduit.internal;

import fr.traqueur.conduit.packet.AcknowledgeablePacket;
import fr.traqueur.conduit.packet.BroadcastPacket;
import fr.traqueur.conduit.packet.TargetableAcknowledgeablePacket;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.ParameterizedType;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ReplyTypesTest {

    record Info(String name) {}

    record Plain() implements BroadcastPacket {}

    record Direct() implements AcknowledgeablePacket<Info> {}

    record Targeted() implements TargetableAcknowledgeablePacket<Info> {}

    record Generic() implements AcknowledgeablePacket<List<Info>> {}

    record Wildcard() implements AcknowledgeablePacket<Map<String, ? extends Info>> {}

    record Acknowledged() implements AcknowledgeablePacket<Void> {}

    interface PlayerQuery extends TargetableAcknowledgeablePacket<Info> {}

    record ThroughInterface() implements PlayerQuery {}

    interface Query<R> extends AcknowledgeablePacket<R> {}

    record ThroughGenericInterface() implements Query<Integer> {}

    @SuppressWarnings("rawtypes")
    record Raw() implements AcknowledgeablePacket {}

    interface Open<R> extends AcknowledgeablePacket<R> {}

    @SuppressWarnings("rawtypes")
    record RawOpen() implements Open {}

    record Variable<R>(R value) implements AcknowledgeablePacket<R> {}

    record ListOfVariable<R>(R value) implements AcknowledgeablePacket<List<R>> {}

    @Test
    @DisplayName("The reply type is read from the implements clause, through intermediate interfaces")
    void resolvesDeclaredReplyTypes() {
        assertThat(ReplyTypes.of(Plain.class)).isNull();
        assertThat(ReplyTypes.of(Direct.class)).isEqualTo(Info.class);
        assertThat(ReplyTypes.of(Targeted.class)).isEqualTo(Info.class);
        assertThat(ReplyTypes.of(Acknowledged.class)).isEqualTo(Void.class);
        assertThat(ReplyTypes.of(ThroughInterface.class)).isEqualTo(Info.class);
        assertThat(ReplyTypes.of(ThroughGenericInterface.class)).isEqualTo(Integer.class);
        assertThat(ReplyTypes.of(Generic.class)).isInstanceOfSatisfying(ParameterizedType.class, type -> {
            assertThat(type.getRawType()).isEqualTo(List.class);
            assertThat(type.getActualTypeArguments()).containsExactly(Info.class);
        });
        assertThat(ReplyTypes.of(Wildcard.class).getTypeName())
                .isEqualTo("java.util.Map<java.lang.String, ? extends " + Info.class.getName() + ">");
    }

    @Test
    @DisplayName("A packet without a concrete reply type is refused, with the fix in the message")
    void refusesMissingOrOpenReplyTypes() {
        for (Class<?> type : List.of(Raw.class, RawOpen.class, Variable.class, ListOfVariable.class)) {
            assertThatThrownBy(() -> ReplyTypes.of(type))
                    .as(type.getSimpleName())
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining(type.getName() + " must declare a concrete reply type")
                    .hasMessageContaining("implements AcknowledgeablePacket<PlayerInfo>");
        }
    }
}
