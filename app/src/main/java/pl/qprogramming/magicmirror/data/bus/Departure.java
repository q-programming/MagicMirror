package pl.qprogramming.magicmirror.data.bus;

import java.io.Serializable;
import java.time.Instant;

import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * Single departure of a line from a platform. The time is the real-time estimate when known, the scheduled one otherwise.
 */
@Getter
@AllArgsConstructor
public class Departure implements Serializable {
    private final String stopId;
    private final String line;
    private final String headsign;
    private final Instant time;
}
