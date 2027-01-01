package net.inpvp.dawnrewards.notifications;

import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import net.inpvp.dawnrewards.DawnRewards;
import net.inpvp.dawnrewards.claim.ClaimService;
import net.inpvp.dawnrewards.dawn.DawnPlayerTracker;
import net.inpvp.dawnrewards.util.Schedulers;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

@NullMarked
public class RewardNotifier implements Listener {

    private static final long TICKS_PER_SECOND = 20;
    // The client is asked for its cookie on join, so only then is it known whether the player is on Dawn.
    private static final long JOIN_DELAY_TICKS = (DawnPlayerTracker.LOOKUP_TIMEOUT_SECONDS + 1) * TICKS_PER_SECOND;

    private final DawnRewards plugin;

    private @Nullable ScheduledTask task;

    public RewardNotifier(DawnRewards plugin) {
        this.plugin = plugin;
    }

    // Synchronized: reloads can come from a player region and the console at once on Folia.
    public synchronized void start() {
        stop();

        var interval = plugin.getCfg().getNotifications().getNotifyRepeatInterval();
        if (interval <= 0) {
            return;
        }

        var ticks = interval * TICKS_PER_SECOND;
        task = Schedulers.globalTimer(plugin, this::notifyOnlinePlayers, ticks, ticks);
    }

    public synchronized void stop() {
        if (task != null) {
            task.cancel();
            task = null;
        }
    }

    @EventHandler
    public void onPlayerJoin(PlayerJoinEvent event) {
        if (plugin.getCfg().getNotifications().isNotifyOnJoin()) {
            var player = event.getPlayer();
            Schedulers.playerLater(plugin, player, () -> notifyIfReady(player), JOIN_DELAY_TICKS);
        }
    }

    private void notifyOnlinePlayers() {
        // On Folia the global region owns no players, so each check hops to that player's region.
        for (var player : plugin.getServer().getOnlinePlayers()) {
            Schedulers.player(plugin, player, () -> notifyIfReady(player));
        }
    }

    private void notifyIfReady(Player player) {
        var playerId = player.getUniqueId();
        if (ClaimService.isOfflineModeUuid(playerId) || !plugin.getDawnPlayerTracker().isDawnConnected(playerId)) {
            return;
        }

        var user = plugin.getDawnUserCache().get(playerId);
        if (user != null && plugin.getClaimService().isClaimable(user)) {
            player.sendMessage(plugin.getMessages().rewardReady());
        }
    }
}
