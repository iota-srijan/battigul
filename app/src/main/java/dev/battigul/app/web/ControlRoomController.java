package dev.battigul.app.web;

import dev.battigul.app.dispatch.CrewService;
import dev.battigul.app.reliability.ReliabilityService;
import dev.battigul.core.grid.Grid;
import dev.battigul.core.grid.GridNode;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;

/** What the electricity company uses. A real one would need a login; this project leaves that out. */
@RestController
@RequestMapping("/api")
class ControlRoomController {

    record NodeView(String id, String kind, String parentId, int homes) {
    }

    record OutageView(long id, String nodeId, String level, String status, int homesAffected, Instant openedAt,
                      Instant restoredAt, String crewId, Long parentOutageId) {
    }

    record EventView(String type, Instant at, String crewId) {
    }

    record PlannedWork(String nodeId, Instant startsAt, Instant endsAt, String reason) {
    }

    private static final RowMapper<OutageView> OUTAGE = (rs, i) -> new OutageView(rs.getLong("id"), rs.getString("node_id"),
            rs.getString("level"), rs.getString("status"), rs.getInt("homes_affected"), rs.getTimestamp("opened_at").toInstant(),
            rs.getTimestamp("restored_at") == null ? null : rs.getTimestamp("restored_at").toInstant(),
            rs.getString("crew_id"), rs.getObject("parent_outage_id", Long.class));

    private final Grid grid;
    private final JdbcTemplate db;
    private final CrewService crews;
    private final ReliabilityService reliability;

    ControlRoomController(Grid grid, JdbcTemplate db, CrewService crews, ReliabilityService reliability) {
        this.grid = grid;
        this.db = db;
        this.crews = crews;
        this.reliability = reliability;
    }

    @GetMapping("/grid")
    List<NodeView> grid() {
        return grid.nodes().stream().map(n -> new NodeView(n.id(), n.kind().name(),
                n.parent() == null ? null : n.parent().id(), n.homeCount())).toList();
    }

    @GetMapping("/outages/open")
    List<OutageView> open() {
        return db.query("SELECT * FROM outage WHERE status IN ('SUSPECTED', 'CONFIRMED', 'CREW_ASSIGNED') ORDER BY id DESC", OUTAGE);
    }

    /** Cursor paging: "older than id X" stays correct while new outages arrive. Page numbers would shift and repeat rows. */
    @GetMapping("/outages")
    List<OutageView> history(@RequestParam(defaultValue = "" + Long.MAX_VALUE) long before, @RequestParam(defaultValue = "20") int limit) {
        return db.query("SELECT * FROM outage WHERE id < ? ORDER BY id DESC LIMIT ?", OUTAGE, before, Math.clamp(limit, 1, 100));
    }

    @GetMapping("/outages/{id}/events")
    List<EventView> events(@PathVariable long id) {
        return db.query("SELECT type, at, crew_id FROM outage_event WHERE outage_id = ? ORDER BY id",
                (rs, i) -> new EventView(rs.getString(1), rs.getTimestamp(2).toInstant(), rs.getString(3)), id);
    }

    @GetMapping("/crews")
    List<CrewService.CrewView> crews() {
        return crews.all();
    }

    @PostMapping("/crews/{id}/complete")
    Map<String, Long> complete(@PathVariable String id) {
        return Map.of("outageId", crews.completeJob(id));
    }

    @PostMapping("/crews/{id}/off-duty")
    ResponseEntity<Map<String, String>> offDuty(@PathVariable String id) {
        CrewService.OffDuty result = crews.goOffDuty(id);
        HttpStatus status = switch (result) {
            case OK -> HttpStatus.OK;
            case UNKNOWN_CREW -> HttpStatus.NOT_FOUND;
            case LAST_IN_ZONE, BUSY -> HttpStatus.CONFLICT;
        };
        return ResponseEntity.status(status).body(Map.of("result", result.name()));
    }

    @PostMapping("/crews/{id}/on-duty")
    void onDuty(@PathVariable String id) {
        crews.goOnDuty(id);
    }

    @PostMapping("/planned-work")
    @ResponseStatus(HttpStatus.CREATED)
    void plan(@RequestBody PlannedWork work) {
        GridNode node = grid.requireNode(work.nodeId());
        if (work.startsAt() == null || work.endsAt() == null || !work.startsAt().isBefore(work.endsAt())) {
            throw new IllegalArgumentException("startsAt must be before endsAt");
        }
        db.update("INSERT INTO planned_work (node_id, starts_at, ends_at, reason) VALUES (?, ?, ?, ?)",
                node.id(), Timestamp.from(work.startsAt()), Timestamp.from(work.endsAt()), work.reason() == null ? "" : work.reason());
    }

    @PostMapping("/reliability/{month}")
    List<ReliabilityService.FeederReport> build(@PathVariable YearMonth month) {
        return reliability.build(month);
    }

    @GetMapping("/reliability/{month}")
    List<ReliabilityService.FeederReport> read(@PathVariable YearMonth month) {
        return reliability.read(month);
    }
}
