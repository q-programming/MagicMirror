package pl.qprogramming.magicmirror.data.bus;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;

public class BusTest {
    private static final Instant NOW = Instant.parse("2026-12-04T16:50:00Z");

    private static Departure departure(String stopId, String line, String time) {
        return new Departure(stopId, line, "", Instant.parse(time));
    }

    @Test
    public void shouldHideDeparturesTooSoonAndKeepUpToThreePerPlatformAndLine() {
        Bus.StopDepartures stop = new Bus.StopDepartures("Konduktorska", Arrays.asList(
                departure("wroclaw:2", "110", "2026-12-04T16:50:00Z"), // gone
                departure("wroclaw:2", "110", "2026-12-04T16:57:00Z"), // 7 min, too soon
                departure("wroclaw:2", "110", "2026-12-04T16:58:00Z"), // exactly 8 min
                departure("wroclaw:2", "110", "2026-12-04T17:10:00Z"),
                departure("wroclaw:2", "110", "2026-12-04T17:40:00Z"),
                departure("wroclaw:2", "110", "2026-12-04T18:10:00Z"), // fourth, not shown
                departure("wroclaw:2", "N", "2026-12-04T16:59:00Z"),
                departure("wroclaw:1", "110", "2026-12-04T17:00:00Z"))); // same line, other direction

        List<Departure> result = stop.next(NOW);

        assertEquals(5, result.size());
        assertEquals(Instant.parse("2026-12-04T16:58:00Z"), result.get(0).getTime());
        assertEquals("N", result.get(1).getLine());
        assertEquals("wroclaw:1", result.get(2).getStopId());
        assertEquals(Instant.parse("2026-12-04T17:40:00Z"), result.get(4).getTime());
    }

    @Test
    public void shouldMoveToFollowingDepartureAsTimePasses() {
        Bus.StopDepartures stop = new Bus.StopDepartures("Tunelowa", Arrays.asList(
                departure("wroclaw:1879", "133", "2026-12-04T17:00:00Z"),
                departure("wroclaw:1879", "133", "2026-12-04T17:15:00Z")));

        assertEquals(Instant.parse("2026-12-04T17:00:00Z"), stop.next(NOW).get(0).getTime());
        assertEquals(Instant.parse("2026-12-04T17:15:00Z"), stop.next(Instant.parse("2026-12-04T16:56:00Z")).get(0).getTime());
    }

    @Test
    public void shouldBuildRouteIdsFromFeedAndLineWithoutDuplicates() {
        BusConfig.StopConfig stop = new BusConfig.StopConfig("Tunelowa", Arrays.asList("wroclaw:1878", "wroclaw:1879"), Arrays.asList(
                new BusConfig.LineSelection("wroclaw:1878", "133"),
                new BusConfig.LineSelection("wroclaw:1879", "133"),
                new BusConfig.LineSelection("wroclaw:1879", "N")));

        assertEquals(Arrays.asList("wroclaw:133", "wroclaw:N"), Bus.routeIds(stop));
    }
}
