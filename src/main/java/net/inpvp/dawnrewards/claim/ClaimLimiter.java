package net.inpvp.dawnrewards.claim;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.logging.Logger;

/**
 * Bounds the claims this server puts to Dawn. Dawn limits the requests of an IP address as a whole, so without a bound
 * a crowd of clicking players would use up the share of the heartbeats, and then nobody could claim.
 */
@NullMarked
class ClaimLimiter {

    private static final int CLAIMS_PER_MINUTE = 300;
    // The rest is kept for players seen on Dawn: others who keep clicking must not lock them out.
    private static final int UNSEEN_CLAIMS_PER_MINUTE = 200;
    private static final long MINUTE_NANOS = Duration.ofMinutes(1).toNanos();
    private static final Duration DEFAULT_PAUSE = Duration.ofSeconds(10);

    private final Logger logger;
    private final Deque<Long> claims = new ArrayDeque<>(CLAIMS_PER_MINUTE);

    private long pausedUntil = System.nanoTime();
    private long warnedAt = System.nanoTime() - MINUTE_NANOS;

    ClaimLimiter(Logger logger) {
        this.logger = logger;
    }

    /**
     * Whether one more claim may be sent now, for a player whom this server sees on Dawn or not. A claim that may is
     * counted.
     */
    synchronized boolean tryAcquire(boolean seenOnDawn) {
        var now = System.nanoTime();
        while (!claims.isEmpty() && now - claims.peekFirst() >= MINUTE_NANOS) {
            claims.pollFirst();
        }

        if (now - pausedUntil >= 0 && claims.size() < (seenOnDawn ? CLAIMS_PER_MINUTE : UNSEEN_CLAIMS_PER_MINUTE)) {
            claims.addLast(now);
            return true;
        }

        if (now - warnedAt >= MINUTE_NANOS) {
            warnedAt = now;
            logger.warning("Too many reward claims at once, from this server or others behind the same IP address. Players are asked"
                    + " to try again in a moment, so that the heartbeats to Dawn still get through. One server sends at most "
                    + CLAIMS_PER_MINUTE + " claims a minute.");
        }
        return false;
    }

    /**
     * Holds all claims back after Dawn's own limit was hit, which servers behind one IP address share. The heartbeats
     * keep going and get the requests that become free.
     */
    synchronized void pause(@Nullable Duration retryAfter) {
        var pause = retryAfter == null ? DEFAULT_PAUSE : retryAfter;
        pausedUntil = System.nanoTime() + Math.clamp(pause.toNanos(), 0, MINUTE_NANOS);
    }
}
