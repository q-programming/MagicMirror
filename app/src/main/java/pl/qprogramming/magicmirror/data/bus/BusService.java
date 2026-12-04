package pl.qprogramming.magicmirror.data.bus;

import android.content.Context;
import android.location.Location;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.Callable;
import java.util.concurrent.Executor;
import java.util.function.Supplier;

import lombok.val;
import pl.qprogramming.magicmirror.utils.GeoLocation;

/**
 * Entry point for everything bus related that needs the ODT API: cities, stops and lines.
 * <p>
 * Data used by the settings pickers changes rarely, so it is cached in memory for the whole life of the process:
 * every city / stop query / stop's lines is fetched at most once after the application starts.
 * Failed requests are never cached. Callbacks are delivered on the main thread.
 */
public final class BusService {
    private static final String TAG = BusService.class.getSimpleName();
    private static final int NEARBY_RADIUS_METERS = 1000;
    private static final int CITY_DETECTION_RADIUS_METERS = 2000;
    private static final int MIN_QUERY_LENGTH = 3;

    private static final BusService INSTANCE = new BusService();

    public interface Callback<T> {
        void onSuccess(T result);

        void onError(Exception error);
    }

    private final OdtClient client;
    private final Executor executor;
    private final Executor mainExecutor;

    private final Object citiesLock = new Object();
    private volatile List<BusCity> cities;
    private volatile boolean cityDetected;
    private volatile BusCity detectedCity;
    private final Map<String, List<BusStop>> stopsCache = new ConcurrentHashMap<>();
    private final Map<String, List<BusLine>> linesCache = new ConcurrentHashMap<>();

    private BusService() {
        this(new OdtClient(), Executors.newFixedThreadPool(2), mainThreadExecutor());
    }

    BusService(OdtClient client, Executor executor, Executor mainExecutor) {
        this.client = client;
        this.executor = executor;
        this.mainExecutor = mainExecutor;
    }

    private static Executor mainThreadExecutor() {
        val handler = new Handler(Looper.getMainLooper());
        return handler::post;
    }

    /**
     * @return latitude and longitude of the device or null when unknown
     */
    private static double[] locate(Context context) {
        Location location = GeoLocation.getLocation(context);
        return location == null ? null : new double[]{location.getLatitude(), location.getLongitude()};
    }

    public static BusService getInstance() {
        return INSTANCE;
    }

    /**
     * All cities with bus data
     */
    public void getCities(Callback<List<BusCity>> callback) {
        run(this::loadCities, callback);
    }

    /**
     * City the device is currently in, based on the nearest stop. Result is null when it can't be determined.
     */
    public void detectCity(Context context, Callback<BusCity> callback) {
        val appContext = context.getApplicationContext();
        detectCity(() -> locate(appContext), callback);
    }

    void detectCity(Supplier<double[]> location, Callback<BusCity> callback) {
        run(() -> {
            if (cityDetected) {
                return detectedCity;
            }
            val allCities = loadCities();
            val position = location.get();
            BusCity found = null;
            if (position != null) {
                val feedId = client.nearestFeedId(position[0], position[1], CITY_DETECTION_RADIUS_METERS);
                if (feedId != null) {
                    for (val city : allCities) {
                        if (city.getFeedIds().contains(feedId)) {
                            found = city;
                            break;
                        }
                    }
                }
            }
            detectedCity = found;
            cityDetected = true;
            return found;
        }, callback);
    }

    /**
     * Stops closest to the device location, nearest first. Empty when the location is unknown.
     */
    public void nearbyStops(Context context, BusCity city, Callback<List<BusStop>> callback) {
        val appContext = context.getApplicationContext();
        nearbyStops(() -> locate(appContext), city, callback);
    }

    void nearbyStops(Supplier<double[]> location, BusCity city, Callback<List<BusStop>> callback) {
        run(() -> {
            requireCity(city);
            val position = location.get();
            if (position == null) {
                return java.util.Collections.<BusStop>emptyList();
            }
            // ~100 m precision is enough to share the cache between close positions
            val key = String.format(Locale.US, "nearby|%d|%.3f|%.3f", city.getOrgId(), position[0], position[1]);
            val cached = stopsCache.get(key);
            if (cached != null) {
                return cached;
            }
            val stops = client.nearbyStops(city, position[0], position[1], NEARBY_RADIUS_METERS);
            stopsCache.put(key, stops);
            return stops;
        }, callback);
    }

    /**
     * Stops of the city matching the name (at least 3 characters)
     */
    public void searchStops(BusCity city, String query, Callback<List<BusStop>> callback) {
        run(() -> {
            requireCity(city);
            if (query == null || query.trim().length() < MIN_QUERY_LENGTH) {
                return java.util.Collections.<BusStop>emptyList();
            }
            val normalized = query.trim();
            val key = "search|" + city.getOrgId() + "|" + normalized.toLowerCase(Locale.ROOT);
            val cached = stopsCache.get(key);
            if (cached != null) {
                return cached;
            }
            val stops = client.searchStops(city, normalized);
            stopsCache.put(key, stops);
            return stops;
        }, callback);
    }

    /**
     * Lines serving all the given platforms
     */
    public void getLines(List<String> stopIds, Callback<List<BusLine>> callback) {
        run(() -> {
            if (stopIds == null || stopIds.isEmpty()) {
                return java.util.Collections.<BusLine>emptyList();
            }
            val key = String.join(",", stopIds);
            val cached = linesCache.get(key);
            if (cached != null) {
                return cached;
            }
            val lines = client.fetchLines(stopIds);
            linesCache.put(key, lines);
            return lines;
        }, callback);
    }

    private static void requireCity(BusCity city) {
        if (city == null) {
            throw new IllegalArgumentException("City is required");
        }
    }

    private List<BusCity> loadCities() throws Exception {
        synchronized (citiesLock) {
            if (cities == null) {
                cities = client.fetchCities();
            }
            return cities;
        }
    }

    private <T> void run(Callable<T> task, Callback<T> callback) {
        executor.execute(() -> {
            try {
                val result = task.call();
                mainExecutor.execute(() -> callback.onSuccess(result));
            } catch (Exception e) {
                Log.e(TAG, "Bus data request failed", e);
                mainExecutor.execute(() -> callback.onError(e));
            }
        });
    }

    /**
     * @return seconds to wait when the error is caused by ODT rate limiting, otherwise 0
     */
    public static int retryAfterSeconds(Exception error) {
        return error instanceof OdtClient.OdtException ? ((OdtClient.OdtException) error).getRetryAfterSeconds() : 0;
    }
}
