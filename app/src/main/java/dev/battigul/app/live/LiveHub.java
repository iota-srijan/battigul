package dev.battigul.app.live;

import dev.battigul.core.grid.Grid;
import dev.battigul.core.grid.GridNode;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Observer pattern: browsers subscribe, and outage events are pushed to them over one long HTTP response (SSE).
 * Holds only the browsers connected to this server.
 */
@Component
public class LiveHub {

    private static final Object EVERYTHING = new Object();

    private final Grid grid;
    private final Map<SseEmitter, Object> watchers = new ConcurrentHashMap<>();

    LiveHub(Grid grid) {
        this.grid = grid;
    }

    /** @param area the transformer to watch, or null for the whole city */
    public SseEmitter watch(GridNode area) {
        SseEmitter emitter = new SseEmitter(0L);
        emitter.onCompletion(() -> watchers.remove(emitter));
        emitter.onTimeout(() -> watchers.remove(emitter));
        emitter.onError(e -> watchers.remove(emitter));
        watchers.put(emitter, area == null ? EVERYTHING : area);
        send(emitter, SseEmitter.event().comment("connected"));
        return emitter;
    }

    public void publish(String nodeId, String eventJson) {
        watchers.forEach((emitter, area) -> {
            if (area == EVERYTHING || ((GridNode) area).isUnder(nodeId)) {
                send(emitter, SseEmitter.event().name("outage").data(eventJson));
            }
        });
    }

    /** Also how we notice browsers that left without saying goodbye. */
    @Scheduled(fixedRate = 15_000)
    void keepAlive() {
        watchers.keySet().forEach(e -> send(e, SseEmitter.event().comment("still here")));
    }

    private void send(SseEmitter emitter, SseEmitter.SseEventBuilder event) {
        try {
            emitter.send(event);
        } catch (IOException | IllegalStateException e) {
            watchers.remove(emitter);
        }
    }
}
