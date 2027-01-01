package net.inpvp.dawnrewards.util;

import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.jspecify.annotations.NullMarked;

/**
 * Paper's region schedulers, which exist on every supported Paper version and are the only ones Folia allows.
 * On Paper the global region and every player run on the main thread, so the direct paths keep the old timing.
 */
@NullMarked
public final class Schedulers {

    // Paper 1.20.6 has no isGlobalTickThread(), Folia always has it. On Paper the main thread is the global region.
    private static final boolean FOLIA = classExists("io.papermc.paper.threadedregions.RegionizedServer");

    private Schedulers() {
    }

    public static void async(Plugin plugin, Runnable task) {
        plugin.getServer().getAsyncScheduler().runNow(plugin, scheduled -> task.run());
    }

    /**
     * Runs on the global region, right away when already there. Console commands belong here on Folia.
     */
    public static void global(Plugin plugin, Runnable task) {
        var server = plugin.getServer();
        if (FOLIA ? server.isGlobalTickThread() : server.isPrimaryThread()) {
            task.run();
            return;
        }

        server.getGlobalRegionScheduler().execute(plugin, task);
    }

    /**
     * Runs on the global region a tick later. Newer Paper versions queue a console command dispatched inside another
     * command, so the errors it throws can only be caught from outside.
     */
    public static void globalNextTick(Plugin plugin, Runnable task) {
        plugin.getServer().getGlobalRegionScheduler().execute(plugin, task);
    }

    /**
     * Runs once console commands dispatched just now, on the global region, have taken effect. On Folia a command that
     * touches a player hops to their region first. On Paper it is done already.
     */
    public static void afterCommands(Plugin plugin, Runnable task) {
        if (!FOLIA) {
            task.run();
            return;
        }

        plugin.getServer().getGlobalRegionScheduler().runDelayed(plugin, scheduled -> task.run(), 5);
    }

    public static ScheduledTask globalTimer(Plugin plugin, Runnable task, long delayTicks, long periodTicks) {
        return plugin.getServer().getGlobalRegionScheduler()
                .runAtFixedRate(plugin, scheduled -> task.run(), delayTicks, periodTicks);
    }

    /**
     * Runs on the thread that owns the player, right away when already there. Skipped once the player is gone.
     */
    public static void player(Plugin plugin, Player player, Runnable task) {
        if (plugin.getServer().isOwnedByCurrentRegion(player)) {
            task.run();
            return;
        }

        player.getScheduler().run(plugin, scheduled -> task.run(), null);
    }

    /**
     * Runs on the thread that owns the player after a delay. Skipped once the player is gone.
     */
    public static void playerLater(Plugin plugin, Player player, Runnable task, long delayTicks) {
        player.getScheduler().runDelayed(plugin, scheduled -> task.run(), null, delayTicks);
    }

    private static boolean classExists(String name) {
        try {
            Class.forName(name, false, Schedulers.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
    }
}
