package dev.battigul.app.live;

import dev.battigul.app.config.BattiGulProperties;
import dev.battigul.app.kafka.ConsumerLoop;
import dev.battigul.app.kafka.RecordHandler;
import dev.battigul.app.kafka.Topics;
import dev.battigul.app.notify.Notifier;
import dev.battigul.app.status.AreaStatusCache;
import dev.battigul.core.grid.Grid;
import dev.battigul.core.grid.GridNode;
import dev.battigul.core.grid.NodeKind;
import dev.battigul.core.outage.OutageEvent;
import jakarta.annotation.PreDestroy;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Two independent readers of the same outage events. They are separate consumer groups, so each one gets every event
 * and a slow notifier never delays the live map. A third reader could be added without touching the detector.
 */
@Component
class OutageEventReaders {

    private final BattiGulProperties props;
    private final Grid grid;
    private final AreaStatusCache cache;
    private final LiveChannel live;
    private final Notifier notifier;
    private final JsonMapper json;
    private final List<ConsumerLoop> loops = new ArrayList<>();

    OutageEventReaders(BattiGulProperties props, Grid grid, AreaStatusCache cache, LiveChannel live, Notifier notifier, JsonMapper json) {
        this.props = props;
        this.grid = grid;
        this.cache = cache;
        this.live = live;
        this.notifier = notifier;
        this.json = json;
    }

    @EventListener(ApplicationReadyEvent.class)
    void start() {
        loops.add(reader("live-status", records -> records.forEach(r -> {
            OutageEvent event = json.readValue(r.value(), OutageEvent.class);
            for (GridNode transformer : grid.requireNode(event.nodeId()).all(NodeKind.TRANSFORMER)) {
                cache.outageChanged(transformer.id());
            }
            live.publish(event.nodeId(), new String(r.value(), StandardCharsets.UTF_8));
        })));
        loops.add(reader("notifier", records -> records.forEach(r -> notifier.on(json.readValue(r.value(), OutageEvent.class)))));
    }

    private ConsumerLoop reader(String group, RecordHandler handler) {
        return new ConsumerLoop(props.kafka(), group, Topics.OUTAGE_EVENTS, 1, props.detector().sessionTimeout(), () -> handler);
    }

    @PreDestroy
    void stop() {
        loops.forEach(ConsumerLoop::close);
    }
}
