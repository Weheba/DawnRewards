package net.inpvp.dawnrewards.config;

import de.exlll.configlib.Comment;
import de.exlll.configlib.Configuration;
import de.exlll.configlib.PostProcess;
import lombok.NoArgsConstructor;
import net.inpvp.dawnrewards.util.Text;
import net.kyori.adventure.text.Component;
import org.jspecify.annotations.NullMarked;

@NullMarked
@NoArgsConstructor
@Configuration
public class Messages {

    private static final String OLD_NOT_ON_DAWN = "<gray>You must be playing through the <#F97316>Dawn Client</#F97316> to claim rewards.";
    private static final String OLD_NOT_ON_SERVER = "<gray>Join with the server's domain, not its IP address, then try again in a minute.";

    @Comment("Prepended to every message below")
    private String prefix = "<#F97316><bold>DAWN</bold></#F97316> <dark_gray>»</dark_gray> ";

    @Comment("{time} is formatted like 1d2h3m4s")
    private String claimed = "<gray>You claimed the day <#F97316>{day}</#F97316> reward.";
    private String notOnDawn = "<gray>Dawn doesn't see you playing. Start Minecraft with the <#F97316>Dawn Client</#F97316>, signed in to Dawn with this Minecraft account, to claim rewards.";
    private String dawnSessionMissing = "<gray>Dawn can't see your game right now. Make sure you're signed in to Dawn with this Minecraft account, then try again in a minute.";
    private String dawnUnconfirmed = "<gray>Dawn can't check claims right now, and this server can't see that you're playing on Dawn. Please try again later.";
    private String onCooldown = "<gray>Your next reward is ready in <#F97316>{time}</#F97316>.";
    private String offlineUuid = "<gray>This server doesn't use your Microsoft account's UUID, so you can't claim rewards here.";
    private String notOnServer = "<gray>Join with the server's domain, not its IP address, and turn off Hide Location in Dawn's Social settings. Then try again in a minute.";
    private String notReportedYet = "<gray>Dawn has only just learned that you're playing here. Stay on the server and claim again in a minute.";
    private String deviceAlreadyUsed = "<gray>Another account already claimed rewards here from this device or network.";
    private String deviceUnavailable = "<gray>Dawn couldn't check your connection. Restart Minecraft, then try again in two minutes.";
    private String claimsBusy = "<gray>Too many players are claiming right now, please try again in a moment.";
    private String claimFailed = "<red>Your reward could not be claimed, please try again shortly.";
    private String claimUnconfirmed = "<red>Your reward was not handed out, because this server's database didn't answer. Please try again in a moment. If you still don't get it, tell the staff of this server.";
    private String rewardIncomplete = "<red>You claimed the day {day} reward, but part of it could not be handed out. Please tell the staff of this server.";
    private String rewardReady = "<gray>Your daily reward is ready, use <#F97316>/dawn</#F97316> to claim it.";

    // Servers keep the texts they have on disk, so untouched texts of older versions have to be replaced here.
    @PostProcess
    private void replaceOldDefaults() {
        if (notOnDawn.equals(OLD_NOT_ON_DAWN)) {
            notOnDawn = new Messages().notOnDawn;
        }
        if (notOnServer.equals(OLD_NOT_ON_SERVER)) {
            notOnServer = new Messages().notOnServer;
        }
    }

    public Component claimed(int day) {
        return prefixed(claimed.replace("{day}", String.valueOf(day)));
    }

    public Component notOnDawn() {
        return prefixed(notOnDawn);
    }

    public Component dawnSessionMissing() {
        return prefixed(dawnSessionMissing);
    }

    public Component dawnUnconfirmed() {
        return prefixed(dawnUnconfirmed);
    }

    public Component onCooldown(String time) {
        return prefixed(onCooldown.replace("{time}", time));
    }

    public Component offlineUuid() {
        return prefixed(offlineUuid);
    }

    public Component notOnServer() {
        return prefixed(notOnServer);
    }

    public Component notReportedYet() {
        return prefixed(notReportedYet);
    }

    public Component deviceAlreadyUsed() {
        return prefixed(deviceAlreadyUsed);
    }

    public Component deviceUnavailable() {
        return prefixed(deviceUnavailable);
    }

    public Component claimsBusy() {
        return prefixed(claimsBusy);
    }

    public Component claimFailed() {
        return prefixed(claimFailed);
    }

    public Component claimUnconfirmed() {
        return prefixed(claimUnconfirmed);
    }

    public Component rewardIncomplete(int day) {
        return prefixed(rewardIncomplete.replace("{day}", String.valueOf(day)));
    }

    public Component rewardReady() {
        return prefixed(rewardReady);
    }

    public Component prefixed(String message) {
        return Text.parse(prefix + message);
    }
}
