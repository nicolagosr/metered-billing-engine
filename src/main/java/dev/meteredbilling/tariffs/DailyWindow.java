package dev.meteredbilling.tariffs;

import com.fasterxml.jackson.annotation.JsonIgnore;
import java.time.LocalTime;

/**
 * A half-open window of local wall-clock time, {@code [from, to)}, repeated every day. A window
 * whose {@code to} is not after its {@code from} runs past midnight: {@code 22:00–07:00}, and
 * {@code 18:00–00:00} for "until the end of the day". Minute resolution.
 */
public record DailyWindow(LocalTime from, LocalTime to) {

    public DailyWindow {
        if (from == null || to == null) {
            throw new IllegalArgumentException("a window needs both from and to");
        }
        if (from.equals(to)) {
            throw new IllegalArgumentException("an empty or 24-hour window is ambiguous: " + from + "–" + to);
        }
        if (!isWholeMinute(from) || !isWholeMinute(to)) {
            throw new IllegalArgumentException("windows have minute resolution: " + from + "–" + to);
        }
    }

    @JsonIgnore
    public boolean wrapsMidnight() {
        return !to.isAfter(from);
    }

    /** Minutes of the day covered, in order; for a window past midnight, both parts. */
    int[] minutesOfDay() {
        int start = from.getHour() * 60 + from.getMinute();
        int end = to.getHour() * 60 + to.getMinute();
        int length = wrapsMidnight() ? 1440 - start + end : end - start;
        int[] minutes = new int[length];
        for (int i = 0; i < length; i++) {
            minutes[i] = (start + i) % 1440;
        }
        return minutes;
    }

    private static boolean isWholeMinute(LocalTime t) {
        return t.getSecond() == 0 && t.getNano() == 0;
    }
}
