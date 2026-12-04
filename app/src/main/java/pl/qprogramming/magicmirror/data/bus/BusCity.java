package pl.qprogramming.magicmirror.data.bus;

import java.io.Serializable;
import java.util.List;

import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * A city (ODT organization) for which bus data is available.
 */
@Getter
@AllArgsConstructor
public class BusCity implements Serializable {
    private final int orgId;
    private final String name;
    /**
     * ODT feed ids published by this organization, stop ids are prefixed with them (e.g. wroclaw:3069)
     */
    private final List<String> feedIds;

    @Override
    public String toString() {
        return name;
    }
}
