package ever.green.eep;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;

import java.lang.reflect.Method;

public class GSitBridge implements Listener {

    private final EvergreenEep plugin;
    private final SleepManager sleepManager;

    private Method getPoseByPlayerMethod;
    private Method removePoseMethod;
    private Object stopReason;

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

            Class<?> apiClass = Class.forName("dev.geco.gsit.api.GSitAPI");
            Class<?> poseClass = Class.forName("dev.geco.gsit.model.Pose");
            Class<?> stopReasonClass = Class.forName("dev.geco.gsit.model.StopReason");

            this.getPoseByPlayerMethod = apiClass.getMethod("getPoseByPlayer", Player.class);
            this.removePoseMethod = apiClass.getMethod("removePose", poseClass, stopReasonClass);

            Object[] constants = stopReasonClass.getEnumConstants();
            if (constants != null && constants.length > 0) {
                Object chosen = constants[0];
                for (Object c : constants) {
                    String name = c.toString();
                    if (name.equals("PLUGIN") || name.equals("GET_UP")) {
                        chosen = c;
                        if (name.equals("PLUGIN")) break;
                    }
                }
                this.stopReason = chosen;
            }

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

    public void wakeUp(Player player) {
        if (player == null || getPoseByPlayerMethod == null || removePoseMethod == null || stopReason == null) {
            return;
        }
        try {
            Object pose = getPoseByPlayerMethod.invoke(null, player);
            if (pose == null) return;
            Object poseType = pose.getClass().getMethod("getPoseType").invoke(pose);
            if (poseType != null) {
                String typeName = poseType.toString().toUpperCase();
                if (typeName.equals("LAY") || typeName.equals("LAY_BACK") || typeName.equals("LEGS_UP") || typeName.equals("BELLYFLOP")) {
                    removePoseMethod.invoke(null, pose, stopReason);
                }
            }
        } catch (Throwable t) {
            plugin.getLogger().warning("Could not stand up player " + player.getName() + " from GSit pose: " + t.getMessage());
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
