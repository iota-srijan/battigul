package dev.battigul.app.detect;

import dev.battigul.app.config.BattiGulProperties;
import dev.battigul.app.kafka.ConsumerLoop;
import dev.battigul.app.kafka.EventPublisher;
import dev.battigul.app.kafka.Topics;
import dev.battigul.app.outage.FenceService;
import dev.battigul.app.outage.OutageService;
import dev.battigul.core.detect.DetectionRule;
import dev.battigul.core.grid.Grid;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.function.Supplier;

/** Starts the detector threads of this server. Kafka shares the partitions among all servers. */
@Component
class DetectorRunner {

    private final BattiGulProperties props;
    private final Supplier<ConsumerLoop> start;
    private ConsumerLoop loop;

    DetectorRunner(Grid grid, Topics topics, EventPublisher publisher, FenceService fence, CheckpointStore checkpoints,
                   OutageService outages, DetectionRule rule, BattiGulProperties props, Clock clock, MeterRegistry metrics) {
        this.props = props;
        this.start = () -> new ConsumerLoop(props.kafka(), "detector", Topics.SIGNALS, props.detector().threads(),
                props.detector().sessionTimeout(),
                () -> new SignalDetector(grid, topics, publisher, fence, checkpoints, outages, rule, props, clock, metrics));
    }

    @EventListener(ApplicationReadyEvent.class)
    void start() {
        if (props.detector().enabled()) {
            loop = start.get();
        }
    }

    @PreDestroy
    void stop() {
        if (loop != null) {
            loop.close();
        }
    }
}
