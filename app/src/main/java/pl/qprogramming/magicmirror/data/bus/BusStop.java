package pl.qprogramming.magicmirror.data.bus;

import java.io.Serializable;
import java.util.List;

import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * A stop place with all of its platforms (poles), as returned by ODT stop search
 */
@Getter
@AllArgsConstructor
public class BusStop implements Serializable {
    private final String name;
    private final List<String> stopIds;
    /**
     * Distance from the searched point in metres or -1 if unknown
     */
    private final int distanceMeters;

    @Override
    public String toString() {
        return distanceMeters >= 0 ? name + " (" + distanceMeters + " m)" : name;
    }
}
