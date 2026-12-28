package ever.green.eep;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.java.JavaPlugin;
import org.jetbrains.annotations.NotNull;

import java.util.Collections;
import java.util.List;

public final class EvergreenEep extends JavaPlugin {

    private static final LegacyComponentSerializer LEGACY_HEX =
            LegacyComponentSerializer.builder().character('&').hexColors().build();

    private SleepManager sleepManager;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        this.sleepManager = new SleepManager(this);
        this.sleepManager.loadConfig();
        this.sleepManager.startRecheckTask();

        getServer().getPluginManager().registerEvents(this.sleepManager, this);

        if (getServer().getPluginManager().getPlugin("GSit") != null) {
            GSitBridge bridge = new GSitBridge(this, this.sleepManager);
            bridge.register();
            this.sleepManager.setGSitBridge(bridge);
        } else {
            getLogger().info("GSit not found; running in bed-only mode.");
        }

        getLogger().info("EvergreenEep enabled!");
    }

    @Override
    public void onDisable() {
        if (this.sleepManager != null) {
            this.sleepManager.shutdown();
        }
    }

    public static Component color(String raw) {
        if (raw == null || raw.isEmpty()) return Component.empty();
        return LEGACY_HEX.deserialize(raw.replace('§', '&'));
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command command, @NotNull String label, @NotNull String[] args) {
        if (command.getName().equalsIgnoreCase("honkshoo")) {
            if (sender instanceof org.bukkit.entity.Player player) {
                player.performCommand("lay");
            } else {
                sender.sendMessage(color("&8» &cOnly players can use this command!"));
            }
            return true;
        }
        if (args.length > 0 && args[0].equalsIgnoreCase("reload")) {
            reloadConfig();
            sleepManager.loadConfig();
            sender.sendMessage(color("&8» &#48ab76EvergreenEep config reloaded!"));
            return true;
        }
        sender.sendMessage(color("&8» &#7db597Usage: &f/evergreeneep reload"));
        return true;
    }

    @Override
    public List<String> onTabComplete(@NotNull CommandSender sender, @NotNull Command command, @NotNull String alias, @NotNull String[] args) {
        if (command.getName().equalsIgnoreCase("honkshoo")) return Collections.emptyList();
        if (args.length == 1) return List.of("reload");
        return Collections.emptyList();
    }
}
