package pl.qprogramming.magicmirror.data.bus;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public class BusConfigTest {
    private static BusCity city(int id) {
        return new BusCity(id, "city" + id, Collections.singletonList("feed" + id));
    }

    @Test
    public void changingCityDropsStopsButSameCityKeepsThem() {
        BusConfig config = new BusConfig();
        assertFalse(config.setCity(city(1)));
        config.upsertStop(new BusConfig.StopConfig("A", Arrays.asList("feed1:1"), Arrays.asList(new BusConfig.LineSelection("feed1:1", "133"))));

        assertFalse(config.setCity(city(1)));
        assertEquals(1, config.getStops().size());

        assertTrue(config.setCity(city(2)));
        assertTrue(config.getStops().isEmpty());
    }

    @Test
    public void upsertReplacesLinesOfSameStopAndKeepsOtherStops() {
        BusConfig config = new BusConfig();
        List<String> platforms = Arrays.asList("f:1", "f:2");
        config.upsertStop(new BusConfig.StopConfig("A", platforms, Arrays.asList(new BusConfig.LineSelection("f:1", "133"))));
        config.upsertStop(new BusConfig.StopConfig("B", Arrays.asList("f:3"), Arrays.asList(new BusConfig.LineSelection("f:3", "A"))));
        config.upsertStop(new BusConfig.StopConfig("A", new ArrayList<>(platforms), Arrays.asList(
                new BusConfig.LineSelection("f:1", "104"), new BusConfig.LineSelection("f:2", "104"))));

        assertEquals(2, config.getStops().size());
        BusConfig.StopConfig stop = config.findStop(platforms);
        assertEquals(Arrays.asList("104"), stop.getLines());
        assertTrue(stop.isSelected("f:2", "104"));
        assertFalse(stop.isSelected("f:1", "133"));
    }

    @Test
    public void sameLineOnDifferentPlatformsIsSelectedIndependently() {
        BusConfig.StopConfig stop = new BusConfig.StopConfig("Tunelowa", Arrays.asList("f:1", "f:2"),
                Arrays.asList(new BusConfig.LineSelection("f:2", "133")));
        assertTrue(stop.isSelected("f:2", "133"));
        assertFalse(stop.isSelected("f:1", "133"));
    }

    @Test
    public void linesAreOrderedNumbersFirstThenLetters() {
        List<String> lines = new ArrayList<>(Arrays.asList("K", "133", "A", "7", "145", "D"));
        lines.sort(OdtClient::compareLines);
        assertEquals(Arrays.asList("7", "133", "145", "A", "D", "K"), lines);
    }
}
