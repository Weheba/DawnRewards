package net.inpvp.dawnrewards.dawn;

import lombok.Getter;
import org.jspecify.annotations.NullMarked;

import java.time.Duration;
import java.time.Instant;

@NullMarked
@Getter
public class DawnPlayerPresence {

    public static final DawnPlayerPresence UNKNOWN = new DawnPlayerPresence(false, false);

    private final boolean cookieValidated;
    private final boolean presenceValidated;
    private final Instant recordedAt = Instant.now();

    public DawnPlayerPresence(boolean cookieValidated, boolean presenceValidated) {
        this.cookieValidated = cookieValidated;
        this.presenceValidated = presenceValidated;
    }

    /**
     * The plugin's own guess, for reminders and the roster. Clients before 1.20.5 have no cookies, and Dawn reports
     * players who hide their status as not playing, so either sign is enough. Only Dawn's answer decides a claim.
     */
    public boolean isDawnConnected() {
        return cookieValidated || presenceValidated;
    }

    /**
     * Whether other players may be told. The cookie alone also gives away players who hide their status on Dawn.
     */
    public boolean isPubliclyOnDawn() {
        return cookieValidated && presenceValidated;
    }

    public boolean isOlderThan(Duration age) {
        return recordedAt.isBefore(Instant.now().minus(age));
    }
}
