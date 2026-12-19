package dev.battigul.core.signal;

/** The numeric code is what travels on the wire. Never reuse or renumber a code: old messages still carry it. */
public enum SignalType {
    /** Sent by a newer producer than this reader. Safe to skip. */
    UNKNOWN(0),
    /** A meter's last message before it dies. */
    POWER_LOST(1),
    HEARTBEAT(2),
    POWER_RESTORED(3),
    CITIZEN_NO_POWER(4),
    CITIZEN_POWER_BACK(5),
    /** A crew says the node is repaired. The target is a grid node, not a home. */
    CREW_FIXED(6);

    private final int code;

    SignalType(int code) {
        this.code = code;
    }

    public int code() {
        return code;
    }

    public static SignalType fromCode(long code) {
        for (SignalType t : values()) {
            if (t.code == code) {
                return t;
            }
        }
        return UNKNOWN;
    }
}
