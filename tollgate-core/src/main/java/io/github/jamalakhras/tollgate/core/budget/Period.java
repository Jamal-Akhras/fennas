package io.github.jamalakhras.tollgate.core.budget;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Locale;
import java.util.stream.Collectors;

/**
 * How long a budget lasts before spend starts again. Periods follow the UTC calendar: {@code DAILY} starts at midnight,
 * {@code MONTHLY} on the first of the month and {@code TOTAL} never starts again.
 */
public enum Period {
    DAILY,
    MONTHLY,
    TOTAL;

    /** The start of the period that contains {@code now}. */
    public Instant start(Instant now) {
        LocalDate today = LocalDate.ofInstant(now, ZoneOffset.UTC);
        return switch (this) {
            case DAILY -> today.atStartOfDay(ZoneOffset.UTC).toInstant();
            case MONTHLY -> today.withDayOfMonth(1).atStartOfDay(ZoneOffset.UTC).toInstant();
            case TOTAL -> Instant.EPOCH;
        };
    }

    public String configName() {
        return name().toLowerCase(Locale.ROOT);
    }

    /**
     * The period with this name in the config, such as {@code monthly}.
     *
     * @throws IllegalArgumentException if there is none
     */
    public static Period fromConfigName(String name) {
        return Arrays.stream(values())
                .filter(period -> period.configName().equals(name))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("period must be one of "
                        + Arrays.stream(values()).map(Period::configName).collect(Collectors.joining(", "))
                        + ", was " + name));
    }
}
