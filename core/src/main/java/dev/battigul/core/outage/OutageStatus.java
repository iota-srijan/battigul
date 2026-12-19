package dev.battigul.core.outage;

/**
 * State pattern. Each state overrides only the actions it allows; every other action fails.
 *
 * <pre>
 *  SUSPECTED --confirm--> CONFIRMED --assignCrew--> CREW_ASSIGNED
 *      |                      |                          |
 *   dismiss                restore                    restore
 *      v                      v                          v
 *  FALSE_ALARM             RESTORED --close--> CLOSED  (from both)
 *
 *  any open state --merge--> MERGED
 * </pre>
 */
public enum OutageStatus {

    SUSPECTED(true) {
        @Override
        OutageStatus confirm() {
            return CONFIRMED;
        }

        @Override
        OutageStatus dismiss() {
            return FALSE_ALARM;
        }

        @Override
        OutageStatus merge() {
            return MERGED;
        }
    },
    CONFIRMED(true) {
        @Override
        OutageStatus assignCrew() {
            return CREW_ASSIGNED;
        }

        @Override
        OutageStatus restore() {
            return RESTORED;
        }

        @Override
        OutageStatus merge() {
            return MERGED;
        }
    },
    CREW_ASSIGNED(true) {
        @Override
        OutageStatus restore() {
            return RESTORED;
        }

        @Override
        OutageStatus merge() {
            return MERGED;
        }
    },
    RESTORED(false) {
        @Override
        OutageStatus close() {
            return CLOSED;
        }
    },
    CLOSED(false),
    MERGED(false),
    FALSE_ALARM(false);

    private final boolean open;

    OutageStatus(boolean open) {
        this.open = open;
    }

    public boolean isOpen() {
        return open;
    }

    OutageStatus confirm() {
        throw new IllegalTransitionException(this, "confirm");
    }

    OutageStatus dismiss() {
        throw new IllegalTransitionException(this, "dismiss");
    }

    OutageStatus assignCrew() {
        throw new IllegalTransitionException(this, "assign a crew to");
    }

    OutageStatus restore() {
        throw new IllegalTransitionException(this, "restore");
    }

    OutageStatus merge() {
        throw new IllegalTransitionException(this, "merge");
    }

    OutageStatus close() {
        throw new IllegalTransitionException(this, "close");
    }
}
