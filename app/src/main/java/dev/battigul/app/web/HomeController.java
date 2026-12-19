package dev.battigul.app.web;

import dev.battigul.app.live.LiveHub;
import dev.battigul.app.report.ReportService;
import dev.battigul.app.status.StatusService;
import dev.battigul.app.status.StatusService.HomeStatus;
import dev.battigul.core.grid.Grid;
import dev.battigul.core.report.ReportDecision;
import dev.battigul.core.report.ReportRequest.Kind;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.time.Instant;
import java.util.List;

/** What a person at home uses. */
@RestController
@RequestMapping("/api")
class HomeController {

    record ReportBody(String homeId, Kind kind) {
    }

    record Notification(long outageId, String kind, Instant sentAt) {
    }

    private final ReportService reports;
    private final StatusService statuses;
    private final LiveHub live;
    private final Grid grid;
    private final JdbcTemplate db;

    HomeController(ReportService reports, StatusService statuses, LiveHub live, Grid grid, JdbcTemplate db) {
        this.reports = reports;
        this.statuses = statuses;
        this.live = live;
        this.grid = grid;
        this.db = db;
    }

    /** X-Client-Id stands in for a logged-in user. Real rate limiting needs an identity the caller cannot invent. */
    @PostMapping("/reports")
    ResponseEntity<ReportDecision> report(@RequestBody ReportBody body, HttpServletRequest request,
                                          @RequestHeader(name = "X-Client-Id", required = false) String clientId) {
        if (body.homeId() == null || body.kind() == null) {
            throw new IllegalArgumentException("homeId and kind are required");
        }
        ReportDecision decision = reports.submit(body.homeId(), body.kind(), clientId != null ? clientId : request.getRemoteAddr());
        HttpStatus status = switch (decision.outcome()) {
            case ACCEPTED -> HttpStatus.ACCEPTED;
            case RATE_LIMITED -> HttpStatus.TOO_MANY_REQUESTS;
            case UNKNOWN_HOME -> HttpStatus.NOT_FOUND;
            case DUPLICATE, DISCONNECTED, PLANNED_WORK -> HttpStatus.OK;
        };
        return ResponseEntity.status(status).body(decision);
    }

    @GetMapping("/homes/{id}/status")
    ResponseEntity<HomeStatus> status(@PathVariable String id) {
        return ResponseEntity.of(statuses.of(id));
    }

    @GetMapping("/homes/{id}/notifications")
    List<Notification> notifications(@PathVariable String id) {
        return db.query("SELECT outage_id, kind, sent_at FROM notification WHERE home_id = ? ORDER BY sent_at DESC LIMIT 20",
                (rs, i) -> new Notification(rs.getLong(1), rs.getString(2), rs.getTimestamp(3).toInstant()), id);
    }

    @GetMapping(path = "/homes/{id}/live", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    ResponseEntity<SseEmitter> liveHome(@PathVariable String id) {
        return ResponseEntity.of(grid.home(id).map(h -> live.watch(grid.transformerOf(h))));
    }

    @GetMapping(path = "/live", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    SseEmitter liveCity() {
        return live.watch(null);
    }
}
