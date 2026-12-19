package dev.battigul.app.detect;

import dev.battigul.app.config.BattiGulProperties;
import dev.battigul.app.kafka.EventPublisher;
import dev.battigul.app.kafka.EventPublisher.Message;
import dev.battigul.app.kafka.RecordHandler;
import dev.battigul.app.kafka.Topics;
import dev.battigul.app.outage.FenceService;
import dev.battigul.app.outage.FenceService.StaleOwnerException;
import dev.battigul.app.outage.OutageService;
import dev.battigul.app.outage.OutageService.Ownership;
import dev.battigul.core.detect.DetectionRule;
import dev.battigul.core.detect.FeederState;
import dev.battigul.core.detect.Verdict;
import dev.battigul.core.grid.Grid;
import dev.battigul.core.grid.GridNode;
import dev.battigul.core.grid.NodeKind;
import dev.battigul.core.signal.Signal;
import dev.battigul.core.signal.SignalCodec;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.common.TopicPartition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Turns signals into outages. Each thread owns some partitions, and keeps the state of their feeders in memory.
 *
 * <p>Taking over a partition: get a new fencing token, load the checkpoint, replay the log from there. Until the
 * replay reaches the end of the log, nothing is judged: an old state would close outages that are still real.
 */
final class SignalDetector implements RecordHandler {

    private static final Logger log = LoggerFactory.getLogger(SignalDetector.class);

    /** One feeder, and when we last looked at it. */
    private static final class Tracked {
        final FeederState state;
        Map<String, Verdict> verdicts = Map.of();
        boolean outageOpen = true; // not known yet, so the first look always asks the database
        boolean unsaved;
        boolean touched = true;
        Instant judgedAt = Instant.MIN;

        Tracked(FeederState state) {
            this.state = state;
        }
    }

    private static final class Owned {
        final int partition;
        final Ownership owner;
        final Map<String, Tracked> feeders = new HashMap<>();
        long nextOffset;
        long savedOffset;
        long replayUntil;
        Instant savedAt;

        Owned(int partition, Ownership owner) {
            this.partition = partition;
            this.owner = owner;
        }

        boolean replaying() {
            return nextOffset < replayUntil;
        }
    }

    private final Grid grid;
    private final Topics topics;
    private final EventPublisher publisher;
    private final FenceService fence;
    private final CheckpointStore checkpoints;
    private final OutageService outages;
    private final DetectionRule rule;
    private final BattiGulProperties props;
    private final Clock clock;
    private final Counter processed;
    private final Counter unreadable;

    private final Map<Integer, Owned> owned = new HashMap<>();
    private final Set<TopicPartition> toLoad = new HashSet<>();
    private Consumer<String, byte[]> consumer;

    SignalDetector(Grid grid, Topics topics, EventPublisher publisher, FenceService fence, CheckpointStore checkpoints,
                   OutageService outages, DetectionRule rule, BattiGulProperties props, Clock clock, MeterRegistry metrics) {
        this.grid = grid;
        this.topics = topics;
        this.publisher = publisher;
        this.fence = fence;
        this.checkpoints = checkpoints;
        this.outages = outages;
        this.rule = rule;
        this.props = props;
        this.clock = clock;
        this.processed = metrics.counter("battigul.signals.processed");
        this.unreadable = metrics.counter("battigul.signals.unreadable");
    }

    @Override
    public void assigned(Collection<TopicPartition> partitions, Consumer<String, byte[]> consumer) {
        this.consumer = consumer;
        toLoad.addAll(partitions);
        consumer.pause(partitions); // no records until the state is loaded
    }

    @Override
    public void removed(Collection<TopicPartition> partitions, boolean stillOwner) {
        for (TopicPartition p : partitions) {
            toLoad.remove(p);
            Owned o = owned.remove(p.partition());
            if (o != null && stillOwner) {
                try {
                    save(o, clock.instant());
                } catch (RuntimeException e) {
                    log.warn("no last checkpoint for partition {}; the next owner replays a bit more: {}", p.partition(), e.toString());
                }
            }
        }
    }

    @Override
    public void handle(ConsumerRecords<String, byte[]> records) {
        List<Message> dead = new ArrayList<>();
        for (TopicPartition p : records.partitions()) {
            Owned o = owned.get(p.partition());
            if (o == null) {
                continue;
            }
            for (ConsumerRecord<String, byte[]> r : records.records(p)) {
                Tracked feeder = o.feeders.get(r.key());
                try {
                    Signal signal = SignalCodec.decode(r.value());
                    if (feeder != null && feeder.state.apply(signal)) {
                        feeder.touched = true;
                        feeder.unsaved = true;
                    }
                } catch (SignalCodec.MalformedSignalException e) {
                    unreadable.increment(); // repeating it would fail forever and block everything behind it
                    dead.add(new Message(Topics.DEAD_SIGNALS, null, r.key(), r.value()));
                }
                o.nextOffset = r.offset() + 1;
            }
        }
        if (!dead.isEmpty()) {
            publisher.sendAll(dead);
        }
        processed.increment(records.count());
    }

    @Override
    public void tick() {
        for (TopicPartition p : List.copyOf(toLoad)) {
            takeOver(p);
            toLoad.remove(p);
        }
        for (Owned o : List.copyOf(owned.values())) {
            if (o.replaying()) {
                continue;
            }
            try {
                Instant now = clock.instant();
                for (Tracked feeder : o.feeders.values()) {
                    judge(o, feeder, now);
                }
                if (!now.isBefore(o.savedAt.plus(props.detector().checkpointEvery()))) {
                    save(o, now);
                }
            } catch (StaleOwnerException e) {
                // Someone else took over. If the partition is really still ours, taking a new token sorts it out.
                log.warn("{}; starting over", e.getMessage());
                owned.remove(o.partition);
                TopicPartition p = new TopicPartition(Topics.SIGNALS, o.partition);
                if (consumer.assignment().contains(p)) {
                    consumer.pause(List.of(p));
                    toLoad.add(p);
                }
            }
        }
    }

    private void takeOver(TopicPartition p) {
        String resource = "signals-" + p.partition();
        Owned o = new Owned(p.partition(), new Ownership(resource, fence.take(resource, props.instanceId())));
        CheckpointStore.Checkpoint saved = checkpoints.load(p.partition());
        Instant now = clock.instant();
        for (GridNode feeder : grid.ofKind(NodeKind.FEEDER)) {
            if (topics.partitionOf(feeder.id()) == p.partition()) {
                FeederState state = new FeederState(feeder, props.detector().settings(), rule);
                state.restore(saved.feeders().getOrDefault(feeder.id(), List.of()), now);
                o.feeders.put(feeder.id(), new Tracked(state));
            }
        }
        o.nextOffset = Math.max(saved.nextOffset(), consumer.beginningOffsets(List.of(p)).get(p));
        o.savedOffset = o.nextOffset;
        o.replayUntil = consumer.endOffsets(List.of(p)).get(p);
        o.savedAt = now;
        consumer.seek(p, o.nextOffset);
        consumer.resume(List.of(p));
        owned.put(p.partition(), o);
        log.info("took over partition {} with token {}, replaying {} signals", p.partition(), o.owner.token(), o.replayUntil - o.nextOffset);
    }

    private void judge(Owned o, Tracked feeder, Instant now) {
        boolean due = feeder.judgedAt == Instant.MIN || !now.isBefore(feeder.judgedAt.plus(props.detector().recheckEvery()));
        if (!feeder.touched && !due) {
            return;
        }
        Map<String, Verdict> verdicts = feeder.state.verdicts(now);
        String feederId = feeder.state.feeder().id();
        boolean changed = !verdicts.equals(feeder.verdicts);
        boolean trouble = isTrouble(verdicts) || isTrouble(feeder.verdicts) || feeder.outageOpen;
        boolean feederChanged = verdicts.get(feederId) != feeder.verdicts.get(feederId);
        // Almost always nothing is wrong, and then the database is not asked at all.
        if (feederChanged || (trouble && (changed || due))) {
            feeder.outageOpen = outages.applyVerdicts(o.owner, feeder.state.feeder(), verdicts);
        }
        feeder.verdicts = verdicts;
        feeder.touched = false;
        feeder.judgedAt = now;
    }

    private static boolean isTrouble(Map<String, Verdict> verdicts) {
        return verdicts.containsValue(Verdict.DARK) || verdicts.containsValue(Verdict.SUSPECT);
    }

    private void save(Owned o, Instant now) {
        if (o.nextOffset > o.savedOffset) {
            List<Tracked> unsaved = o.feeders.values().stream().filter(f -> f.unsaved).toList();
            checkpoints.save(o.owner, o.partition, o.nextOffset, unsaved.stream().map(f -> f.state).toList());
            unsaved.forEach(f -> f.unsaved = false);
            o.savedOffset = o.nextOffset;
        }
        o.savedAt = now;
    }
}
