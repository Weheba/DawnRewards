package net.inpvp.dawnrewards.claim;

import net.inpvp.dawnrewards.DawnRewards;
import net.inpvp.dawnrewards.dawn.DawnPlayerTracker;
import net.inpvp.dawnrewards.dawn.api.DawnApiException;
import net.inpvp.dawnrewards.dawn.api.DawnClient;
import net.inpvp.dawnrewards.dawn.api.RewardClaimResponse;
import net.inpvp.dawnrewards.storage.DawnUserRepository;
import net.inpvp.dawnrewards.user.ClaimUpdate;
import net.inpvp.dawnrewards.user.DawnUser;
import net.inpvp.dawnrewards.user.DawnUserCache;
import net.inpvp.dawnrewards.util.DurationFormatter;
import net.inpvp.dawnrewards.util.Schedulers;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.logging.Level;

@NullMarked
public class ClaimService {

    private static final Duration CLAIM_COOLDOWN = Duration.ofHours(24);
    private static final Duration CLAIM_WINDOW = Duration.ofHours(24);
    private static final Duration REFUSAL_PAUSE = Duration.ofSeconds(5);
    // Below the minute that the messages ask players to wait, so an honest retry always reaches Dawn.
    private static final Duration MAX_REFUSAL_PAUSE = Duration.ofSeconds(40);
    private static final Duration REFUSAL_MEMORY = Duration.ofMinutes(5);
    private static final Duration STOP_WAIT = Duration.ofSeconds(5);

    private final DawnRewards plugin;
    private final DawnClient client;
    private final DawnPlayerTracker tracker;
    private final DawnUserCache cache;
    private final DawnUserRepository repository;

    private final ClaimLimiter limiter;
    private final Set<UUID> claiming = ConcurrentHashMap.newKeySet();
    private final Map<UUID, Refusal> refusals = new ConcurrentHashMap<>();
    // Claims from just before they are stored until they are handed out. By identity, as claims of two players can be
    // equal. This map is also the lock for itself and for stopped.
    private final Map<Claim, Owed> owed = new IdentityHashMap<>();
    private boolean stopped;

    public ClaimService(DawnRewards plugin, DawnClient client, DawnPlayerTracker tracker, DawnUserCache cache, DawnUserRepository repository) {
        this.plugin = plugin;
        this.client = client;
        this.tracker = tracker;
        this.cache = cache;
        this.repository = repository;
        this.limiter = new ClaimLimiter(plugin.getLogger());
    }

    public boolean isClaimable(DawnUser user) {
        return isClaimable(user, Instant.now());
    }

    public Duration timeUntilClaimable(DawnUser user) {
        var lastClaimAt = user.getLastClaimAt();
        if (lastClaimAt == null) {
            return Duration.ZERO;
        }

        return Duration.between(Instant.now(), lastClaimAt.plus(CLAIM_COOLDOWN));
    }

    /**
     * Claims the daily reward. Every claim is put to Dawn, whatever the plugin itself knows about the player: neither
     * the cookie nor the public presence says for sure who is on Dawn. A player who keeps clicking gets the last
     * refusal again for a few seconds, and for longer each time Dawn refuses them again, so they cannot use up the
     * request limit that the heartbeats share.
     */
    public void claim(Player player) {
        var playerId = player.getUniqueId();

        var refusal = refusals.get(playerId);
        if (refusal != null && refusal.isPaused()) {
            player.sendMessage(describe(player, Claim.of(refusal.result())));
            return;
        }

        if (!claiming.add(playerId)) {
            return;
        }

        Schedulers.async(plugin, () -> {
            Claim claim;
            try {
                claim = tryClaim(player);
            } finally {
                claiming.remove(playerId);
            }

            // Nothing can be scheduled any more once the server stops, and stop() has named the claims still owed.
            if (!plugin.isEnabled()) {
                return;
            }

            if (claim.result() == ClaimResult.GRANTED) {
                handOut(player, claim);
                return;
            }

            Schedulers.player(plugin, player, () -> {
                if (player.isOnline()) {
                    player.sendMessage(describe(player, claim));
                }
            });
        });
    }

    /**
     * Runs the reward of a granted claim. The claim is stored by now, so a player who left in this last moment doesn't
     * get the reward later by themselves: handing it out twice would be worse, and the owner can still give it.
     */
    private void handOut(Player player, Claim claim) {
        Schedulers.global(plugin, () -> {
            if (!player.isConnected()) {
                if (settle(claim)) {
                    plugin.getLogger().warning(player.getName() + " (" + player.getUniqueId() + ") left before their day " + claim.day()
                            + " reward was handed out, and the claim counts as used. To give it to them once they are back, run: "
                            + giveCommand(player, claim));
                }
                return;
            }

            // stop() may have told the owner to hand this one out.
            if (!advance(claim, Progress.HANDING_OUT)) {
                return;
            }

            try {
                // The granted day travels with the claim: a reset racing it must not change what is handed out.
                giveRewards(player, claim.day(), complete -> player.sendMessage(complete
                        ? describe(player, claim)
                        : plugin.getMessages().rewardIncomplete(claim.day())));
            } finally {
                Schedulers.afterCommands(plugin, () -> settle(claim));
            }
        });
    }

    /**
     * Ends claiming when the server stops. Claims being stored are waited for, but not for long: a database that hangs
     * must not keep the server from saving its worlds. Later claims are not stored, and the owner is told of each one
     * whose reward is not known to be handed out.
     */
    public void stop() {
        synchronized (owed) {
            stopped = true;
            awaitStoring();

            owed.forEach((claim, entry) -> plugin.getLogger().warning(describeOwed(claim, entry)));
            owed.clear();
        }
    }

    private void awaitStoring() {
        var deadline = System.nanoTime() + STOP_WAIT.toNanos();

        while (owed.values().stream().anyMatch(entry -> entry.progress() == Progress.STORING)) {
            var left = deadline - System.nanoTime();
            if (left <= 0) {
                return;
            }

            try {
                TimeUnit.NANOSECONDS.timedWait(owed, left);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private String describeOwed(Claim claim, Owed entry) {
        var player = entry.player();
        var name = player.getName() + " (" + player.getUniqueId() + ")";
        var reward = "their day " + claim.day() + " reward";

        return switch (entry.progress()) {
            // The database can still carry out a claim it has not answered, so nobody knows whether this one counts.
            case STORING -> name + " was claiming when the server stopped, and the database had not answered yet: " + reward
                    + " was not handed out, but the claim may count as used. Please check, and only if they got nothing and are"
                    + " told to wait when they claim again, run: " + giveCommand(player, claim);
            case STORED -> name + " claimed just before the server stopped: " + reward + " was not handed out, and the claim counts"
                    + " as used. To give it to them once they are back, run: " + giveCommand(player, claim);
            case HANDING_OUT -> name + " claimed just before the server stopped: " + reward + " was handed out in that moment and"
                    + " has most likely arrived. Please check, and only if it is missing run: " + giveCommand(player, claim);
        };
    }

    private static String giveCommand(Player player, Claim claim) {
        return "dawn give " + claim.day() + " " + player.getName();
    }

    /**
     * Notes that a claim is about to be stored. False once the server stops, as nobody would hand it out.
     */
    private boolean begin(Claim claim, Player player) {
        synchronized (owed) {
            if (stopped) {
                return false;
            }

            owed.put(claim, new Owed(player, Progress.STORING));
            return true;
        }
    }

    /**
     * Notes how far a claim is. False if stop() has told the owner of it already.
     */
    private boolean advance(Claim claim, Progress progress) {
        synchronized (owed) {
            var entry = owed.computeIfPresent(claim, (key, current) -> new Owed(current.player(), progress));
            owed.notifyAll();
            return entry != null;
        }
    }

    /**
     * Forgets a claim that is handed out or was not stored. False if stop() has told the owner of it already.
     */
    private boolean settle(Claim claim) {
        synchronized (owed) {
            var entry = owed.remove(claim);
            owed.notifyAll();
            return entry != null;
        }
    }

    private Component describe(Player player, Claim claim) {
        var messages = plugin.getMessages();

        return switch (claim.result()) {
            case GRANTED -> messages.claimed(claim.day());
            case NOT_ON_DAWN -> messages.notOnDawn();
            case DAWN_SESSION_MISSING -> messages.dawnSessionMissing();
            case DAWN_UNCONFIRMED -> messages.dawnUnconfirmed();
            case OFFLINE_UUID -> messages.offlineUuid();
            case NOT_ON_SERVER -> messages.notOnServer();
            case NOT_REPORTED_YET -> messages.notReportedYet();
            case ON_COOLDOWN -> messages.onCooldown(DurationFormatter.format(timeUntilClaimable(cache.get(player))));
            case DEVICE_ALREADY_USED -> messages.deviceAlreadyUsed();
            case DEVICE_UNAVAILABLE -> messages.deviceUnavailable();
            case BUSY -> messages.claimsBusy();
            case STORE_UNCONFIRMED -> messages.claimUnconfirmed();
            case FAILED -> messages.claimFailed();
        };
    }

    private Claim tryClaim(Player player) {
        var playerId = player.getUniqueId();
        var now = Instant.now();

        try {
            var user = repository.load(playerId);
            if (!isClaimable(user, now)) {
                return Claim.of(ClaimResult.ON_COOLDOWN);
            }

            var denied = registerWithDawn(playerId);
            if (denied == ClaimResult.BUSY) {
                return Claim.of(denied);
            }
            if (denied != null) {
                refusals.values().removeIf(Refusal::isForgotten);
                refusals.merge(playerId, new Refusal(denied, Instant.now(), REFUSAL_PAUSE), Refusal::followedBy);
                return Claim.of(denied);
            }
            refusals.remove(playerId);

            // Dawn may take seconds to answer. Nothing is stored yet for a player who left meanwhile, and Dawn accepts
            // the same claim again, so they can claim when they are back. Nobody is there to read the result.
            if (!player.isConnected()) {
                return Claim.of(ClaimResult.FAILED);
            }

            var update = nextClaim(user, now);
            var claim = new Claim(ClaimResult.GRANTED, update.currentDay());
            if (!begin(claim, player)) {
                return Claim.of(ClaimResult.FAILED);
            }

            try {
                if (!repository.applyClaim(playerId, update, claimableBefore(now))) {
                    settle(claim);
                    return Claim.of(ClaimResult.ON_COOLDOWN);
                }
            } catch (SQLException | RuntimeException e) {
                // The database may have stored the claim before the connection broke, so this one can count as used.
                if (settle(claim)) {
                    plugin.getLogger().log(Level.SEVERE, player.getName() + " (" + playerId + ") was claiming when the database"
                            + " stopped answering: their day " + claim.day() + " reward was not handed out, and it is not certain"
                            + " whether the claim was stored. Please check, and only if they got nothing and are told to wait when"
                            + " they claim again, run: " + giveCommand(player, claim), e);
                }
                return Claim.of(ClaimResult.STORE_UNCONFIRMED);
            }
            advance(claim, Progress.STORED);

            var cached = cache.get(playerId);
            if (cached != null) {
                cached.apply(update);
            }

            return claim;
        } catch (SQLException e) {
            plugin.getLogger().log(Level.SEVERE, "Could not claim the reward for " + playerId, e);
            return Claim.of(ClaimResult.FAILED);
        }
    }

    /**
     * Dawn decides whether this player may claim here. Returns the reason to refuse, or null to go ahead.
     * The reward and its streak stay local; the daily receipt on Dawn only matters for the first claim.
     */
    private @Nullable ClaimResult registerWithDawn(UUID playerId) {
        if (isOfflineModeUuid(playerId)) {
            plugin.getLogger().warning("Reward claim of " + playerId + " refused: the server gave this player an offline-mode UUID."
                    + " Only players with their real Minecraft account UUID can claim (online-mode, a proxy with forwarding,"
                    + " or a login plugin that keeps premium UUIDs).");
            return ClaimResult.OFFLINE_UUID;
        }

        if (!limiter.tryAcquire(tracker.isDawnConnected(playerId))) {
            return ClaimResult.BUSY;
        }

        RewardClaimResponse response;
        try {
            response = client.claimReward(playerId).join();
        } catch (RuntimeException e) {
            if (e.getCause() instanceof DawnApiException dawnError && dawnError.isRateLimited()) {
                limiter.pause(dawnError.getRetryAfter());
                return ClaimResult.BUSY;
            }

            plugin.getLogger().warning("Dawn could not verify the reward claim of " + playerId + ": " + e.getMessage());
            return ClaimResult.FAILED;
        }

        if (response.eligible()) {
            return null;
        }
        if (response.isAccountingDisabled()) {
            // Dawn answers this before it looks at the player, so here the plugin's own guess has to do.
            if (tracker.isDawnConnected(playerId)) {
                return null;
            }

            plugin.getLogger().info("Reward claim of " + playerId + " refused: Dawn doesn't check claims right now (accounting_disabled),"
                    + " and this server can't see that the player is on Dawn.");
            return ClaimResult.DAWN_UNCONFIRMED;
        }
        if (response.isNotOnDawn()) {
            if (!tracker.isDawnConnected(playerId)) {
                return ClaimResult.NOT_ON_DAWN;
            }

            plugin.getLogger().info("Dawn refused the reward claim of " + playerId + ": not_on_dawn, although their client is Dawn."
                    + " They must be signed in to Dawn with the account they play on.");
            return ClaimResult.DAWN_SESSION_MISSING;
        }
        if (response.isIdentityAlreadyUsed()) {
            return ClaimResult.DEVICE_ALREADY_USED;
        }

        if (response.isNotOnServer() && plugin.getHeartbeatTask().isLeftOut(playerId)) {
            // Dawn only answers this for a player whose Dawn client it sees, so the next heartbeat can name them.
            tracker.confirmDawn(playerId);
            return ClaimResult.NOT_REPORTED_YET;
        }
        if (response.isNotOnServer()) {
            plugin.getLogger().info("Dawn refused the reward claim of " + playerId + ": not_on_server. The player must join through"
                    + " your registered domain, not an IP address, have Hide Location off in Dawn's Social settings, and be in a"
                    + " heartbeat (sent every 15 seconds).");
            return ClaimResult.NOT_ON_SERVER;
        }

        plugin.getLogger().warning("Dawn refused the reward claim of " + playerId + ": " + response.reason());
        if (response.isDeviceUnavailable()) {
            return ClaimResult.DEVICE_UNAVAILABLE;
        }
        return ClaimResult.FAILED;
    }

    /**
     * Whether the server made this UUID up from the name. Dawn only knows real accounts, so such a player can't claim.
     */
    public static boolean isOfflineModeUuid(UUID playerId) {
        return playerId.version() == 3;
    }

    private boolean isClaimable(DawnUser user, Instant now) {
        var lastClaimAt = user.getLastClaimAt();
        return lastClaimAt == null || !lastClaimAt.isAfter(claimableBefore(now));
    }

    private ClaimUpdate nextClaim(DawnUser user, Instant now) {
        var lastClaimAt = user.getLastClaimAt();
        var streakBroken = lastClaimAt == null || lastClaimAt.isBefore(streakLostBefore(now));

        var streak = streakBroken ? 1 : user.getCurrentStreak() + 1;
        var day = streakBroken ? 1 : nextDay(user.getCurrentDay());

        return new ClaimUpdate(day, streak, Math.max(user.getHighestStreak(), streak), now);
    }

    private int nextDay(int currentDay) {
        var next = currentDay + 1;
        return next > plugin.getRewards().getLength() ? 1 : next;
    }

    private Instant claimableBefore(Instant now) {
        return now.minus(CLAIM_COOLDOWN);
    }

    private Instant streakLostBefore(Instant now) {
        return now.minus(CLAIM_COOLDOWN).minus(CLAIM_WINDOW);
    }

    /**
     * Runs the reward commands, then tells {@code afterwards} on the player's thread whether all of them worked. On
     * Paper all of it happens right away.
     */
    public void giveRewards(Player player, int day, Consumer<Boolean> afterwards) {
        var reward = plugin.getRewards().getDay(day);

        if (reward == null) {
            plugin.getLogger().warning("No reward is configured for day " + day);
            afterwards.accept(true);
            return;
        }

        var commands = reward.getCommands().stream()
                .map(command -> command.replace("{player}", player.getName()))
                .toList();

        // Folia only runs console commands on the global region.
        Schedulers.global(plugin, () -> {
            var complete = true;
            for (var command : commands) {
                complete &= runCommand(player, day, command);
            }

            var worked = complete;
            Schedulers.player(plugin, player, () -> afterwards.accept(worked));
        });
    }

    /**
     * Runs one reward command. The claim is used up by now, so one that throws must not keep the others from running.
     */
    private boolean runCommand(Player player, int day, String command) {
        try {
            plugin.getServer().dispatchCommand(plugin.getServer().getConsoleSender(), command);
            return true;
        } catch (RuntimeException e) {
            plugin.getLogger().log(Level.SEVERE, "A day " + day + " reward command for " + player.getName() + " (" + player.getUniqueId()
                    + ") threw an error, so they may still need what it gives: " + command, e);
            return false;
        }
    }

    /**
     * A claim Dawn refused, when, and for how long the player gets that answer again without Dawn being asked.
     */
    private record Refusal(ClaimResult result, Instant at, Duration pause) {

        private boolean isPaused() {
            return at.plus(pause).isAfter(Instant.now());
        }

        private boolean isForgotten() {
            return at.plus(REFUSAL_MEMORY).isBefore(Instant.now());
        }

        private Refusal followedBy(Refusal next) {
            // Dawn not answering is not the player's doing, so they get through soon after it is back.
            if (next.result() == ClaimResult.FAILED) {
                return next;
            }

            var longer = pause.multipliedBy(2);
            return new Refusal(next.result(), next.at(), longer.compareTo(MAX_REFUSAL_PAUSE) < 0 ? longer : MAX_REFUSAL_PAUSE);
        }
    }

    /**
     * A claim whose reward the player doesn't have for certain yet.
     */
    private record Owed(Player player, Progress progress) {
    }

    private enum Progress {
        STORING,
        STORED,
        HANDING_OUT
    }

    /**
     * The outcome of a claim, with the day it granted.
     */
    private record Claim(ClaimResult result, int day) {

        private static Claim of(ClaimResult result) {
            return new Claim(result, 0);
        }
    }
}
