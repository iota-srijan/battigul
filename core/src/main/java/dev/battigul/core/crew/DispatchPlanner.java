package dev.battigul.core.crew;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.PriorityQueue;
import java.util.Set;

/** Matches waiting outages with free crews, most urgent first. */
public final class DispatchPlanner {

    /** Where free crews come from: Redis GEO in the app, a plain list in the tests. */
    @FunctionalInterface
    public interface CrewFinder {
        List<Crew> freeCrewsNear(Job job);
    }

    public record Assignment(Job job, Crew crew) {
    }

    private final CrewSelector selector;

    public DispatchPlanner(CrewSelector selector) {
        this.selector = selector;
    }

    public List<Assignment> plan(List<Job> waiting, CrewFinder finder, Instant now) {
        PriorityQueue<Job> queue = new PriorityQueue<>(
                Comparator.comparingDouble((Job j) -> j.priority(now)).reversed().thenComparingLong(Job::outageId));
        queue.addAll(waiting);
        Set<String> taken = new HashSet<>();
        List<Assignment> plan = new ArrayList<>();
        while (!queue.isEmpty()) {
            Job job = queue.poll();
            List<Crew> candidates = finder.freeCrewsNear(job).stream().filter(c -> !taken.contains(c.id())).toList();
            selector.choose(job, candidates).ifPresent(crew -> {
                taken.add(crew.id());
                plan.add(new Assignment(job, crew));
            });
        }
        return plan;
    }
}
