-- The grid. feeder_id and substation_id repeat what parent_id already says, so "all homes under S1" needs no recursion.
CREATE TABLE grid_node (
    position      SERIAL,
    id            TEXT PRIMARY KEY,
    kind          TEXT NOT NULL,
    parent_id     TEXT REFERENCES grid_node (id),
    feeder_id     TEXT,
    substation_id TEXT NOT NULL,
    lat           DOUBLE PRECISION NOT NULL,
    lon           DOUBLE PRECISION NOT NULL,
    home_count    INT NOT NULL
);

CREATE TABLE home (
    id             TEXT PRIMARY KEY,
    transformer_id TEXT NOT NULL REFERENCES grid_node (id),
    feeder_id      TEXT NOT NULL,
    substation_id  TEXT NOT NULL,
    metered        BOOLEAN NOT NULL,
    disconnected   BOOLEAN NOT NULL
);
CREATE INDEX home_by_transformer ON home (transformer_id);
CREATE INDEX home_by_feeder ON home (feeder_id);
CREATE INDEX home_by_substation ON home (substation_id);

CREATE SEQUENCE outage_id_seq;
CREATE TABLE outage (
    id               BIGINT PRIMARY KEY,
    node_id          TEXT NOT NULL REFERENCES grid_node (id),
    substation_id    TEXT NOT NULL,
    level            TEXT NOT NULL,
    status           TEXT NOT NULL,
    homes_affected   INT NOT NULL,
    opened_at        TIMESTAMPTZ NOT NULL,
    confirmed_at     TIMESTAMPTZ,
    restored_at      TIMESTAMPTZ,
    closed_at        TIMESTAMPTZ,
    crew_id          TEXT,
    parent_outage_id BIGINT REFERENCES outage (id),
    version          BIGINT NOT NULL
);
-- Two servers can never open two outages for the same node, whatever the application code does.
CREATE UNIQUE INDEX one_open_outage_per_node ON outage (node_id)
    WHERE status IN ('SUSPECTED', 'CONFIRMED', 'CREW_ASSIGNED');
CREATE INDEX open_outages ON outage (substation_id)
    WHERE status IN ('SUSPECTED', 'CONFIRMED', 'CREW_ASSIGNED');
CREATE INDEX restored_outages ON outage (restored_at DESC) WHERE restored_at IS NOT NULL;
CREATE INDEX outage_by_parent ON outage (parent_outage_id) WHERE parent_outage_id IS NOT NULL;

-- What happened to each outage, in order. Rows are only ever added.
CREATE TABLE outage_event (
    id        BIGSERIAL PRIMARY KEY,
    outage_id BIGINT NOT NULL REFERENCES outage (id),
    type      TEXT NOT NULL,
    at        TIMESTAMPTZ NOT NULL,
    crew_id   TEXT
);
CREATE INDEX outage_event_by_outage ON outage_event (outage_id, id);

CREATE TABLE crew (
    id         TEXT PRIMARY KEY,
    zone_id    TEXT NOT NULL REFERENCES grid_node (id),
    lat        DOUBLE PRECISION NOT NULL,
    lon        DOUBLE PRECISION NOT NULL,
    status     TEXT NOT NULL CHECK (status IN ('AVAILABLE', 'BUSY', 'OFF_DUTY')),
    outage_id  BIGINT UNIQUE REFERENCES outage (id),  -- UNIQUE: no outage ever gets two crews
    CHECK ((status = 'BUSY') = (outage_id IS NOT NULL))
);
CREATE INDEX crew_by_zone ON crew (zone_id);

CREATE TABLE citizen_report (
    id             BIGSERIAL PRIMARY KEY,
    home_id        TEXT NOT NULL REFERENCES home (id),
    transformer_id TEXT NOT NULL,
    kind           TEXT NOT NULL,
    at             TIMESTAMPTZ NOT NULL
);
CREATE INDEX report_by_home ON citizen_report (home_id, at DESC);
CREATE INDEX report_by_transformer ON citizen_report (transformer_id, at DESC);

CREATE TABLE planned_work (
    id        BIGSERIAL PRIMARY KEY,
    node_id   TEXT NOT NULL REFERENCES grid_node (id),
    starts_at TIMESTAMPTZ NOT NULL,
    ends_at   TIMESTAMPTZ NOT NULL,
    reason    TEXT NOT NULL
);

-- Latest verdict per feeder, so whoever sees the last feeder go dark can judge the whole substation.
CREATE TABLE feeder_verdict (
    feeder_id     TEXT PRIMARY KEY REFERENCES grid_node (id),
    substation_id TEXT NOT NULL,
    verdict       TEXT NOT NULL
);
CREATE INDEX feeder_verdict_by_substation ON feeder_verdict (substation_id);

-- Fencing tokens. The number only goes up, so a server that lost its job can be told apart from the new owner.
CREATE TABLE fence (
    resource TEXT PRIMARY KEY,
    token    BIGINT NOT NULL,
    holder   TEXT NOT NULL
);

-- Detector checkpoints: the state, and the log position it belongs to, saved in one transaction.
CREATE TABLE feeder_checkpoint (
    feeder_id    TEXT PRIMARY KEY,
    partition_no INT NOT NULL,
    homes        JSONB NOT NULL
);
CREATE INDEX feeder_checkpoint_by_partition ON feeder_checkpoint (partition_no);
CREATE TABLE partition_checkpoint (
    partition_no INT PRIMARY KEY,
    next_offset  BIGINT NOT NULL
);

-- Transactional outbox: messages are saved with the change that caused them and sent to Kafka afterwards.
CREATE TABLE outbox (
    id           BIGSERIAL PRIMARY KEY,
    topic        TEXT NOT NULL,
    partition_no INT,
    key          TEXT NOT NULL,
    payload      BYTEA NOT NULL
);

CREATE TABLE notification (
    outage_id BIGINT NOT NULL REFERENCES outage (id),
    home_id   TEXT NOT NULL,
    kind      TEXT NOT NULL,
    sent_at   TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (outage_id, home_id, kind)  -- handling the same event twice sends nothing twice
);
CREATE INDEX notification_by_home ON notification (home_id, sent_at DESC);

CREATE TABLE reliability_report (
    month         TEXT NOT NULL,
    feeder_id     TEXT NOT NULL REFERENCES grid_node (id),
    outages       INT NOT NULL,
    saifi         NUMERIC(10, 3) NOT NULL,
    saidi_minutes NUMERIC(12, 2) NOT NULL,
    built_at      TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (month, feeder_id)
);
