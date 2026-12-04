package pl.qprogramming.magicmirror.data.bus;

import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.val;
import pl.qprogramming.magicmirror.settings.Property;

/**
 * User bus configuration persisted in shared preferences as JSON: picked city and list of stops, each with its own lines.
 */
@Getter
public class BusConfig {
    private static final String TAG = BusConfig.class.getSimpleName();
    public static final String CITY = "city";
    public static final String ORG_ID = "orgId";
    public static final String NAME = "name";
    public static final String FEED_IDS = "feedIds";
    public static final String STOPS = "stops";
    public static final String STOP_IDS = "stopIds";
    public static final String SELECTIONS = "selections";
    public static final String STOP_ID = "stopId";
    public static final String LINE = "line";

    private BusCity city;
    private final List<StopConfig> stops = new ArrayList<>();

    @Getter
    @AllArgsConstructor
    public static class LineSelection {
        private final String stopId;
        private final String line;
    }

    @Getter
    @AllArgsConstructor
    public static class StopConfig {
        private final String name;
        /**
         * All platforms of the stop, identifies the stop
         */
        private final List<String> stopIds;
        /**
         * Chosen lines, each bound to the platform (direction) it was picked on
         */
        private final List<LineSelection> selections;

        /**
         * Distinct line numbers, for display
         */
        public List<String> getLines() {
            val lines = new ArrayList<String>();
            for (val selection : selections) {
                if (!lines.contains(selection.getLine())) {
                    lines.add(selection.getLine());
                }
            }
            return lines;
        }

        public boolean isSelected(String stopId, String line) {
            for (val selection : selections) {
                if (selection.getStopId().equals(stopId) && selection.getLine().equals(line)) {
                    return true;
                }
            }
            return false;
        }
    }

    public static BusConfig load(SharedPreferences prefs) {
        val config = new BusConfig();
        val json = prefs.getString(Property.BUS_CONFIG, null);
        if (json == null) {
            return config;
        }
        try {
            val root = new JSONObject(json);
            val cityJson = root.optJSONObject(CITY);
            if (cityJson != null) {
                config.city = new BusCity(cityJson.getInt(ORG_ID), cityJson.getString(NAME),
                        toList(cityJson.getJSONArray(FEED_IDS)));
            }
            val stopsJson = root.optJSONArray(STOPS);
            for (int i = 0; stopsJson != null && i < stopsJson.length(); i++) {
                val stop = stopsJson.getJSONObject(i);
                val stopIds = toList(stop.getJSONArray(STOP_IDS));
                val selections = new ArrayList<LineSelection>();
                val selectionsJson = stop.optJSONArray(SELECTIONS);
                for (int j = 0; selectionsJson != null && j < selectionsJson.length(); j++) {
                    val selection = selectionsJson.getJSONObject(j);
                    selections.add(new LineSelection(selection.getString(STOP_ID), selection.getString(LINE)));
                }
                config.stops.add(new StopConfig(stop.getString(NAME), stopIds, selections));
            }
        } catch (JSONException e) {
            Log.e(TAG, "Failed to parse bus configuration, using empty one", e);
            return new BusConfig();
        }
        return config;
    }

    public void save(SharedPreferences prefs) {
        try {
            val root = new JSONObject();
            if (city != null) {
                root.put(CITY, new JSONObject()
                        .put(ORG_ID, city.getOrgId())
                        .put(NAME, city.getName())
                        .put(FEED_IDS, new JSONArray(city.getFeedIds())));
            }
            val stopsJson = new JSONArray();
            for (val stop : stops) {
                val selectionsJson = new JSONArray();
                for (val selection : stop.getSelections()) {
                    selectionsJson.put(new JSONObject()
                            .put(STOP_ID, selection.getStopId())
                            .put(LINE, selection.getLine()));
                }
                stopsJson.put(new JSONObject()
                        .put(NAME, stop.getName())
                        .put(STOP_IDS, new JSONArray(stop.getStopIds()))
                        .put(SELECTIONS, selectionsJson));
            }
            root.put(STOPS, stopsJson);
            prefs.edit().putString(Property.BUS_CONFIG, root.toString()).apply();
        } catch (JSONException e) {
            Log.e(TAG, "Failed to save bus configuration", e);
        }
    }

    /**
     * Sets the city. Stops of another city are meaningless, so they are dropped when the city changes.
     *
     * @return true if stops were removed
     */
    public boolean setCity(BusCity newCity) {
        val changed = city == null || city.getOrgId() != newCity.getOrgId();
        city = newCity;
        if (changed && !stops.isEmpty()) {
            stops.clear();
            return true;
        }
        return false;
    }

    /**
     * Adds the stop, or replaces lines if the same stop (same platforms) is already configured
     */
    public void upsertStop(StopConfig stop) {
        for (int i = 0; i < stops.size(); i++) {
            if (stops.get(i).getStopIds().equals(stop.getStopIds())) {
                stops.set(i, stop);
                return;
            }
        }
        stops.add(stop);
    }

    public void removeStop(StopConfig stop) {
        stops.remove(stop);
    }

    public StopConfig findStop(List<String> stopIds) {
        for (val stop : stops) {
            if (stop.getStopIds().equals(stopIds)) {
                return stop;
            }
        }
        return null;
    }

    private static List<String> toList(JSONArray array) throws JSONException {
        val result = new ArrayList<String>();
        for (int i = 0; i < array.length(); i++) {
            result.add(array.getString(i));
        }
        return result;
    }
}
