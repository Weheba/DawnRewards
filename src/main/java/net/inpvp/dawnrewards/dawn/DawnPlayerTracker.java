package net.inpvp.dawnrewards.dawn;

import com.destroystokyo.paper.event.player.PlayerConnectionCloseEvent;
import net.inpvp.dawnrewards.DawnRewards;
import net.inpvp.dawnrewards.dawn.api.ClientPresence;
import net.inpvp.dawnrewards.dawn.api.DawnClient;
import org.bukkit.NamespacedKey;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

@NullMarked
public class DawnPlayerTracker implements Listener {

    private static final NamespacedKey COOKIE_KEY = new NamespacedKey("dawn", "client_info");
    public static final long LOOKUP_TIMEOUT_SECONDS = 3;

    private static final Duration PUBLIC_PRESENCE_MAX_AGE = Duration.ofMinutes(5);

    private final Map<UUID, DawnPlayerPresence> presences = new ConcurrentHashMap<>();

    private final DawnRewards plugin;
    private final DawnClient client;

    public DawnPlayerTracker(DawnRewards plugin, DawnClient client) {
        this.plugin = plugin;
        this.client = client;
    }

    public boolean isDawnConnected(UUID playerId) {
        return getPresence(playerId).isDawnConnected();
    }

    /**
     * Whether other players may be told that this player is on Dawn. An answer older than five minutes is asked for
     * again in the background, as a player can hide their status while they are on the server.
     */
    public boolean isPubliclyOnDawn(UUID playerId) {
        var presence = getPresence(playerId);
        if (presence.isCookieValidated() && presence.isOlderThan(PUBLIC_PRESENCE_MAX_AGE)) {
            refreshPresence(playerId, presence);
        }

        return presence.isPubliclyOnDawn();
    }

    /**
     * Records that Dawn itself named this player's client, for players whom neither the cookie nor the public presence
     * gives away: those who hide their status and play on a version before 1.20.5.
     */
    public void confirmDawn(UUID playerId) {
        presences.computeIfPresent(playerId, (id, current) -> new DawnPlayerPresence(true, current.isPresenceValidated()));
    }

    public DawnPlayerPresence getPresence(UUID playerId) {
        return presences.getOrDefault(playerId, DawnPlayerPresence.UNKNOWN);
    }

    @EventHandler
    public void onAsyncPlayerPreLogin(AsyncPlayerPreLoginEvent event) {
        if (event.getLoginResult() != AsyncPlayerPreLoginEvent.Result.ALLOWED) {
            return;
        }

        try {
            var presence = validatePresence(event.getUniqueId()).join();
            presences.put(event.getUniqueId(), new DawnPlayerPresence(false, presence));
        } catch (Throwable error) {
            plugin.getLogger().warning("Could not resolve the Dawn state of " + event.getName() + ": " + error.getMessage());
        }
    }

    // The cookie is read after join: the login-phase connection API is newer than the oldest supported
    // server, and the Dawn client answers cookie requests in every phase.
    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerJoin(PlayerJoinEvent event) {
        var player = event.getPlayer();
        var playerId = player.getUniqueId();

        player.retrieveCookie(COOKIE_KEY)
                .thenApply(bytes -> parseCookie(player.getName(), bytes))
                .orTimeout(LOOKUP_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .exceptionally(error -> false)
                .thenAccept(cookie -> presences.computeIfPresent(playerId,
                        (id, current) -> new DawnPlayerPresence(cookie, current.isPresenceValidated())));
    }

    @EventHandler
    public void onPlayerConnectionClose(PlayerConnectionCloseEvent event) {
        presences.remove(event.getPlayerUniqueId());
    }

    private void refreshPresence(UUID playerId, DawnPlayerPresence old) {
        // Renewing the entry first lets one caller through, and waits another five minutes after a failed lookup.
        if (!presences.replace(playerId, old, new DawnPlayerPresence(old.isCookieValidated(), old.isPresenceValidated()))) {
            return;
        }

        client.getPresence(playerId)
                .thenAccept(presence -> presences.computeIfPresent(playerId,
                        (id, current) -> new DawnPlayerPresence(current.isCookieValidated(), presence.onDawn())))
                .exceptionally(error -> {
                    plugin.getLogger().fine(() -> "Dawn presence refresh failed for " + playerId + ": " + error.getMessage());
                    return null;
                });
    }

    private CompletableFuture<Boolean> validatePresence(UUID playerId) {
        return client.getPresence(playerId)
                .thenApply(ClientPresence::onDawn)
                .orTimeout(LOOKUP_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .exceptionally(error -> {
                    plugin.getLogger().fine(() -> "Dawn presence lookup failed for " + playerId + ": " + error.getMessage());
                    return false;
                });
    }

    private boolean parseCookie(String playerName, byte @Nullable [] bytes) {
        if (bytes == null) {
            return false;
        }

        try {
            DawnCookie.parse(bytes);
            return true;
        } catch (IOException e) {
            plugin.getLogger().warning("Could not parse the Dawn cookie for " + playerName + ": " + e.getMessage());
            return false;
        }
    }
}
