package dev.battigul.app.status;

import dev.battigul.app.report.ReportMemory;
import dev.battigul.core.grid.Grid;
import dev.battigul.core.grid.Home;
import dev.battigul.core.grid.NodeKind;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;

/** Answers "is it only my house?" */
@Service
public class StatusService {

    public record HomeStatus(String homeId, String answer, AreaStatus area, int neighboursReporting, Instant yourReportAt) {
    }

    private final Grid grid;
    private final AreaStatusCache areas;
    private final ReportMemory reports;
    private final Clock clock;

    StatusService(Grid grid, AreaStatusCache areas, ReportMemory reports, Clock clock) {
        this.grid = grid;
        this.areas = areas;
        this.reports = reports;
        this.clock = clock;
    }

    public Optional<HomeStatus> of(String homeId) {
        return grid.home(homeId).map(this::of);
    }

    private HomeStatus of(Home home) {
        Instant now = clock.instant();
        AreaStatus area = areas.get(home.transformerId());
        Instant own = reports.ownReport(home.id(), now).orElse(null);
        int dark = reports.neighboursDark(home.transformerId(), now);
        int neighbours = Math.max(0, own == null ? dark : dark - 1);
        return new HomeStatus(home.id(), answer(home, area, own, neighbours), area, neighbours, own);
    }

    private static String answer(Home home, AreaStatus area, Instant own, int neighbours) {
        return switch (area.state()) {
            case OUTAGE -> "It is not only your house. %s is down and %d homes are affected. %s%s".formatted(
                    name(area), area.homesAffected(),
                    area.crewId() == null ? "A crew has not been sent yet." : "Crew " + area.crewId() + " is on the job.",
                    area.usualMinutes() == null ? "" : " Usually fixed within %d minutes, nearly always within %d."
                            .formatted(area.usualMinutes(), area.slowMinutes()));
            case CHECKING -> "Something looks wrong near you. We are checking %s.".formatted(name(area));
            case OK -> {
                if (home.disconnected()) {
                    yield "This connection is switched off because of an unpaid bill.";
                }
                if (own != null && neighbours == 0) {
                    yield "It looks like only your house. Check your main switch first.";
                }
                if (neighbours > 0) {
                    yield neighbours + (neighbours == 1 ? " neighbour" : " neighbours") + " also reported no power. We are watching.";
                }
                yield "No known power cut in your area.";
            }
        };
    }

    private static String name(AreaStatus area) {
        return (area.level() == NodeKind.TRANSFORMER ? "Your transformer " : area.level() == NodeKind.FEEDER ? "Feeder " : "Substation ")
                + area.nodeId();
    }
}
