package dev.battigul.app.outage;

import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/** Keeps moving messages from the outbox to Kafka. Every server runs one; a database lock lets one work at a time. */
@Component
class OutboxRelay {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);

    private final Outbox outbox;
    private volatile boolean running = true;
    private Thread thread;

    OutboxRelay(Outbox outbox) {
        this.outbox = outbox;
    }

    @EventListener(ApplicationReadyEvent.class)
    void start() {
        thread = Thread.ofPlatform().name("outbox-relay").start(() -> {
            while (running) {
                try {
                    if (outbox.relay() == 0) {
                        Thread.sleep(50);
                    }
                } catch (InterruptedException e) {
                    return;
                } catch (RuntimeException e) {
                    log.warn("outbox relay will try again: {}", e.toString());
                    sleepQuietly();
                }
            }
        });
    }

    private void sleepQuietly() {
        try {
            Thread.sleep(1000);
        } catch (InterruptedException e) {
            running = false;
        }
    }

    @PreDestroy
    void stop() throws InterruptedException {
        running = false;
        if (thread != null) {
            thread.join(3000);
        }
    }
}
