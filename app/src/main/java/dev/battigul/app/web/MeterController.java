package dev.battigul.app.web;

import dev.battigul.app.kafka.EventPublisher;
import dev.battigul.app.kafka.EventPublisher.Message;
import dev.battigul.core.grid.Grid;
import dev.battigul.core.grid.Home;
import dev.battigul.core.grid.NodeKind;
import dev.battigul.core.signal.Signal;
import dev.battigul.core.signal.SignalType;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/** Where meters deliver their signals, in batches. Straight to Kafka: this path must survive a storm. */
@RestController
@RequestMapping("/api/meters")
class MeterController {

    record MeterSignal(String eventId, String homeId, SignalType type, Instant occurredAt, Integer voltage) {
    }

    record Answer(int accepted, int rejected) {
    }

    private static final Set<SignalType> FROM_METERS = EnumSet.of(SignalType.POWER_LOST, SignalType.HEARTBEAT, SignalType.POWER_RESTORED);
    private static final int MAX_BATCH = 5000;

    private final Grid grid;
    private final EventPublisher publisher;
    private final Clock clock;

    MeterController(Grid grid, EventPublisher publisher, Clock clock) {
        this.grid = grid;
        this.publisher = publisher;
        this.clock = clock;
    }

    /** 202 means: safely in the log, not yet judged. If Kafka refuses, the caller gets an error and must send again. */
    @PostMapping("/signals")
    @ResponseStatus(HttpStatus.ACCEPTED)
    Answer receive(@RequestBody List<MeterSignal> batch) {
        if (batch.size() > MAX_BATCH) {
            throw new IllegalArgumentException("send at most " + MAX_BATCH + " signals at once");
        }
        Instant now = clock.instant();
        List<Message> messages = new ArrayList<>(batch.size());
        for (MeterSignal s : batch) {
            Optional<Home> home = s.homeId() == null ? Optional.empty() : grid.home(s.homeId());
            if (home.isEmpty() || !home.get().metered() || s.type() == null || !FROM_METERS.contains(s.type())
                    || s.eventId() == null || s.occurredAt() == null) {
                continue;
            }
            String feeder = grid.transformerOf(home.get()).ancestor(NodeKind.FEEDER).id();
            messages.add(publisher.signalMessage(feeder, new Signal(s.eventId(), s.type(), s.homeId(), s.occurredAt(), now, s.voltage())));
        }
        publisher.sendAll(messages);
        return new Answer(messages.size(), batch.size() - messages.size());
    }
}
