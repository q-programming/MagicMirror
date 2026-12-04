package pl.qprogramming.magicmirror.data.bus;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.json.JSONException;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.IOException;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

public class OdtClientTest {
    private ServerSocket server;
    private OdtClient client;
    private final List<String> requests = new CopyOnWriteArrayList<>();
    private volatile int status;
    private volatile String body;
    private volatile String retryAfter;

    @Before
    public void setUp() throws IOException {
        OdtClient.resetRateLimit();
        status = 200;
        body = "{}";
        retryAfter = null;
        server = new ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"));
        Thread thread = new Thread(this::serve);
        thread.setDaemon(true);
        thread.start();
        client = new OdtClient("http://127.0.0.1:" + server.getLocalPort());
    }

    private void serve() {
        while (!server.isClosed()) {
            try (Socket socket = server.accept()) {
                BufferedReader reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                String requestLine = reader.readLine();
                String header;
                while ((header = reader.readLine()) != null && !header.isEmpty()) {
                    // headers are not needed
                }
                requests.add(requestLine.split(" ")[1]);
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                StringBuilder head = new StringBuilder("HTTP/1.1 " + status + " X\r\n");
                if (retryAfter != null) {
                    head.append("Retry-After: ").append(retryAfter).append("\r\n");
                }
                head.append("Content-Length: ").append(bytes.length).append("\r\nConnection: close\r\n\r\n");
                OutputStream out = socket.getOutputStream();
                out.write(head.toString().getBytes(StandardCharsets.UTF_8));
                out.write(bytes);
                out.flush();
            } catch (IOException e) {
                // socket closed by the test
            }
        }
    }

    @After
    public void tearDown() throws IOException {
        server.close();
        OdtClient.resetRateLimit();
    }

    private static BusCity city() {
        return new BusCity(10, "Wrocław", Collections.singletonList("wroclaw"));
    }

    @Test
    public void fetchCitiesGroupsFeedsSkipsNationwideAndLabelsRegionsWithManyOperators() throws Exception {
        body = "{\"results\":["
                + agency(10, "MPK", "Wrocław", "wroclaw")
                + "," + agency(10, "MPK", "Wrocław", "wroclaw2")
                + "," + agency(20, "ZTM", "Rzeszów", "rzeszow1")
                + "," + agency(21, "MPK", "Rzeszów", "rzeszow2")
                + "," + agency(99, "PKP", "Polska", "pkp")
                + "]}";

        List<BusCity> cities = client.fetchCities();

        assertEquals(3, cities.size());
        assertEquals("Wrocław", cities.get(0).getName());
        assertEquals(Arrays.asList("wroclaw", "wroclaw2"), cities.get(0).getFeedIds());
        assertEquals("Rzeszów (ZTM)", cities.get(1).getName());
        assertEquals("Rzeszów (MPK)", cities.get(2).getName());
    }

    private static String agency(int orgId, String name, String region, String feed) {
        return "{\"feed_id\":\"" + feed + "\",\"organization\":{\"id\":" + orgId + ",\"name\":\"" + name
                + "\",\"region\":\"" + region + "\"}}";
    }

    @Test
    public void searchStopsParsesStopsAndEncodesQuery() throws Exception {
        body = "{\"results\":[{\"name\":\"Tunelowa\",\"distance_m\":null,\"stops\":[{\"id\":\"wroclaw:1\"},{\"id\":\"wroclaw:2\"}]}]}";

        List<BusStop> stops = client.searchStops(city(), "Żółw bus");

        assertEquals(1, stops.size());
        assertEquals("Tunelowa", stops.get(0).getName());
        assertEquals(Arrays.asList("wroclaw:1", "wroclaw:2"), stops.get(0).getStopIds());
        assertEquals(-1, stops.get(0).getDistanceMeters());
        String request = requests.get(0);
        assertTrue(request, request.contains("organizations=10"));
        assertTrue(request, request.contains("q=%C5%BB%C3%B3%C5%82w+bus"));
    }

    @Test
    public void searchStopsSkipsPlacesWithoutPlatformsAndNullQueryDoesNotCallApi() throws Exception {
        body = "{\"results\":[{\"name\":\"Empty\",\"stops\":[]},{\"name\":\"Ok\",\"distance_m\":120,\"stops\":[{\"id\":\"a:1\"}]}]}";

        List<BusStop> stops = client.searchStops(city(), "abc");

        assertEquals(1, stops.size());
        assertEquals(120, stops.get(0).getDistanceMeters());
        requests.clear();
        assertTrue(client.searchStops(city(), null).isEmpty());
        assertTrue(requests.isEmpty());
    }

    @Test
    public void nearbyStopsUsesDotAsDecimalSeparatorRegardlessOfLocale() throws Exception {
        java.util.Locale previous = java.util.Locale.getDefault();
        java.util.Locale.setDefault(new java.util.Locale("pl", "PL"));
        try {
            body = "{\"results\":[]}";
            client.nearbyStops(city(), 51.107, 17.038, 1000);
        } finally {
            java.util.Locale.setDefault(previous);
        }
        assertTrue(requests.get(0), requests.get(0).contains("near=51.107000,17.038000"));
    }

    @Test
    public void nearestFeedIdReturnsFeedPrefixOfFirstStop() throws Exception {
        body = "{\"results\":[{\"stops\":[]},{\"stops\":[{\"id\":\"noprefix\"},{\"id\":\"krakow:77\"}]}]}";

        assertEquals("krakow", client.nearestFeedId(50.0, 19.9, 2000));
    }

    @Test
    public void nearestFeedIdIsNullWhenNothingAround() throws Exception {
        body = "{\"results\":[]}";

        assertNull(client.nearestFeedId(50.0, 19.9, 2000));
    }

    @Test
    public void fetchLinesMergesHeadsignsPerPlatformAndSortsNumericallyBeforeLetters() throws Exception {
        body = "{\"lines\":["
                + line("110", "Kromera") + "," + line("N", "Nocny") + "," + line("9", "A") + "," + line("9", "B")
                + "," + line("9", "A") + "]}";

        List<BusLine> lines = client.fetchLines(Collections.singletonList("wroclaw:1"));

        assertEquals(3, lines.size());
        assertEquals("9", lines.get(0).getShortName());
        assertEquals(new java.util.LinkedHashSet<>(Arrays.asList("A", "B")), lines.get(0).getHeadsigns());
        assertEquals("110", lines.get(1).getShortName());
        assertEquals("N", lines.get(2).getShortName());
        assertEquals("wroclaw:1", lines.get(0).getStopId());
    }

    private static String line(String name, String headsign) {
        return "{\"route\":{\"short_name\":\" " + name + " \"},\"headsign\":\"" + headsign + "\"}";
    }

    @Test
    public void fetchLinesQueriesEveryPlatformAndHandlesNullOrEmptyInput() throws Exception {
        body = "{\"lines\":[]}";

        assertTrue(client.fetchLines(Arrays.asList("a:1", "a:2")).isEmpty());
        assertEquals(2, requests.size());
        requests.clear();
        assertTrue(client.fetchLines(null).isEmpty());
        assertTrue(client.fetchLines(new ArrayList<>()).isEmpty());
        assertTrue(requests.isEmpty());
    }

    @Test
    public void fetchDeparturesPrefersEstimatedAndRepeatsIdsAndRoutes() throws Exception {
        body = "{\"departures\":["
                + departure("wroclaw:1", "133", "\"2030-01-01T10:05:00Z\"", "\"2030-01-01T10:00:00Z\"") + ","
                + departure("wroclaw:1", "110", "null", "\"2030-01-01T11:00:00Z\"")
                + "]}";

        List<Departure> result = client.fetchDepartures(
                Arrays.asList("wroclaw:1", "wroclaw:2"), Arrays.asList("wroclaw:133", "wroclaw:110"), 120);

        assertEquals(2, result.size());
        assertEquals(Instant.parse("2030-01-01T10:05:00Z"), result.get(0).getTime());
        assertEquals("133", result.get(0).getLine());
        assertEquals(Instant.parse("2030-01-01T11:00:00Z"), result.get(1).getTime());
        String request = requests.get(0);
        assertTrue(request, request.contains("window=120"));
        assertTrue(request, request.contains("id=wroclaw%3A1&id=wroclaw%3A2"));
        assertTrue(request, request.contains("routes=wroclaw%3A133&routes=wroclaw%3A110"));
    }

    @Test
    public void fetchDeparturesSkipsMalformedEntriesButKeepsTheRest() throws Exception {
        body = "{\"departures\":["
                + departure("wroclaw:1", "133", "null", "\"not-a-date\"") + ","
                + "{\"stop_id\":\"wroclaw:1\"}" + ","
                + departure("wroclaw:1", "148", "null", "\"2030-01-01T11:00:00Z\"")
                + "]}";

        List<Departure> result = client.fetchDepartures(Collections.singletonList("wroclaw:1"), Collections.emptyList(), 60);

        assertEquals(1, result.size());
        assertEquals("148", result.get(0).getLine());
    }

    private static String departure(String stop, String line, String estimated, String scheduled) {
        return "{\"stop_id\":\"" + stop + "\",\"route\":{\"short_name\":\"" + line + "\"},\"headsign\":\"x\",\"estimated\":"
                + estimated + ",\"scheduled\":" + scheduled + "}";
    }

    @Test
    public void serverErrorIsReportedAsOdtExceptionWithoutRetryDelay() {
        status = 500;

        OdtClient.OdtException error = assertThrows(OdtClient.OdtException.class, () -> client.fetchCities());

        assertEquals(0, error.getRetryAfterSeconds());
        assertTrue(error.getMessage().contains("500"));
    }

    @Test
    public void rateLimitUsesRetryAfterAndBlocksFollowingCallsWithoutHittingTheServer() {
        status = 429;
        retryAfter = "30";

        OdtClient.OdtException first = assertThrows(OdtClient.OdtException.class, () -> client.fetchCities());
        int callsAfterFirst = requests.size();
        OdtClient.OdtException second = assertThrows(OdtClient.OdtException.class, () -> client.fetchCities());

        assertEquals(30, first.getRetryAfterSeconds());
        assertTrue(second.getRetryAfterSeconds() > 0 && second.getRetryAfterSeconds() <= 31);
        assertEquals(callsAfterFirst, requests.size());
    }

    @Test
    public void rateLimitWithMissingOrInvalidHeaderFallsBackToDefault() {
        status = 429;
        retryAfter = "soon";

        OdtClient.OdtException error = assertThrows(OdtClient.OdtException.class, () -> client.fetchCities());

        assertEquals(60, error.getRetryAfterSeconds());
    }

    @Test
    public void invalidJsonBodyFailsWithJsonException() {
        body = "<html>not json</html>";

        assertThrows(JSONException.class, () -> client.fetchCities());
    }

    @Test
    public void unreachableServerFailsWithIoException() throws IOException {
        server.close();

        assertThrows(IOException.class, () -> client.fetchCities());
    }

    @Test
    public void compareLinesOrdersNumbersFirstThenLetters() {
        List<String> lines = new ArrayList<>(Arrays.asList("N", "110", "A", "9", "9a"));
        lines.sort(OdtClient::compareLines);

        assertEquals(Arrays.asList("9", "110", "9a", "A", "N").size(), lines.size());
        assertEquals("9", lines.get(0));
        assertEquals("110", lines.get(1));
    }
}
