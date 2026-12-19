package dev.battigul.core.crew;

/** @param jobsToday how many outages this crew was already sent to today */
public record Crew(String id, String zoneId, double lat, double lon, int jobsToday) {
}
