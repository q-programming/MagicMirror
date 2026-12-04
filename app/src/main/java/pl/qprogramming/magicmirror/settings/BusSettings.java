package pl.qprogramming.magicmirror.settings;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import androidx.appcompat.app.AlertDialog;
import androidx.preference.Preference;
import androidx.preference.PreferenceCategory;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.PreferenceManager;
import lombok.val;
import pl.qprogramming.magicmirror.R;
import pl.qprogramming.magicmirror.data.bus.BusCity;
import pl.qprogramming.magicmirror.data.bus.BusConfig;
import pl.qprogramming.magicmirror.data.bus.BusLine;
import pl.qprogramming.magicmirror.data.bus.BusService;
import pl.qprogramming.magicmirror.data.bus.BusStop;

/**
 * Bus part of the settings: city, stops and lines pickers. All data comes from {@link BusService}
 * (cached in memory), the result is persisted as {@link BusConfig}.
 */
class BusSettings {
    private static final String CITY_KEY = "app.bus.city";
    private static final String ADD_STOP_KEY = "app.bus.stop.add";
    private static final String STOPS_CATEGORY_KEY = "bus_category";
    private static final int MIN_QUERY_LENGTH = 3;
    private static final long SEARCH_DEBOUNCE_MILLIS = 500;

    private final PreferenceFragmentCompat fragment;
    private final BusService service = BusService.getInstance();
    private final SharedPreferences prefs;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private BusConfig config;
    private Preference cityPreference;
    private Preference addStopPreference;
    private PreferenceCategory stopsCategory;

    BusSettings(PreferenceFragmentCompat fragment) {
        this.fragment = fragment;
        this.prefs = PreferenceManager.getDefaultSharedPreferences(fragment.requireContext());
    }

    void init() {
        config = BusConfig.load(prefs);
        cityPreference = fragment.findPreference(CITY_KEY);
        addStopPreference = fragment.findPreference(ADD_STOP_KEY);
        stopsCategory = fragment.findPreference(STOPS_CATEGORY_KEY);
        if (cityPreference == null || addStopPreference == null || stopsCategory == null) {
            return;
        }
        cityPreference.setOnPreferenceClickListener(p -> {
            pickCity();
            return true;
        });
        addStopPreference.setOnPreferenceClickListener(p -> {
            pickStop();
            return true;
        });
        refresh();
    }

    private Context context() {
        return fragment.requireContext();
    }

    private void refresh() {
        val city = config.getCity();
        cityPreference.setSummary(city != null ? city.getName() : context().getString(R.string.settings_bus_city_summary));
        addStopPreference.setEnabled(city != null);
        addStopPreference.setSummary(city != null ? R.string.settings_bus_stop_add_summary : R.string.settings_bus_stop_add_no_city);
        stopsCategory.removeAll();
        stopsCategory.addPreference(cityPreference);
        for (val stop : config.getStops()) {
            val preference = new Preference(context());
            preference.setPersistent(false);
            preference.setTitle(stop.getName());
            preference.setSummary(context().getString(R.string.settings_bus_lines_summary, String.join(", ", stop.getLines())));
            preference.setOnPreferenceClickListener(p -> {
                showStopActions(stop);
                return true;
            });
            stopsCategory.addPreference(preference);
        }
        stopsCategory.addPreference(addStopPreference);
    }

    private void pickCity() {
        Toast.makeText(context(), R.string.settings_bus_stop_loading, Toast.LENGTH_SHORT).show();
        service.getCities(new BusService.Callback<List<BusCity>>() {
            @Override
            public void onSuccess(List<BusCity> cities) {
                service.detectCity(context(), new BusService.Callback<BusCity>() {
                    @Override
                    public void onSuccess(BusCity detected) {
                        showCityDialog(cities, detected);
                    }

                    @Override
                    public void onError(Exception error) {
                        // location is only a nicety, the list is still usable
                        showCityDialog(cities, null);
                    }
                });
            }

            @Override
            public void onError(Exception error) {
                showError(error);
            }
        });
    }

    private void showCityDialog(List<BusCity> cities, BusCity detected) {
        if (!fragment.isAdded()) {
            return;
        }
        val ordered = new ArrayList<>(cities);
        if (detected != null) {
            ordered.removeIf(city -> city.getOrgId() == detected.getOrgId());
            ordered.add(0, detected);
        }
        val labels = new String[ordered.size()];
        int selected = -1;
        for (int i = 0; i < labels.length; i++) {
            val city = ordered.get(i);
            labels[i] = detected != null && i == 0
                    ? context().getString(R.string.settings_bus_city_nearby, city.getName()) : city.getName();
            if (config.getCity() != null && config.getCity().getOrgId() == city.getOrgId()) {
                selected = i;
            }
        }
        new AlertDialog.Builder(context())
                .setTitle(R.string.settings_bus_city)
                .setSingleChoiceItems(labels, selected, (dialog, which) -> {
                    if (config.setCity(ordered.get(which))) {
                        Toast.makeText(context(), R.string.settings_bus_stops_cleared, Toast.LENGTH_LONG).show();
                    }
                    config.save(prefs);
                    refresh();
                    dialog.dismiss();
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void pickStop() {
        val city = config.getCity();
        if (city == null) {
            return;
        }
        val view = LayoutInflater.from(context()).inflate(R.layout.dialog_bus_stop_picker, null);
        val query = (EditText) view.findViewById(R.id.bus_stop_query);
        val status = (TextView) view.findViewById(R.id.bus_stop_status);
        val list = (ListView) view.findViewById(R.id.bus_stop_list);
        val items = new ArrayList<BusStop>();
        val adapter = new ArrayAdapter<>(context(), android.R.layout.simple_list_item_1, items);
        list.setAdapter(adapter);
        val dialog = new AlertDialog.Builder(context())
                .setTitle(R.string.settings_bus_pick_stop)
                .setView(view)
                .setNegativeButton(R.string.cancel, null)
                .create();
        list.setOnItemClickListener((parent, v, position, id) -> {
            dialog.dismiss();
            pickLines(items.get(position));
        });

        val nearby = new ArrayList<BusStop>();
        val requestSeq = new AtomicInteger();
        // shows the given stops, or the hint when there is nothing to show
        final java.util.function.BiConsumer<List<BusStop>, Integer> show = (stops, titleRes) -> {
            items.clear();
            items.addAll(stops);
            adapter.notifyDataSetChanged();
            status.setText(stops.isEmpty() ? R.string.settings_bus_stop_none : titleRes);
        };
        status.setText(R.string.settings_bus_stop_loading);
        service.nearbyStops(context(), city, new BusService.Callback<List<BusStop>>() {
            @Override
            public void onSuccess(List<BusStop> stops) {
                nearby.addAll(stops);
                // do not overwrite results of a search typed in the meantime
                if (dialog.isShowing() && query.getText().length() < MIN_QUERY_LENGTH) {
                    show.accept(stops, R.string.settings_bus_stop_nearest);
                }
            }

            @Override
            public void onError(Exception error) {
                if (dialog.isShowing()) {
                    status.setText(R.string.settings_bus_stop_search_hint);
                }
            }
        });
        val searchTask = new Runnable() {
            @Override
            public void run() {
                val text = query.getText().toString().trim();
                val seq = requestSeq.incrementAndGet();
                status.setText(R.string.settings_bus_stop_loading);
                service.searchStops(city, text, new BusService.Callback<List<BusStop>>() {
                    @Override
                    public void onSuccess(List<BusStop> stops) {
                        // a newer request was started, this answer is outdated
                        if (dialog.isShowing() && seq == requestSeq.get()) {
                            show.accept(stops, R.string.settings_bus_pick_stop);
                        }
                    }

                    @Override
                    public void onError(Exception error) {
                        if (dialog.isShowing() && seq == requestSeq.get()) {
                            status.setText(R.string.settings_bus_error);
                            showError(error);
                        }
                    }
                });
            }
        };
        query.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable editable) {
                handler.removeCallbacks(searchTask);
                if (editable.toString().trim().length() < MIN_QUERY_LENGTH) {
                    requestSeq.incrementAndGet();
                    show.accept(nearby, R.string.settings_bus_stop_nearest);
                    if (nearby.isEmpty()) {
                        status.setText(R.string.settings_bus_stop_search_hint);
                    }
                } else {
                    handler.postDelayed(searchTask, SEARCH_DEBOUNCE_MILLIS);
                }
            }
        });
        dialog.setOnDismissListener(d -> handler.removeCallbacks(searchTask));
        dialog.show();
    }

    private void pickLines(BusStop stop) {
        Toast.makeText(context(), R.string.settings_bus_stop_loading, Toast.LENGTH_SHORT).show();
        service.getLines(stop.getStopIds(), new BusService.Callback<List<BusLine>>() {
            @Override
            public void onSuccess(List<BusLine> lines) {
                showLinesDialog(stop.getName(), stop.getStopIds(), lines);
            }

            @Override
            public void onError(Exception error) {
                showError(error);
            }
        });
    }

    private void showLinesDialog(String stopName, List<String> stopIds, List<BusLine> lines) {
        if (!fragment.isAdded()) {
            return;
        }
        if (lines.isEmpty()) {
            Toast.makeText(context(), R.string.settings_bus_lines_none, Toast.LENGTH_LONG).show();
            return;
        }
        val existing = config.findStop(stopIds);
        val labels = new String[lines.size()];
        val checked = new boolean[lines.size()];
        for (int i = 0; i < labels.length; i++) {
            labels[i] = lines.get(i).toString();
            checked[i] = existing != null && existing.isSelected(lines.get(i).getStopId(), lines.get(i).getShortName());
        }
        new AlertDialog.Builder(context())
                .setTitle(context().getString(R.string.settings_bus_pick_lines, stopName))
                .setMultiChoiceItems(labels, checked, (dialog, which, isChecked) -> checked[which] = isChecked)
                .setPositiveButton(R.string.save, (dialog, which) -> {
                    val selected = new ArrayList<BusConfig.LineSelection>();
                    for (int i = 0; i < checked.length; i++) {
                        if (checked[i]) {
                            selected.add(new BusConfig.LineSelection(lines.get(i).getStopId(), lines.get(i).getShortName()));
                        }
                    }
                    if (selected.isEmpty()) {
                        Toast.makeText(context(), R.string.settings_bus_lines_select_one, Toast.LENGTH_SHORT).show();
                        return;
                    }
                    config.upsertStop(new BusConfig.StopConfig(stopName, stopIds, selected));
                    config.save(prefs);
                    refresh();
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void showStopActions(BusConfig.StopConfig stop) {
        val actions = new String[]{
                context().getString(R.string.settings_bus_edit_lines),
                context().getString(R.string.settings_bus_remove_stop)
        };
        new AlertDialog.Builder(context())
                .setTitle(stop.getName())
                .setItems(actions, (dialog, which) -> {
                    if (which == 0) {
                        pickLines(new BusStop(stop.getName(), stop.getStopIds(), -1));
                    } else {
                        config.removeStop(stop);
                        config.save(prefs);
                        refresh();
                    }
                })
                .show();
    }

    private void showError(Exception error) {
        if (!fragment.isAdded()) {
            return;
        }
        val retryAfter = BusService.retryAfterSeconds(error);
        val message = retryAfter > 0
                ? context().getString(R.string.settings_bus_rate_limit, retryAfter)
                : context().getString(R.string.settings_bus_error);
        Toast.makeText(context(), message, Toast.LENGTH_LONG).show();
    }
}
