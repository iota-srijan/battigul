package dev.battigul.app.config;

import dev.battigul.app.grid.GridStore;
import dev.battigul.core.crew.CrewSelector;
import dev.battigul.core.crew.DispatchPlanner;
import dev.battigul.core.detect.CombinedRule;
import dev.battigul.core.detect.DetectionRule;
import dev.battigul.core.detect.DetectionSettings;
import dev.battigul.core.detect.OutagePlanner;
import dev.battigul.core.grid.Grid;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;
import java.time.Duration;

/** Wires the plain-Java core into Spring. The core itself has no Spring annotations. */
@Configuration
class AppConfig {

    /** Whole milliseconds: PostgreSQL keeps microseconds and Java nanoseconds, so finer times would not compare equal. */
    @Bean
    Clock clock() {
        return Clock.tick(Clock.systemUTC(), Duration.ofMillis(1));
    }

    @Bean
    Grid grid(GridStore store) {
        return store.loadOrCreate();
    }

    @Bean
    DetectionSettings detectionSettings(BattiGulProperties props) {
        return props.detector().settings();
    }

    @Bean
    DetectionRule detectionRule(DetectionSettings settings) {
        return CombinedRule.of(settings);
    }

    @Bean
    OutagePlanner outagePlanner(DetectionSettings settings) {
        return new OutagePlanner(settings);
    }

    @Bean
    DispatchPlanner dispatchPlanner(BattiGulProperties props) {
        return new DispatchPlanner(switch (props.dispatch().strategy()) {
            case NEAREST -> CrewSelector.NEAREST;
            case LEAST_BUSY -> CrewSelector.LEAST_BUSY;
        });
    }
}
