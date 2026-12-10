package net.inpvp.dawnrewards.claim;

import org.jspecify.annotations.NullMarked;

@NullMarked
public enum ClaimResult {
    GRANTED,
    NOT_ON_DAWN,
    OFFLINE_UUID,
    NOT_ON_SERVER,
    ON_COOLDOWN,
    DEVICE_ALREADY_USED,
    FAILED
}
