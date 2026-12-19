package dev.battigul.core.signal;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SignalCodecTest {

    static final Instant T = Instant.ofEpochMilli(1_790_000_000_123L);

    @Test
    void readsBackWhatItWrote() {
        Signal s = new Signal("e1", SignalType.POWER_LOST, "S1-F2-T3-H07", T, T.plusMillis(40), 231);
        assertThat(SignalCodec.decode(SignalCodec.encode(s))).isEqualTo(s);
    }

    @Test
    void newReaderAcceptsAnOldMessageWithoutVoltage() {
        Signal v1 = new Signal("e1", SignalType.HEARTBEAT, "H", T, T, null);
        assertThat(SignalCodec.decode(SignalCodec.encode(v1)).voltage()).isNull();
    }

    @Test
    void oldReaderSkipsFieldsFromTheFuture() {
        SignalCodec.Writer w = new SignalCodec.Writer();
        w.text(9, "a field from version 3");
        w.text(1, "e1");
        w.number(10, 999_999);
        w.number(2, SignalType.HEARTBEAT.code());
        w.text(3, "H");
        w.number(4, T.toEpochMilli());
        w.number(5, T.toEpochMilli());
        assertThat(SignalCodec.decode(w.out.toByteArray())).isEqualTo(new Signal("e1", SignalType.HEARTBEAT, "H", T, T, null));
    }

    @Test
    void aTypeFromTheFutureBecomesUnknown() {
        SignalCodec.Writer w = new SignalCodec.Writer();
        w.text(1, "e1");
        w.number(2, 77);
        w.text(3, "H");
        w.number(4, T.toEpochMilli());
        w.number(5, T.toEpochMilli());
        assertThat(SignalCodec.decode(w.out.toByteArray()).type()).isEqualTo(SignalType.UNKNOWN);
    }

    @Test
    void brokenBytesFailCleanly() {
        byte[] good = SignalCodec.encode(new Signal("e1", SignalType.HEARTBEAT, "H", T, T, null));
        for (int cut = 0; cut < good.length; cut++) {
            byte[] broken = java.util.Arrays.copyOf(good, cut);
            assertThatThrownBy(() -> SignalCodec.decode(broken)).isInstanceOf(SignalCodec.MalformedSignalException.class);
        }
    }

    @Test
    void isMuchSmallerThanJson() {
        Signal s = new Signal("0f8fad5b-d9cb", SignalType.HEARTBEAT, "S1-F2-T3-H07", T, T, 230);
        String json = """
                {"eventId":"0f8fad5b-d9cb","type":"HEARTBEAT","targetId":"S1-F2-T3-H07","occurredAt":"%s","receivedAt":"%s","voltage":230}"""
                .formatted(T, T);
        assertThat(SignalCodec.encode(s).length).isLessThan(json.length() / 2);
    }

    @Test
    void aClockInTheFutureIsNotTrusted() {
        assertThat(new Signal("e", SignalType.HEARTBEAT, "H", T.plusSeconds(3600), T, null).effectiveTime()).isEqualTo(T);
        assertThat(new Signal("e", SignalType.HEARTBEAT, "H", T.minusSeconds(60), T, null).effectiveTime()).isEqualTo(T.minusSeconds(60));
    }
}
