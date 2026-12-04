package pl.qprogramming.magicmirror.data.bus;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

public class BusServiceTest {
    private static final BusCity WROCLAW = new BusCity(10, "Wrocław", Collections.singletonList("wroclaw"));
    private static final BusCity KRAKOW = new BusCity(20, "Kraków", Collections.singletonList("krakow"));

    private static class FakeClient extends OdtClient {
        final AtomicInteger citiesCalls = new AtomicInteger();
        final AtomicInteger searchCalls = new AtomicInteger();
        final AtomicInteger nearbyCalls = new AtomicInteger();
        final AtomicInteger linesCalls = new AtomicInteger();
        final AtomicInteger feedCalls = new AtomicInteger();
        IOException failure;
        String feedId = "wroclaw";

        @Override
        List<BusCity> fetchCities() throws IOException {
            citiesCalls.incrementAndGet();
            if (failure != null) {
                throw failure;
            }
            return Arrays.asList(WROCLAW, KRAKOW);
        }

        @Override
        List<BusStop> searchStops(BusCity city, String query) throws IOException {
            searchCalls.incrementAndGet();
            if (failure != null) {
                throw failure;
            }
            return Collections.singletonList(new BusStop(query, Collections.singletonList("a:1"), -1));
        }

        @Override
        List<BusStop> nearbyStops(BusCity city, double lat, double lon, int radius) {
            nearbyCalls.incrementAndGet();
            return Collections.singletonList(new BusStop("near", Collections.singletonList("a:1"), 10));
        }

        @Override
        String nearestFeedId(double lat, double lon, int radius) {
            feedCalls.incrementAndGet();
            return feedId;
        }

        @Override
        List<BusLine> fetchLines(List<String> stopIds) throws IOException {
            linesCalls.incrementAndGet();
            if (failure != null) {
                throw failure;
            }
            return Collections.singletonList(new BusLine(stopIds.get(0), "133", Collections.emptySet()));
        }
    }

    private final FakeClient client = new FakeClient();
    private final BusService service = new BusService(client, Runnable::run, Runnable::run);

    private static class Capture<T> implements BusService.Callback<T> {
        final AtomicReference<T> result = new AtomicReference<>();
        final AtomicReference<Exception> error = new AtomicReference<>();
        final AtomicInteger calls = new AtomicInteger();

        @Override
        public void onSuccess(T value) {
            calls.incrementAndGet();
            result.set(value);
        }

        @Override
        public void onError(Exception e) {
            calls.incrementAndGet();
            error.set(e);
        }
    }

    @Test
    public void citiesAreFetchedOnceAndCached() {
        Capture<List<BusCity>> first = new Capture<>();
        Capture<List<BusCity>> second = new Capture<>();

        service.getCities(first);
        service.getCities(second);

        assertEquals(2, first.result.get().size());
        assertSame(first.result.get(), second.result.get());
        assertEquals(1, client.citiesCalls.get());
    }

    @Test
    public void failedCityRequestIsNotCachedAndRetryAfterIsExposed() {
        client.failure = new OdtClient.OdtException("limit", 42);
        Capture<List<BusCity>> failed = new Capture<>();
        service.getCities(failed);

        assertNotNull(failed.error.get());
        assertEquals(42, BusService.retryAfterSeconds(failed.error.get()));
        assertEquals(0, BusService.retryAfterSeconds(new IOException("x")));

        client.failure = null;
        Capture<List<BusCity>> ok = new Capture<>();
        service.getCities(ok);
        assertEquals(2, ok.result.get().size());
        assertEquals(2, client.citiesCalls.get());
    }

    @Test
    public void detectCityMatchesNearestFeedAndCachesTheAnswer() {
        Capture<BusCity> first = new Capture<>();
        Capture<BusCity> second = new Capture<>();

        service.detectCity(() -> new double[]{51.1, 17.0}, first);
        service.detectCity(() -> new double[]{50.0, 19.9}, second);

        assertSame(WROCLAW, first.result.get());
        assertSame(WROCLAW, second.result.get());
        assertEquals(1, client.feedCalls.get());
    }

    @Test
    public void detectCityIsNullWhenLocationUnknownOrFeedUnknown() {
        Capture<BusCity> noLocation = new Capture<>();
        service.detectCity(() -> null, noLocation);
        assertEquals(1, noLocation.calls.get());
        assertNull(noLocation.result.get());
        assertNull(noLocation.error.get());

        BusService other = new BusService(client, Runnable::run, Runnable::run);
        client.feedId = null;
        Capture<BusCity> noFeed = new Capture<>();
        other.detectCity(() -> new double[]{1, 1}, noFeed);
        assertNull(noFeed.result.get());
        assertNull(noFeed.error.get());

        BusService unknown = new BusService(client, Runnable::run, Runnable::run);
        client.feedId = "gdansk";
        Capture<BusCity> unknownFeed = new Capture<>();
        unknown.detectCity(() -> new double[]{1, 1}, unknownFeed);
        assertNull(unknownFeed.result.get());
        assertNull(unknownFeed.error.get());
    }

    @Test
    public void nearbyStopsReturnEmptyWithoutLocationAndCacheNearbyPositions() {
        Capture<List<BusStop>> none = new Capture<>();
        service.nearbyStops(() -> null, WROCLAW, none);
        assertTrue(none.result.get().isEmpty());
        assertEquals(0, client.nearbyCalls.get());

        Capture<List<BusStop>> a = new Capture<>();
        Capture<List<BusStop>> b = new Capture<>();
        service.nearbyStops(() -> new double[]{51.10711, 17.03811}, WROCLAW, a);
        service.nearbyStops(() -> new double[]{51.10712, 17.03812}, WROCLAW, b);
        assertEquals(1, a.result.get().size());
        assertEquals(1, client.nearbyCalls.get());

        service.nearbyStops(() -> new double[]{51.2, 17.1}, WROCLAW, new Capture<>());
        assertEquals(2, client.nearbyCalls.get());
    }

    @Test
    public void nearbyStopsWithoutCityFailsGracefully() {
        Capture<List<BusStop>> result = new Capture<>();

        service.nearbyStops(() -> new double[]{1, 1}, null, result);

        assertTrue(result.error.get() instanceof IllegalArgumentException);
        assertEquals(1, result.calls.get());
    }

    @Test
    public void searchIsCachedCaseInsensitivelyAndTrimmed() {
        service.searchStops(WROCLAW, " Tunelowa ", new Capture<>());
        Capture<List<BusStop>> again = new Capture<>();
        service.searchStops(WROCLAW, "tunelowa", again);

        assertEquals(1, client.searchCalls.get());
        assertEquals("Tunelowa", again.result.get().get(0).getName());

        service.searchStops(KRAKOW, "tunelowa", new Capture<>());
        assertEquals(2, client.searchCalls.get());
    }

    @Test
    public void searchWithTooShortOrMissingQueryOrCityDoesNotCallApi() {
        Capture<List<BusStop>> shortQuery = new Capture<>();
        Capture<List<BusStop>> nullQuery = new Capture<>();
        Capture<List<BusStop>> noCity = new Capture<>();

        service.searchStops(WROCLAW, "ab", shortQuery);
        service.searchStops(WROCLAW, null, nullQuery);
        service.searchStops(null, "abc", noCity);

        assertTrue(shortQuery.result.get().isEmpty());
        assertTrue(nullQuery.result.get().isEmpty());
        assertTrue(noCity.error.get() instanceof IllegalArgumentException);
        assertEquals(0, client.searchCalls.get());
    }

    @Test
    public void failedSearchIsNotCached() {
        client.failure = new IOException("offline");
        Capture<List<BusStop>> failed = new Capture<>();
        service.searchStops(WROCLAW, "abc", failed);
        assertNotNull(failed.error.get());

        client.failure = null;
        Capture<List<BusStop>> ok = new Capture<>();
        service.searchStops(WROCLAW, "abc", ok);
        assertEquals(1, ok.result.get().size());
        assertEquals(2, client.searchCalls.get());
    }

    @Test
    public void linesAreCachedPerPlatformSetAndEmptyInputReturnsEmpty() {
        Capture<List<BusLine>> first = new Capture<>();
        service.getLines(Arrays.asList("a:1", "a:2"), first);
        service.getLines(Arrays.asList("a:1", "a:2"), new Capture<>());
        assertEquals(1, client.linesCalls.get());
        assertEquals("133", first.result.get().get(0).getShortName());

        service.getLines(Collections.singletonList("a:1"), new Capture<>());
        assertEquals(2, client.linesCalls.get());

        Capture<List<BusLine>> empty = new Capture<>();
        Capture<List<BusLine>> nullIds = new Capture<>();
        service.getLines(new ArrayList<>(), empty);
        service.getLines(null, nullIds);
        assertTrue(empty.result.get().isEmpty());
        assertTrue(nullIds.result.get().isEmpty());
        assertEquals(2, client.linesCalls.get());
    }

    @Test
    public void failedLinesRequestReportsErrorOnce() {
        client.failure = new IOException("offline");
        Capture<List<BusLine>> result = new Capture<>();

        service.getLines(Collections.singletonList("a:1"), result);

        assertNotNull(result.error.get());
        assertNull(result.result.get());
        assertEquals(1, result.calls.get());
    }
}
