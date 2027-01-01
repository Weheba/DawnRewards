package net.inpvp.dawnrewards.claim;

import org.jspecify.annotations.NullMarked;

@NullMarked
public enum ClaimResult {
    GRANTED,
    NOT_ON_DAWN,
    DAWN_SESSION_MISSING,
    DAWN_UNCONFIRMED,
    OFFLINE_UUID,
    NOT_ON_SERVER,
    NOT_REPORTED_YET,
    ON_COOLDOWN,
    DEVICE_ALREADY_USED,
    DEVICE_UNAVAILABLE,
    BUSY,
    STORE_UNCONFIRMED,
    FAILED
}
