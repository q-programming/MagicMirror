package pl.qprogramming.magicmirror.data.bus;

import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

import lombok.Getter;
import lombok.val;

/**
 * Thin client for the open ODT planner API (<a href="https://odt.org.pl/pl/developers">...</a>).
 * Honours HTTP 429 / Retry-After: once the limit is hit, all calls fail fast until the pause is over.
 */
class OdtClient {
    private static final String TAG = OdtClient.class.getSimpleName();
    private static final String BASE_URL = "https://api.odt.org.pl/api/planner/v1";
    private static final int CONNECT_TIMEOUT_MILLIS = 10_000;
    private static final int READ_TIMEOUT_MILLIS = 15_000;
    private static final int DEFAULT_RETRY_AFTER_SECONDS = 60;
    private static final int PAGE_SIZE = 200;
    private static final int MAX_DEPARTURES = 50;
    /**
     * Railway aggregate organization, not a city
     */
    private static final String NATIONWIDE_REGION = "Polska";

    private static volatile long blockedUntilMillis;

    private final String baseUrl;

    OdtClient() {
        this(BASE_URL);
    }

    OdtClient(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    static void resetRateLimit() {
        blockedUntilMillis = 0;
    }

    static class OdtException extends IOException {
        @Getter
        private final int retryAfterSeconds;

        OdtException(String message, int retryAfterSeconds) {
            super(message);
            this.retryAfterSeconds = retryAfterSeconds;
        }
    }

    List<BusCity> fetchCities() throws IOException, JSONException {
        val results = getJson("/agencies/?page_size=" + PAGE_SIZE).getJSONArray("results");
        val names = new LinkedHashMap<Integer, String>();
        val regions = new LinkedHashMap<Integer, String>();
        val feeds = new LinkedHashMap<Integer, LinkedHashSet<String>>();
        for (int i = 0; i < results.length(); i++) {
            val agency = results.getJSONObject(i);
            val org = agency.getJSONObject("organization");
            if (NATIONWIDE_REGION.equals(org.optString("region"))) {
                continue;
            }
            val id = org.getInt("id");
            names.put(id, org.optString("name"));
            regions.put(id, org.optString("region"));
            feeds.computeIfAbsent(id, k -> new LinkedHashSet<>()).add(agency.getString("feed_id"));
        }
        val regionCount = new TreeMap<String, Integer>();
        for (val region : regions.values()) {
            regionCount.merge(region, 1, Integer::sum);
        }
        val cities = new ArrayList<BusCity>();
        for (val id : names.keySet()) {
            val region = regions.get(id);
            // several operators in one region (e.g. Rzeszów) need to be told apart
            val label = regionCount.get(region) > 1 ? region + " (" + names.get(id) + ")" : region;
            cities.add(new BusCity(id, label, new ArrayList<>(feeds.get(id))));
        }
        return cities;
    }

    List<BusStop> searchStops(BusCity city, String query) throws IOException, JSONException {
        if (query == null) {
            return new ArrayList<>();
        }
        val path = "/stops/search/?organizations=" + city.getOrgId() + "&page_size=" + PAGE_SIZE + "&q=" + encode(query);
        return parseStops(getJson(path).getJSONArray("results"));
    }

    List<BusStop> nearbyStops(BusCity city, double lat, double lon, int radiusMeters) throws IOException, JSONException {
        val path = String.format(Locale.US, "/stops/nearby/?organizations=%d&near=%f,%f&radius=%d&page_size=%d",
                city.getOrgId(), lat, lon, radiusMeters, PAGE_SIZE);
        return parseStops(getJson(path).getJSONArray("results"));
    }

    /**
     * @return feed id of the nearest stop around the point (any organization) or null when nothing is around
     */
    String nearestFeedId(double lat, double lon, int radiusMeters) throws IOException, JSONException {
        val path = String.format(Locale.US, "/stops/nearby/?near=%f,%f&radius=%d&page_size=20", lat, lon, radiusMeters);
        val places = getJson(path).getJSONArray("results");
        for (int i = 0; i < places.length(); i++) {
            val stops = places.getJSONObject(i).getJSONArray("stops");
            for (int j = 0; j < stops.length(); j++) {
                val id = stops.getJSONObject(j).getString("id");
                val separator = id.indexOf(':');
                if (separator > 0) {
                    return id.substring(0, separator);
                }
            }
        }
        return null;
    }

    /**
     * Lines on the platforms of a stop today, one entry per platform and line (each platform is one direction)
     */
    List<BusLine> fetchLines(List<String> stopIds) throws IOException, JSONException {
        if (stopIds == null) {
            return new ArrayList<>();
        }
        val result = new ArrayList<BusLine>();
        // one call per platform, the endpoint describes a single stop
        for (val stopId : stopIds) {
            val lines = new TreeMap<String, LinkedHashSet<String>>(OdtClient::compareLines);
            val array = getJson("/stop/timetable/?id=" + encode(stopId)).getJSONArray("lines");
            for (int i = 0; i < array.length(); i++) {
                val line = array.getJSONObject(i);
                val name = line.getJSONObject("route").getString("short_name").trim();
                val headsigns = lines.computeIfAbsent(name, k -> new LinkedHashSet<>());
                val headsign = line.optString("headsign", "").trim();
                if (!headsign.isEmpty()) {
                    headsigns.add(headsign);
                }
            }
            for (Map.Entry<String, LinkedHashSet<String>> entry : lines.entrySet()) {
                result.add(new BusLine(stopId, entry.getKey(), entry.getValue()));
            }
        }
        result.sort((a, b) -> compareLines(a.getShortName(), b.getShortName()));
        return result;
    }

    /**
     * Upcoming departures from the given platforms within the window (minutes), limited to the given route ids (feed:line), in one call
     */
    List<Departure> fetchDepartures(List<String> stopIds, List<String> routeIds, int windowMinutes) throws IOException, JSONException {
        val path = new StringBuilder("/stop/departures/?limit=").append(MAX_DEPARTURES)
                .append("&window=").append(windowMinutes);
        for (val stopId : stopIds) {
            path.append("&id=").append(encode(stopId));
        }
        // routes has to be repeated, a comma separated value is rejected
        for (val routeId : routeIds) {
            path.append("&routes=").append(encode(routeId));
        }
        val array = getJson(path.toString()).getJSONArray("departures");
        val result = new ArrayList<Departure>();
        for (int i = 0; i < array.length(); i++) {
            try {
                val item = array.getJSONObject(i);
                val time = item.isNull("estimated") ? item.getString("scheduled") : item.getString("estimated");
                result.add(new Departure(
                        item.getString("stop_id"),
                        item.getJSONObject("route").getString("short_name").trim(),
                        item.optString("headsign", "").trim(),
                        Instant.parse(time)));
            } catch (JSONException | java.time.format.DateTimeParseException e) {
                // one malformed departure must not hide all the others
                Log.w(TAG, "Skipping malformed departure: " + e.getMessage());
            }
        }
        return result;
    }

    /**
     * Numbered lines first (by number), then lettered ones alphabetically
     */
    static int compareLines(String a, String b) {
        val aNumber = parseNumber(a);
        val bNumber = parseNumber(b);
        if (aNumber != null && bNumber != null) {
            return aNumber.equals(bNumber) ? a.compareTo(b) : aNumber.compareTo(bNumber);
        }
        if (aNumber != null) {
            return -1;
        }
        if (bNumber != null) {
            return 1;
        }
        return a.compareToIgnoreCase(b);
    }

    private static Integer parseNumber(String value) {
        try {
            return Integer.valueOf(value);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static List<BusStop> parseStops(JSONArray places) throws JSONException {
        val result = new ArrayList<BusStop>();
        for (int i = 0; i < places.length(); i++) {
            val place = places.getJSONObject(i);
            val stops = place.getJSONArray("stops");
            val ids = new ArrayList<String>();
            for (int j = 0; j < stops.length(); j++) {
                ids.add(stops.getJSONObject(j).getString("id"));
            }
            if (ids.isEmpty()) {
                continue;
            }
            val distance = place.isNull("distance_m") ? -1 : place.getInt("distance_m");
            result.add(new BusStop(place.getString("name"), ids, distance));
        }
        return result;
    }

    private static String encode(String value) {
        try {
            return URLEncoder.encode(value, StandardCharsets.UTF_8.name());
        } catch (java.io.UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }

    private JSONObject getJson(String path) throws IOException, JSONException {
        val remainingMillis = blockedUntilMillis - System.currentTimeMillis();
        if (remainingMillis > 0) {
            throw new OdtException("ODT rate limit active", (int) (remainingMillis / 1000) + 1);
        }
        val url = baseUrl + path;
        Log.d(TAG, "Requesting URL: " + url);
        val connection = (HttpURLConnection) new URL(url).openConnection();
        try {
            connection.setConnectTimeout(CONNECT_TIMEOUT_MILLIS);
            connection.setReadTimeout(READ_TIMEOUT_MILLIS);
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty("User-Agent", "MagicMirror-Android (github.com/q-programming/MagicMirror)");
            val code = connection.getResponseCode();
            if (code == 429) {
                val retryAfter = parseRetryAfter(connection.getHeaderField("Retry-After"));
                blockedUntilMillis = System.currentTimeMillis() + retryAfter * 1000L;
                Log.w(TAG, "ODT rate limit hit, pausing for " + retryAfter + "s");
                throw new OdtException("ODT rate limit hit", retryAfter);
            }
            if (code < 200 || code >= 300) {
                throw new OdtException("ODT request failed with HTTP " + code + ": " + url, 0);
            }
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(connection.getInputStream(), StandardCharsets.UTF_8))) {
                val body = new StringBuilder();
                String line;
                while ((line = reader.readLine()) != null) {
                    body.append(line);
                }
                return new JSONObject(body.toString());
            }
        } finally {
            connection.disconnect();
        }
    }

    private static int parseRetryAfter(String header) {
        try {
            return Math.max(1, Integer.parseInt(header.trim()));
        } catch (RuntimeException e) {
            return DEFAULT_RETRY_AFTER_SECONDS;
        }
    }
}
