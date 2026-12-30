package ever.green.eep;

import me.clip.placeholderapi.PlaceholderAPI;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Statistic;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.type.Bed;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityTargetLivingEntityEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerBedEnterEvent;
import org.bukkit.event.player.PlayerBedLeaveEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerGameModeChangeEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.world.TimeSkipEvent;
import org.bukkit.metadata.MetadataValue;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.scheduler.BukkitTask;

import java.lang.reflect.Method;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

public class SleepManager implements Listener {

    private static final long NIGHT_START = 12542L;
    private static final long NIGHT_END = 23460L;
    private static final long STORM_NIGHT_START = 12010L;
    private static final long STORM_NIGHT_END = 23991L;

    public record WorldSettings(
            boolean enabled,
            double percentageRequired,
            int minPlayers,
            int skipDelaySeconds,
            boolean resetTimeSinceRest,
            boolean allowSkipRain,
            boolean allowSkipStorm
    ) {}

    private final EvergreenEep plugin;
    private GSitBridge gSitBridge;

    public void setGSitBridge(GSitBridge gSitBridge) {
        this.gSitBridge = gSitBridge;
    }

    private final Map<String, WorldSettings> worldSettings = new HashMap<>();
    private final Map<UUID, Set<UUID>> sleepersByWorld = new ConcurrentHashMap<>();
    private final Map<UUID, BukkitTask> pendingDelayTasks = new ConcurrentHashMap<>();
    private final Map<UUID, BukkitTask> animationTasks = new ConcurrentHashMap<>();
    private static final StackWalker STACK_WALKER = StackWalker.getInstance();
    private BukkitTask recheckTask;

    private int speedMin = 45;
    private int speedMax = 170;
    private String afkPlaceholder = "%jetsantiafkpro_isafk%";
    private String afkPositive = "ᶻᶻᶻ";
    private boolean mobNoTarget = true;
    private boolean allowSkipRain = true;
    private boolean allowSkipStorm = true;

    private String msgPlayersSleeping;
    private String msgPlayersSleepingStorm;
    private String msgNightSkippedTitle;
    private String msgNightSkippedSubtitle;
    private String msgStormBlocked;

    public SleepManager(EvergreenEep plugin) {
        this.plugin = plugin;
    }

    public void startRecheckTask() {
        if (this.recheckTask != null) {
            this.recheckTask.cancel();
        }
        // Periodically re-evaluate active sleeping worlds so dynamic exempt transitions
        // (AFK via PlaceholderAPI, vanish metadata) trigger threshold re-checks promptly.
        this.recheckTask = Bukkit.getScheduler().runTaskTimer(plugin, () -> {
            if (sleepersByWorld.isEmpty()) return;
            for (UUID wid : new ArrayList<>(sleepersByWorld.keySet())) {
                World world = Bukkit.getWorld(wid);
                if (world == null) {
                    sleepersByWorld.remove(wid);
                    BukkitTask pending = pendingDelayTasks.remove(wid);
                    if (pending != null) pending.cancel();
                    continue;
                }
                recheckWorld(world);
            }
        }, 20L, 20L);
    }

    public void cancelActiveSkips() {
        for (BukkitTask t : pendingDelayTasks.values()) t.cancel();
        for (BukkitTask t : animationTasks.values()) t.cancel();
        pendingDelayTasks.clear();
        animationTasks.clear();
        sleepersByWorld.clear();
    }

    public void loadConfig() {
        // Cleanly cancel any pending delay or active smooth skip animation on reload
        cancelActiveSkips();

        worldSettings.clear();
        var cfg = plugin.getConfig();

        int rawMin = cfg.getInt("animation.speed-min", 45);
        int rawMax = cfg.getInt("animation.speed-max", 170);
        if (rawMin <= 0) {
            plugin.getLogger().warning("Invalid animation.speed-min (" + rawMin + "); clamping to 1 to prevent infinite loop.");
            rawMin = 1;
        }
        if (rawMax < rawMin) {
            plugin.getLogger().warning("Invalid animation.speed-max (" + rawMax + " < speed-min " + rawMin + "); clamping to " + rawMin + ".");
            rawMax = rawMin;
        }
        this.speedMin = rawMin;
        this.speedMax = rawMax;

        this.afkPlaceholder = cfg.getString("afk.placeholder", "%jetsantiafkpro_isafk%");
        this.afkPositive = cfg.getString("afk.positive-value", "ᶻᶻᶻ");
        this.mobNoTarget = cfg.getBoolean("mob-no-target", true);
        this.allowSkipRain = cfg.getBoolean("allow-skip-rain", true);
        this.allowSkipStorm = cfg.getBoolean("allow-skip-storm", true);

        this.msgPlayersSleeping = cfg.getString("messages.players-sleeping", "&8» &7%sleeping%/%required% sleeping to skip this night!");
        this.msgPlayersSleepingStorm = cfg.getString("messages.players-sleeping-storm", "&8» &7%sleeping%/%required% sleeping to skip this thunderstorm!");
        this.msgNightSkippedTitle = cfg.getString("messages.night-skipped-title", "&7Night skipped!");
        this.msgNightSkippedSubtitle = cfg.getString("messages.night-skipped-subtitle", "");
        this.msgStormBlocked = cfg.getString("messages.storm-sleep-blocked", "&8» &cYou cannot sleep to skip a thunderstorm!");

        ConfigurationSection worldsSec = cfg.getConfigurationSection("worlds");
        if (worldsSec != null) {
            for (String worldName : worldsSec.getKeys(false)) {
                ConfigurationSection w = worldsSec.getConfigurationSection(worldName);
                if (w == null) continue;
                double pct = Math.max(0.0, w.getDouble("percentage-required", 0.15));
                int minPlayers = Math.max(1, w.getInt("min-players", 1));
                int skipDelay = Math.max(0, w.getInt("skip-delay-seconds", 3));
                boolean worldAllowRain = w.contains("allow-skip-rain")
                        ? w.getBoolean("allow-skip-rain", this.allowSkipRain)
                        : this.allowSkipRain;
                boolean worldAllowStorm = w.contains("allow-skip-storm")
                        ? w.getBoolean("allow-skip-storm", this.allowSkipStorm)
                        : this.allowSkipStorm;
                worldSettings.put(worldName.toLowerCase(Locale.ENGLISH), new WorldSettings(
                        w.getBoolean("enabled", true),
                        pct,
                        minPlayers,
                        skipDelay,
                        w.getBoolean("reset-time-since-rest", true),
                        worldAllowRain,
                        worldAllowStorm
                ));
            }
        }
    }

    public void shutdown() {
        if (this.recheckTask != null) {
            this.recheckTask.cancel();
            this.recheckTask = null;
        }
        cancelActiveSkips();
    }

    public WorldSettings getSettings(World world) {
        if (world == null) return null;
        WorldSettings ws = worldSettings.get(world.getName().toLowerCase(Locale.ENGLISH));
        return (ws != null && ws.enabled()) ? ws : null;
    }

    public boolean isNight(World world) {
        if (world == null) return false;
        long time = world.getTime() % 24000L;
        long start = world.hasStorm() ? STORM_NIGHT_START : NIGHT_START;
        long end = world.hasStorm() ? STORM_NIGHT_END : NIGHT_END;
        return time >= start && time < end;
    }

    public boolean canSleepNow(World world, WorldSettings ws) {
        if (world == null || ws == null) return false;
        if (isNight(world)) return true;
        return ws.allowSkipStorm() && world.isThundering();
    }

    private boolean isExempt(Player player) {
        if (player == null || !player.isOnline()) return true;
        GameMode gm = player.getGameMode();
        if (gm == GameMode.CREATIVE || gm == GameMode.SPECTATOR) return true;
        for (MetadataValue mv : player.getMetadata("vanished")) {
            if (mv.asBoolean()) return true;
        }
        if (afkPlaceholder != null && !afkPlaceholder.isEmpty()
                && Bukkit.getPluginManager().isPluginEnabled("PlaceholderAPI")) {
            try {
                String val = PlaceholderAPI.setPlaceholders(player, afkPlaceholder);
                if (val != null && val.contains(afkPositive)) return true;
            } catch (Throwable ignored) {}
        }
        return false;
    }

    public int getRequiredSleepers(World world, WorldSettings ws) {
        int eligible = 0;
        for (Player p : world.getPlayers()) {
            if (!isExempt(p)) eligible++;
        }
        int calc = (int) Math.ceil(eligible * ws.percentageRequired());
        return Math.max(ws.minPlayers(), calc);
    }

    private Set<UUID> getWorldSleepers(World world) {
        Set<UUID> set = sleepersByWorld.computeIfAbsent(world.getUID(), k -> ConcurrentHashMap.newKeySet());
        // Prune offline / different-world / exempt players
        set.removeIf(uid -> {
            Player p = Bukkit.getPlayer(uid);
            return p == null || !p.isOnline() || !p.getWorld().equals(world) || isExempt(p);
        });
        return set;
    }

    public boolean isPlayerSleeping(Player player) {
        if (player == null) return false;
        Set<UUID> set = sleepersByWorld.get(player.getWorld().getUID());
        return set != null && set.contains(player.getUniqueId());
    }

    public void markSleeping(Player player) {
        if (player == null || isExempt(player)) return;

        World world = player.getWorld();
        WorldSettings ws = getSettings(world);
        if (ws == null) return;
        if (animationTasks.containsKey(world.getUID())) return;

        // Count sleeping during nighttime, or during daytime thunderstorms in worlds where storm-skipping is enabled
        if (!canSleepNow(world, ws)) return;

        Set<UUID> sleepers = getWorldSleepers(world);
        if (!sleepers.add(player.getUniqueId())) return;

        int count = sleepers.size();
        int required = getRequiredSleepers(world, ws);

        boolean daytimeStorm = !isNight(world) && world.isThundering();
        String template = daytimeStorm ? msgPlayersSleepingStorm : msgPlayersSleeping;
        if (template != null && !template.isEmpty()) {
            Component msg = EvergreenEep.color(template
                    .replace("%sleeping%", String.valueOf(count))
                    .replace("%required%", String.valueOf(required))
                    .replace("%player%", player.getName()));
            for (Player wp : world.getPlayers()) {
                wp.sendMessage(msg);
            }
        }

        if (count >= required) {
            scheduleSkip(world, ws);
        }
    }

    public void unmarkSleeping(Player player) {
        if (player == null) return;
        UUID pid = player.getUniqueId();
        for (Map.Entry<UUID, Set<UUID>> entry : sleepersByWorld.entrySet()) {
            if (entry.getValue().remove(pid)) {
                World world = Bukkit.getWorld(entry.getKey());
                if (world != null) {
                    recheckWorld(world);
                }
            }
        }
    }

    private void recheckWorld(World world) {
        if (world == null) return;
        UUID wid = world.getUID();
        if (animationTasks.containsKey(wid)) return;

        WorldSettings ws = getSettings(world);
        if (ws == null || !canSleepNow(world, ws)) {
            BukkitTask pending = pendingDelayTasks.remove(wid);
            if (pending != null) pending.cancel();
            sleepersByWorld.remove(wid);
            return;
        }

        Set<UUID> sleepers = getWorldSleepers(world);
        if (sleepers.isEmpty()) {
            BukkitTask pending = pendingDelayTasks.remove(wid);
            if (pending != null) pending.cancel();
            return;
        }

        int required = getRequiredSleepers(world, ws);
        if (sleepers.size() >= required) {
            scheduleSkip(world, ws);
        } else {
            BukkitTask pending = pendingDelayTasks.remove(wid);
            if (pending != null) pending.cancel();
        }
    }

    private void scheduleSkip(World world, WorldSettings ws) {
        UUID wid = world.getUID();
        if (pendingDelayTasks.containsKey(wid) || animationTasks.containsKey(wid)) return;

        long delayTicks = Math.max(0L, ws.skipDelaySeconds() * 20L);
        BukkitTask task = Bukkit.getScheduler().runTaskLater(plugin, () -> {
            pendingDelayTasks.remove(wid);
            if (!canSleepNow(world, ws)) return;
            Set<UUID> sleepers = getWorldSleepers(world);
            if (sleepers.isEmpty() || sleepers.size() < getRequiredSleepers(world, ws)) return;
            startNightSkipAnimation(world, ws, new ArrayList<>(sleepers));
        }, delayTicks);
        pendingDelayTasks.put(wid, task);
    }

    private void finishWeatherAfterSkip(World world, WorldSettings ws, boolean wasStorm, boolean wasThundering, int weatherDuration, int thunderDuration) {
        if (wasThundering) {
            if (ws.allowSkipStorm()) {
                world.setThundering(false);
                world.setStorm(false);
            } else {
                world.setStorm(true);
                world.setWeatherDuration(Math.max(weatherDuration, 200));
                world.setThundering(true);
                world.setThunderDuration(Math.max(thunderDuration, 200));
            }
        } else if (wasStorm) {
            if (ws.allowSkipRain()) {
                world.setStorm(false);
                world.setThundering(false);
            } else {
                world.setStorm(true);
                world.setWeatherDuration(Math.max(weatherDuration, 200));
            }
        }
    }

    private void wakeWorldSleepers(World world, WorldSettings ws, List<UUID> participatingSleepers) {
        UUID wid = world.getUID();
        if (ws.resetTimeSinceRest()) {
            for (UUID uid : participatingSleepers) {
                Player p = Bukkit.getPlayer(uid);
                if (p != null && p.isOnline()) {
                    p.setStatistic(Statistic.TIME_SINCE_REST, 0);
                }
            }
        }

        Title title = Title.title(
                EvergreenEep.color(msgNightSkippedTitle),
                EvergreenEep.color(msgNightSkippedSubtitle),
                Title.Times.times(Duration.ofMillis(250), Duration.ofMillis(1200), Duration.ofMillis(400))
        );
        Set<UUID> toWake = new HashSet<>(participatingSleepers);
        Set<UUID> currentSleepers = sleepersByWorld.get(wid);
        if (currentSleepers != null) toWake.addAll(currentSleepers);

        for (Player wp : world.getPlayers()) {
            if (wp.isSleeping()) wp.wakeup(false);
            if (gSitBridge != null && toWake.contains(wp.getUniqueId())) {
                gSitBridge.wakeUp(wp);
            }
            if (msgNightSkippedTitle != null && !msgNightSkippedTitle.isEmpty()) {
                wp.showTitle(title);
            }
        }
    }

    private void startNightSkipAnimation(World world, WorldSettings ws, List<UUID> participatingSleepers) {
        UUID wid = world.getUID();
        if (animationTasks.containsKey(wid)) return;

        // Snapshot weather state so rain/thunderstorm skipping respects per-world config cleanly
        final boolean wasStorm = world.hasStorm();
        final boolean wasThundering = world.isThundering();
        final int weatherDuration = world.getWeatherDuration();
        final int thunderDuration = world.getThunderDuration();

        // Daytime thunderstorm skip in worlds with allow-skip-storm: true — clear the storm and wake sleepers
        if (!isNight(world) && wasThundering && ws.allowSkipStorm()) {
            finishWeatherAfterSkip(world, ws, wasStorm, wasThundering, weatherDuration, thunderDuration);
            wakeWorldSleepers(world, ws, participatingSleepers);
            sleepersByWorld.remove(wid);
            return;
        }

        // Support smooth animation during storm-night ticks (12010..12541) without instant snapping
        final long startTime = world.getTime() % 24000L;
        final long nightStart = (wasStorm || (startTime >= STORM_NIGHT_START && startTime < NIGHT_START))
                ? STORM_NIGHT_START
                : NIGHT_START;

        int eligible = 0;
        for (Player p : world.getPlayers()) {
            if (!isExempt(p)) eligible++;
        }
        double ratio = eligible > 0 ? Math.min(1.0, (double) participatingSleepers.size() / eligible) : 1.0;
        final long safeMin = Math.max(1L, speedMin);
        final long safeMax = Math.max(safeMin, speedMax);
        final long ticksPerStep = Math.max(1L, Math.round(safeMin + (safeMax - safeMin) * ratio));

        BukkitTask anim = new BukkitRunnable() {
            @Override
            public void run() {
                long cur = world.getTime() % 24000L;
                if (cur < nightStart || cur + ticksPerStep >= 24000L) {
                    world.setTime(0L);
                    finishWeatherAfterSkip(world, ws, wasStorm, wasThundering, weatherDuration, thunderDuration);
                    wakeWorldSleepers(world, ws, participatingSleepers);

                    sleepersByWorld.remove(wid);
                    animationTasks.remove(wid);
                    cancel();
                    return;
                }
                world.setTime(cur + ticksPerStep);
            }
        }.runTaskTimer(plugin, 0L, 1L);

        animationTasks.put(wid, anim);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBedEnter(PlayerBedEnterEvent event) {
        Player player = event.getPlayer();
        World world = player.getWorld();
        WorldSettings ws = getSettings(world);
        if (ws == null) return;

        // Block daytime thunderstorm sleeping in worlds where thunderstorm skipping is disabled (e.g. Nest)
        if (!ws.allowSkipStorm() && !isNight(world) && world.isThundering()) {
            event.setCancelled(true);
            if (msgStormBlocked != null && !msgStormBlocked.isEmpty()) {
                player.sendMessage(EvergreenEep.color(msgStormBlocked));
            }
            return;
        }

        if (event.getBedEnterResult() == PlayerBedEnterEvent.BedEnterResult.OK) {
            markSleeping(player);
        }
    }

    /**
     * Workaround for UniverseSpigot 26.3-dev bug where LivingEntity.tick()'s checkBedExists()
     * rejects STRAW_BED on the very next tick after entering, ejecting the player and shattering
     * the straw bed. Cancels ONLY the bogus tick-based checkBedExists() wake-up while both halves
     * of the STRAW_BED are still intact and the player is alive & not spectating. Legitimate exits
     * (Leave Bed button, morning/night-skip wakeup, taking damage, dying, or breaking the bed)
     * continue to work normally.
     */
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onStrawBedFalseWakeup(PlayerBedLeaveEvent event) {
        Block bed = event.getBed();
        if (bed == null || !"STRAW_BED".equals(bed.getType().name())) return;

        Player player = event.getPlayer();
        if (!player.isOnline() || player.isDead() || player.getGameMode() == GameMode.SPECTATOR) return;
        if (!isStrawBedIntact(bed)) return;

        if (isLivingEntityTickBedCheck()) {
            event.setCancelled(true);
        }
    }

    private static boolean isStrawBedIntact(Block bed) {
        BlockData data = bed.getBlockData();
        if (data instanceof Bed bedData) {
            BlockFace dir = bedData.getPart() == Bed.Part.HEAD
                    ? bedData.getFacing().getOppositeFace()
                    : bedData.getFacing();
            return "STRAW_BED".equals(bed.getRelative(dir).getType().name());
        }
        // Fallback if CraftBlockData for STRAW_BED does not implement Bed
        for (BlockFace face : new BlockFace[]{BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST}) {
            if ("STRAW_BED".equals(bed.getRelative(face).getType().name())) {
                return true;
            }
        }
        return false;
    }

    private static boolean isLivingEntityTickBedCheck() {
        return STACK_WALKER.walk(frames -> {
            boolean sawStopSleeping = false;
            boolean sawLivingTick = false;
            int checked = 0;
            for (StackWalker.StackFrame f : (Iterable<StackWalker.StackFrame>) frames::iterator) {
                if (++checked > 20) break;
                String cls = f.getClassName();
                String m = f.getMethodName();
                if (m.equals("hurtServer") || m.equals("die") || m.equals("handlePlayerCommand") || m.equals("wakeup")) {
                    return false;
                }
                if (m.equals("stopSleeping") && (cls.endsWith(".Player") || cls.endsWith(".LivingEntity"))) {
                    sawStopSleeping = true;
                } else if (m.equals("tick") && cls.endsWith(".LivingEntity")) {
                    sawLivingTick = true;
                    break;
                }
            }
            return sawStopSleeping && sawLivingTick;
        });
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBedLeave(PlayerBedLeaveEvent event) {
        unmarkSleeping(event.getPlayer());
    }

    private static volatile Method timeSkipReasonMethod;
    private static volatile boolean timeSkipReasonResolved = false;

    private static String getTimeSkipReasonName(TimeSkipEvent event) {
        if (!timeSkipReasonResolved) {
            for (String candidate : new String[]{"getSkipReason", "getReason"}) {
                try {
                    timeSkipReasonMethod = event.getClass().getMethod(candidate);
                    break;
                } catch (NoSuchMethodException ignored) {}
            }
            timeSkipReasonResolved = true;
        }
        Method m = timeSkipReasonMethod;
        if (m == null) return null;
        try {
            Object reason = m.invoke(event);
            return reason != null ? reason.toString() : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onVanillaTimeSkip(TimeSkipEvent event) {
        if (!"NIGHT_SKIP".equalsIgnoreCase(getTimeSkipReasonName(event))) return;
        if (getSettings(event.getWorld()) != null) {
            // Always cancel vanilla NIGHT_SKIP in managed worlds (including during our smooth skip animation)
            // so vanilla never double-skips a full day or clears storms early.
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onMobTarget(EntityTargetLivingEntityEvent event) {
        if (!mobNoTarget) return;
        if (event.getTarget() instanceof Player p && isPlayerSleeping(p)) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        World world = player.getWorld();
        unmarkSleeping(player);
        // Re-check next tick once the player is fully removed from world.getPlayers()
        Bukkit.getScheduler().runTask(plugin, () -> recheckWorld(world));
    }

    @EventHandler
    public void onWorldChange(PlayerChangedWorldEvent event) {
        Player player = event.getPlayer();
        unmarkSleeping(player);
        recheckWorld(event.getFrom());
        recheckWorld(player.getWorld());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onGameModeChange(PlayerGameModeChangeEvent event) {
        Player player = event.getPlayer();
        GameMode nextMode = event.getNewGameMode();
        if (nextMode == GameMode.CREATIVE || nextMode == GameMode.SPECTATOR) {
            unmarkSleeping(player);
        }
        // Re-check next tick once player.getGameMode() reflects the new mode
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (!player.isOnline()) return;
            if (isExempt(player)) {
                unmarkSleeping(player);
            }
            recheckWorld(player.getWorld());
        });
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent event) {
        Player player = event.getEntity();
        unmarkSleeping(player);
        recheckWorld(player.getWorld());
    }
}
