package dev.battigul.app.config;

import dev.battigul.core.detect.DetectionSettings;
import dev.battigul.core.grid.CityPlan;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/** @param partitions fixed once the topic exists: changing it would move feeders to other partitions */
@ConfigurationProperties("battigul")
public record BattiGulProperties(String instanceId, String kafka, Redis redis, int partitions, CityPlan city,
                                 int crewsPerZone, Detector detector, Dispatch dispatch, Cache cache, Reports reports) {

    public record Redis(String host, int port) {
    }

    public record Detector(boolean enabled, int threads, Duration sessionTimeout, Duration checkpointEvery,
                           Duration recheckEvery, Duration citizenWindow, Duration silentAfter, Duration settle,
                           Duration suspectExpiry) {

        public DetectionSettings settings() {
            return DetectionSettings.withTimes(citizenWindow, silentAfter, settle, suspectExpiry);
        }
    }

    public record Dispatch(boolean enabled, Duration every, Duration waitBeforeSending, Duration lease,
                           Strategy strategy, double radiusKm, Duration closeAfter) {

        public enum Strategy { NEAREST, LEAST_BUSY }
    }

    public record Cache(Mode mode, Duration fresh, Duration keep) {

        public enum Mode { OFF, NAIVE, PROTECTED }
    }

    public record Reports(Duration window, int perMinute) {
    }
}
