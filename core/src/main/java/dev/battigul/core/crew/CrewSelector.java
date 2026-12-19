package dev.battigul.core.crew;

import dev.battigul.core.grid.Geo;

import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/** Strategy pattern: how to choose among free crews. */
@FunctionalInterface
public interface CrewSelector {

    Optional<Crew> choose(Job job, List<Crew> candidates);

    /** Fastest repair. */
    CrewSelector NEAREST = (job, crews) -> crews.stream()
            .min(Comparator.comparingDouble((Crew c) -> distance(job, c)).thenComparing(Crew::id));

    /** Fair work: the crew with the fewest jobs today, and the nearer one when equal. */
    CrewSelector LEAST_BUSY = (job, crews) -> crews.stream()
            .min(Comparator.comparingInt(Crew::jobsToday).thenComparingDouble(c -> distance(job, c)).thenComparing(Crew::id));

    private static double distance(Job job, Crew crew) {
        return Geo.km(job.lat(), job.lon(), crew.lat(), crew.lon());
    }
}
