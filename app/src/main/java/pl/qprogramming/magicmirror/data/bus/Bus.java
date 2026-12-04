package pl.qprogramming.magicmirror.data.bus;

import android.content.Context;
import android.util.Log;

import androidx.preference.PreferenceManager;

import java.io.Serializable;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.val;
import pl.qprogramming.magicmirror.service.DataUpdater;
import pl.qprogramming.magicmirror.settings.Property;

/**
 * Keeps departures of the picked lines (see {@link BusConfig}) in memory for the next {@link #WINDOW_MINUTES} minutes.
 * {@link #getData()} runs every minute, but only reads that memory and works out the next departures for the current
 * time. ODT is called only when {@link #FETCH_INTERVAL_MILLIS} passed since the last fetch, when the picked stops or lines
 * changed in settings, or when there is nothing yet. One call is made per configured stop. When a call fails, the
 * last departures are still served and the next attempt waits for Retry-After (1 minute by default).
 */
public class Bus extends DataUpdater<Bus.BusData> {
    private static final String TAG = Bus.class.getSimpleName();
    /**
     * How often the screen data is recalculated
     */
    private static final long UPDATE_INTERVAL_MILLIS = TimeUnit.MINUTES.toMillis(1);
    /**
     * How often ODT is called. Shorter than {@link #WINDOW_MINUTES}, so there are always departures to show
     */
    private static final long FETCH_INTERVAL_MILLIS = TimeUnit.MINUTES.toMillis(30);
    private static final int WINDOW_MINUTES = 120;
    /**
     * Departures sooner than this are hidden, there is no time to get to the stop
     */
    static final int MIN_LEAD_MINUTES = 8;
    /**
     * How many upcoming departures of one line (per platform) are shown
     */
    static final int MAX_PER_LINE = 3;
    private static final long DEFAULT_RETRY_MILLIS = TimeUnit.MINUTES.toMillis(1);
    public static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("HH:mm");

    private final Context context;
    private final OdtClient client = new OdtClient();
    /**
     * All departures in the fetched window, per stop
     */
    private List<StopDepartures> cache = new ArrayList<>();
    private String cachedConfig;
    private long nextFetchMillis;

    public Bus(Context context, UpdateListener<BusData> updateListener) {
        super(updateListener, UPDATE_INTERVAL_MILLIS);
        this.context = context.getApplicationContext();
    }

    /**
     * Departures of the picked lines, grouped by stop
     */
    @Getter
    @AllArgsConstructor
    public static class BusData implements Serializable {
        private final List<StopDepartures> stops;
    }

    @Getter
    @AllArgsConstructor
    public static class StopDepartures implements Serializable {
        private final String name;
        /**
         * Every departure of the picked (platform, line) pairs in the fetched window
         */
        private final List<Departure> departures;

        /**
         * Departures which can still be reached (at least {@link #MIN_LEAD_MINUTES} minutes from now), at most
         * {@link #MAX_PER_LINE} per (platform, line). Soonest first.
         */
        public List<Departure> next(Instant now) {
            val earliest = now.plus(MIN_LEAD_MINUTES, ChronoUnit.MINUTES);
            val counts = new HashMap<String, Integer>();
            return departures.stream()
                    .filter(d -> !d.getTime().isBefore(earliest))
                    .sorted(Comparator.comparing(Departure::getTime))
                    .filter(d -> counts.merge(d.getStopId() + "|" + d.getLine(), 1, Integer::sum) <= MAX_PER_LINE)
                    .collect(Collectors.toList());
        }
    }

    /**
     * ODT route id is the feed id (the part of the stop id before ':') and the line name
     */
    static List<String> routeIds(BusConfig.StopConfig stop) {
        val ids = new LinkedHashSet<String>();
        for (val selection : stop.getSelections()) {
            val separator = selection.getStopId().indexOf(':');
            if (separator > 0) {
                ids.add(selection.getStopId().substring(0, separator) + ":" + selection.getLine());
            }
        }
        return new ArrayList<>(ids);
    }

    @Override
    protected BusData getData() {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context);
        val rawConfig = prefs.getString(Property.BUS_CONFIG, "");
        if (rawConfig == null || !rawConfig.equals(cachedConfig)) {
            // other stops / lines picked, old departures are useless and the new ones are needed now
            cachedConfig = rawConfig;
            cache = new ArrayList<>();
            nextFetchMillis = 0;
        }
        if (System.currentTimeMillis() >= nextFetchMillis) {
            fetch(BusConfig.load(prefs));
        }
        val now = Instant.now();
        val stops = new ArrayList<StopDepartures>();
        for (val stop : cache) {
            stops.add(new StopDepartures(stop.getName(), stop.next(now)));
        }
        return new BusData(stops);
    }

    /**
     * Refreshes the in-memory departures. On failure the previous ones are kept and the next attempt is delayed.
     */
    private void fetch(BusConfig config) {
        val fetched = new ArrayList<StopDepartures>();
        try {
            for (val stop : config.getStops()) {
                if (stop.getSelections().isEmpty()) {
                    continue;
                }
                val picked = new ArrayList<Departure>();
                // one call per line, so a frequent line cannot crowd out the others within the API result limit
                for (val routeId : routeIds(stop)) {
                    for (val departure : client.fetchDepartures(stop.getStopIds(), Collections.singletonList(routeId), WINDOW_MINUTES)) {
                        // the route filter matches the line on every platform, keep only the picked platforms
                        if (stop.isSelected(departure.getStopId(), departure.getLine())) {
                            picked.add(departure);
                        }
                    }
                }
                fetched.add(new StopDepartures(stop.getName(), picked));
            }
        } catch (Exception e) {
            Log.e(TAG, "Failed to fetch departures, keeping last known data", e);
            val retryAfter = e instanceof OdtClient.OdtException ? ((OdtClient.OdtException) e).getRetryAfterSeconds() : 0;
            nextFetchMillis = System.currentTimeMillis()
                    + (retryAfter > 0 ? TimeUnit.SECONDS.toMillis(retryAfter) : DEFAULT_RETRY_MILLIS);
            return;
        }
        cache = fetched;
        nextFetchMillis = System.currentTimeMillis() + FETCH_INTERVAL_MILLIS;
    }

    @Override
    protected String getTag() {
        return TAG;
    }
}
