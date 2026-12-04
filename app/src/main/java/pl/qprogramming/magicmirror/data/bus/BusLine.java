package pl.qprogramming.magicmirror.data.bus;

import java.io.Serializable;
import java.util.Set;

import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * A line on one platform (pole) of a stop. Platforms of one stop serve different directions,
 * so the same line number can appear more than once for a stop.
 */
@Getter
@AllArgsConstructor
public class BusLine implements Serializable {
    private final String stopId;
    private final String shortName;
    private final Set<String> headsigns;

    @Override
    public String toString() {
        return headsigns.isEmpty() ? shortName : shortName + " → " + String.join(", ", headsigns);
    }
}
