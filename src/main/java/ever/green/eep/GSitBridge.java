package ever.green.eep;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;

public class GSitBridge implements Listener {

    private final EvergreenEep plugin;
    private final SleepManager sleepManager;

    public GSitBridge(EvergreenEep plugin, SleepManager sleepManager) {
        this.plugin = plugin;
        this.sleepManager = sleepManager;
    }

    @SuppressWarnings("unchecked")
    public void register() {
        try {
            Class<? extends Event> poseEventClass =
                    (Class<? extends Event>) Class.forName("dev.geco.gsit.api.event.PlayerPoseEvent");
            Class<? extends Event> stopPoseEventClass =
                    (Class<? extends Event>) Class.forName("dev.geco.gsit.api.event.PlayerStopPoseEvent");

            Bukkit.getPluginManager().registerEvent(
                    poseEventClass,
                    this,
                    EventPriority.MONITOR,
                    (listener, event) -> {
                        if (poseEventClass.isInstance(event)) handleStartPose(event);
                    },
                    plugin,
                    true
            );

            Bukkit.getPluginManager().registerEvent(
                    stopPoseEventClass,
                    this,
                    EventPriority.MONITOR,
                    (listener, event) -> {
                        if (stopPoseEventClass.isInstance(event)) handleStopPose(event);
                    },
                    plugin,
                    true
            );

            plugin.getLogger().info("Hooked GSit for /eep (/lay) sleeping!");
        } catch (Throwable t) {
            plugin.getLogger().warning("Could not hook GSit: " + t.getMessage());
        }
    }

    private void handleStartPose(Event event) {
        try {
            Object playerObj = event.getClass().getMethod("getPlayer").invoke(event);
            Object poseObj = event.getClass().getMethod("getPose").invoke(event);
            if (!(playerObj instanceof Player player) || poseObj == null) return;

            Object poseType = poseObj.getClass().getMethod("getPoseType").invoke(poseObj);
            if (poseType == null) return;
            String typeName = poseType.toString().toUpperCase();
            if (typeName.equals("LAY") || typeName.equals("LAY_BACK") || typeName.equals("LEGS_UP") || typeName.equals("BELLYFLOP")) {
                sleepManager.markSleeping(player);
            }
        } catch (Throwable t) {
            plugin.getLogger().warning("GSit pose handler error: " + t.getMessage());
        }
    }

    private void handleStopPose(Event event) {
        try {
            Object playerObj = event.getClass().getMethod("getPlayer").invoke(event);
            if (playerObj instanceof Player player) {
                sleepManager.unmarkSleeping(player);
            }
        } catch (Throwable t) {
            plugin.getLogger().warning("GSit stop-pose handler error: " + t.getMessage());
        }
    }
}
