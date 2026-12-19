package dev.battigul.app.dispatch;

import dev.battigul.app.config.BattiGulProperties;
import dev.battigul.app.config.RedisSafely;
import dev.battigul.app.outage.FenceService;
import dev.battigul.app.outage.FenceService.StaleOwnerException;
import dev.battigul.app.outage.OutageRepository;
import dev.battigul.app.outage.OutageService;
import dev.battigul.app.outage.OutageService.Ownership;
import dev.battigul.core.crew.DispatchPlanner;
import dev.battigul.core.crew.Job;
import dev.battigul.core.grid.Grid;
import dev.battigul.core.grid.GridNode;
import dev.battigul.core.grid.NodeKind;
import dev.battigul.core.outage.Outage;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

/** Sends crews to outages, on one server at a time. */
@Component
public class Dispatcher {

    private static final Logger log = LoggerFactory.getLogger(Dispatcher.class);
    private static final Duration REFRESH_EVERY = Duration.ofSeconds(30);

    private final Grid grid;
    private final OutageRepository outages;
    private final OutageService service;
    private final DispatchPlanner planner;
    private final CrewLocator crews;
    private final BattiGulProperties props;
    private final Clock clock;
    private final Leadership leadership;
    private Instant refreshedAt = Instant.MIN;

    Dispatcher(Grid grid, OutageRepository outages, OutageService service, DispatchPlanner planner, CrewLocator crews,
               BattiGulProperties props, Clock clock, RedisSafely redis, FenceService fence) {
        this.grid = grid;
        this.outages = outages;
        this.service = service;
        this.planner = planner;
        this.crews = crews;
        this.props = props;
        this.clock = clock;
        this.leadership = new Leadership("dispatcher", props.instanceId(), props.dispatch().lease(), redis, fence);
    }

    @Scheduled(fixedDelayString = "${battigul.dispatch.every}")
    void run() {
        if (!props.dispatch().enabled()) {
            return;
        }
        try {
            leadership.tryLead().ifPresent(this::round);
        } catch (StaleOwnerException e) {
            log.info("{}; leaving the rest to the new owner", e.getMessage());
            leadership.lost();
        } catch (RuntimeException e) {
            log.warn("this dispatch round failed, the next one tries again: {}", e.toString());
        }
    }

    private void round(Ownership owner) {
        Instant now = clock.instant();
        if (refreshedAt == Instant.MIN || refreshedAt.plus(REFRESH_EVERY).isBefore(now)) {
            crews.refresh();
            refreshedAt = now;
        }
        List<Job> jobs = outages.waitingForCrew(now.minus(props.dispatch().waitBeforeSending())).stream().map(this::job).toList();
        if (!jobs.isEmpty()) {
            for (DispatchPlanner.Assignment a : planner.plan(jobs, crews::freeCrewsNear, now)) {
                if (service.assignCrew(owner, a.job().outageId(), a.job().zoneId(), a.crew().id())) {
                    log.info("crew {} sent to outage {}", a.crew().id(), a.job().outageId());
                }
            }
        }
        for (Outage o : outages.restoredBefore(now.minus(props.dispatch().closeAfter()))) {
            service.close(owner, o.id(), grid.requireNode(o.nodeId()).ancestor(NodeKind.SUBSTATION).id());
        }
    }

    private Job job(Outage o) {
        GridNode node = grid.requireNode(o.nodeId());
        return new Job(o.id(), node.ancestor(NodeKind.SUBSTATION).id(), node.lat(), node.lon(), o.homesAffected(), o.confirmedAt());
    }

    @PreDestroy
    void stop() {
        leadership.release(); // the next server need not wait for the lock to expire
    }
}
