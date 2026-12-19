package dev.battigul.core.signal;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;

/**
 * Small binary format with numbered fields, the same idea as Protocol Buffers.
 * Each field is written as: tag (field number and wire type), then the value.
 *
 * <ul>
 *   <li>Backward compatible: a new reader sees an old message, finds no voltage field, and leaves it null.</li>
 *   <li>Forward compatible: an old reader sees an unknown field number, and the wire type tells it how far to skip.</li>
 * </ul>
 */
public final class SignalCodec {

    private static final int VARINT = 0;
    private static final int BYTES = 2;

    private static final int EVENT_ID = 1;
    private static final int TYPE = 2;
    private static final int TARGET_ID = 3;
    private static final int OCCURRED_AT = 4;
    private static final int RECEIVED_AT = 5;
    private static final int VOLTAGE = 6; // since version 2

    private SignalCodec() {
    }

    public static byte[] encode(Signal s) {
        Writer w = new Writer();
        w.text(EVENT_ID, s.eventId());
        w.number(TYPE, s.type().code());
        w.text(TARGET_ID, s.targetId());
        w.number(OCCURRED_AT, s.occurredAt().toEpochMilli());
        w.number(RECEIVED_AT, s.receivedAt().toEpochMilli());
        if (s.voltage() != null) {
            w.number(VOLTAGE, s.voltage());
        }
        return w.out.toByteArray();
    }

    public static Signal decode(byte[] data) {
        Reader r = new Reader(data);
        String eventId = null;
        String target = null;
        SignalType type = SignalType.UNKNOWN;
        Instant occurred = null;
        Instant received = null;
        Integer voltage = null;
        while (r.hasMore()) {
            long tag = r.varint();
            int wire = (int) (tag & 7);
            switch ((int) (tag >>> 3)) {
                case EVENT_ID -> eventId = r.text();
                case TYPE -> type = SignalType.fromCode(r.varint());
                case TARGET_ID -> target = r.text();
                case OCCURRED_AT -> occurred = Instant.ofEpochMilli(r.varint());
                case RECEIVED_AT -> received = Instant.ofEpochMilli(r.varint());
                case VOLTAGE -> voltage = (int) r.varint();
                default -> r.skip(wire);
            }
        }
        if (eventId == null || target == null || occurred == null || received == null) {
            throw new MalformedSignalException("a required field is missing");
        }
        return new Signal(eventId, type, target, occurred, received, voltage);
    }

    /** The bytes can never be read, however often we retry. */
    public static final class MalformedSignalException extends RuntimeException {
        public MalformedSignalException(String message) {
            super(message);
        }
    }

    /** Package-private so the tests can write messages from "other versions" of the producer. */
    static final class Writer {
        final ByteArrayOutputStream out = new ByteArrayOutputStream(80);

        void number(int field, long value) {
            varint((long) field << 3 | VARINT);
            varint(value);
        }

        void text(int field, String value) {
            byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
            varint((long) field << 3 | BYTES);
            varint(bytes.length);
            out.writeBytes(bytes);
        }

        /** 7 bits per byte; the top bit says "more bytes follow", so small numbers take one byte. */
        private void varint(long v) {
            while ((v & ~0x7FL) != 0) {
                out.write((int) ((v & 0x7F) | 0x80));
                v >>>= 7;
            }
            out.write((int) v);
        }
    }

    private static final class Reader {
        private final byte[] data;
        private int pos;

        Reader(byte[] data) {
            this.data = data;
        }

        boolean hasMore() {
            return pos < data.length;
        }

        long varint() {
            long result = 0;
            for (int shift = 0; shift < 64; shift += 7) {
                if (pos >= data.length) {
                    throw new MalformedSignalException("message ends in the middle of a number");
                }
                byte b = data[pos++];
                result |= (long) (b & 0x7F) << shift;
                if ((b & 0x80) == 0) {
                    return result;
                }
            }
            throw new MalformedSignalException("number is too long");
        }

        String text() {
            int length = length();
            String s = new String(data, pos, length, StandardCharsets.UTF_8);
            pos += length;
            return s;
        }

        void skip(int wire) {
            switch (wire) {
                case VARINT -> varint();
                case BYTES -> {
                    int length = length(); // first: reading it moves pos
                    pos += length;
                }
                default -> throw new MalformedSignalException("unknown wire type " + wire);
            }
        }

        private int length() {
            long length = varint();
            if (length < 0 || length > data.length - pos) {
                throw new MalformedSignalException("field is longer than the message");
            }
            return (int) length;
        }
    }
}
