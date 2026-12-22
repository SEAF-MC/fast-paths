package com.github.fastpaths.manager;

import com.github.fastpaths.FastPathsPlugin;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.entity.Player;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitTask;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Tracks which players are on dirt paths and gives them the speed effect and step height boost.
 * Main thread only.
 */
public class PathManager {

    // Vanilla player base step height is 0.6.
    // Adding 0.4 sets total step height to exactly 1.0, enabling stepping up between path blocks
    // (height difference of 1.0) without jumping, while preventing step-up onto full 1.0625 blocks.
    private static final double STEP_HEIGHT_BOOST = 0.4;

    private static final double PATH_BLOCK_HEIGHT = 15.0 / 16.0;
    private static final double HEIGHT_TOLERANCE = 1.0E-3;

    private static final long HEARTBEAT_TICKS = 5L;
    private static final int GRACE_PERIOD_TICKS = 20;

    // Every (re)application is sent to the client and marks the speed attribute for broadcast to everyone
    // nearby, so the effect is only renewed when it runs low. The threshold must cover the grace period
    // plus one heartbeat, otherwise speed could run out before the grace period does.
    private static final int EFFECT_DURATION_TICKS = 60;
    private static final int EFFECT_RENEW_TICKS = GRACE_PERIOD_TICKS + (int) HEARTBEAT_TICKS;

    private final FastPathsPlugin plugin;
    private final NamespacedKey stepKey;
    private final AttributeModifier stepModifier;

    // Players on a path, or within the grace period after leaving one. Concurrent because applying an effect
    // fires events, and another plugin's handler may teleport or kick a player while the heartbeat iterates.
    private final Map<UUID, Walker> walkers = new ConcurrentHashMap<>();

    private PotionEffect pathEffect; // null when path-speed is 0
    private BukkitTask heartbeatTask;

    private static final class Walker {
        private final Player player;
        private boolean onPath;
        private int graceEndTick;

        private Walker(Player player) {
            this.player = player;
        }
    }

    public PathManager(FastPathsPlugin plugin) {
        this.plugin = plugin;
        this.stepKey = new NamespacedKey(plugin, "path_step");
        this.stepModifier = new AttributeModifier(stepKey, STEP_HEIGHT_BOOST, AttributeModifier.Operation.ADD_NUMBER);
    }

    public void start() {
        plugin.getServer().getOnlinePlayers().forEach(this::removeStepHeight);
        reload();
        heartbeatTask = plugin.getServer().getScheduler()
                .runTaskTimer(plugin, this::tickHeartbeat, HEARTBEAT_TICKS, HEARTBEAT_TICKS);
    }

    public void stop() {
        if (heartbeatTask != null) {
            heartbeatTask.cancel();
            heartbeatTask = null;
        }
        walkers.values().forEach(walker -> clear(walker.player));
    }

    /** Re-reads the plugin config and re-evaluates every online player against it. */
    public void reload() {
        int pathSpeed = plugin.getPluginConfig().getPathSpeed();
        pathEffect = pathSpeed <= 0 ? null : new PotionEffect(
                PotionEffectType.SPEED,
                EFFECT_DURATION_TICKS,
                pathSpeed - 1,
                false,
                false,
                false
        );
        for (Player player : plugin.getServer().getOnlinePlayers()) {
            clear(player);
            update(player);
        }
    }

    public void handleJoin(Player player) {
        // Older versions saved the modifier with the player, so a crash could leave it behind for good.
        removeStepHeight(player);
        updateNextTick(player);
    }

    /** Re-evaluates the player once the event being handled has taken effect. */
    public void updateNextTick(Player player) {
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            if (player.isConnected()) {
                update(player);
            }
        });
    }

    private void update(Player player) {
        update(player, player.getWorld(), player.getX(), player.getY(), player.getZ());
    }

    public void update(Player player, Location location) {
        update(player, location.getWorld(), location.getX(), location.getY(), location.getZ());
    }

    private void update(Player player, World world, double x, double y, double z) {
        UUID uuid = player.getUniqueId();
        Walker walker = walkers.get(uuid);

        if (player.getGameMode() == GameMode.SPECTATOR || player.isInsideVehicle()) {
            if (walker != null) {
                clear(player);
            }
            return;
        }

        if (isOnPath(player, world, x, y, z)) {
            if (walker == null) {
                walker = new Walker(player);
                walkers.put(uuid, walker);
            }
            if (!walker.onPath) {
                walker.onPath = true;
                applyStepHeight(player);
                applySpeedEffect(player);
            }
        } else if (walker != null && walker.onPath) {
            // Step height is removed immediately so players cannot step up onto non-path blocks.
            // Speed gets a grace period so transitions / 1-block differences aren't choppy.
            walker.onPath = false;
            walker.graceEndTick = plugin.getServer().getCurrentTick() + GRACE_PERIOD_TICKS;
            removeStepHeight(player);
        }
    }

    /** Stops tracking the player and immediately takes away anything this plugin gave them. */
    public void clear(Player player) {
        Walker walker = walkers.remove(player.getUniqueId());
        if (walker != null) {
            walker.onPath = false;
            removeStepHeight(player);
            removeSpeedEffect(player);
        }
    }

    public List<Player> getPlayersOnPath() {
        return walkers.values().stream().filter(walker -> walker.onPath).map(walker -> walker.player).toList();
    }

    private void tickHeartbeat() {
        if (walkers.isEmpty()) return;

        int now = plugin.getServer().getCurrentTick();
        for (Walker walker : walkers.values()) {
            if (walker.onPath) {
                // Catches changes that involve no movement, e.g. the path being broken or a game mode switch
                update(walker.player);
                if (walker.onPath) {
                    applySpeedEffect(walker.player);
                }
            } else if (now >= walker.graceEndTick) {
                clear(walker.player);
            }
        }
    }

    private static boolean isOnPath(Player player, World world, double x, double y, double z) {
        int blockX = (int) Math.floor(x);
        int blockY = (int) Math.floor(y);
        int blockZ = (int) Math.floor(z);

        // 1. Block at the player's feet (the top of a dirt path is at Y + 0.9375)
        Material feet = world.getType(blockX, blockY, blockZ);
        if (feet == Material.DIRT_PATH) return true;

        // 2. Block 0.5 below the feet, for carpets and other thin blocks on top of a path
        int belowY = (int) Math.floor(y - 0.5);
        if (belowY != blockY) {
            return world.getType(blockX, belowY, blockZ) == Material.DIRT_PATH;
        }

        // 3. Standing at path height with nothing solid under the player's centre: they may be held up by the edge
        //    of a neighbouring path. This happens during every step up, and dropping the boost there would make
        //    consecutive steps choppy.
        if (Math.abs(y - blockY - PATH_BLOCK_HEIGHT) > HEIGHT_TOLERANCE || feet.isSolid()) return false;

        double halfWidth = player.getWidth() / 2;
        int maxX = (int) Math.floor(x + halfWidth);
        int maxZ = (int) Math.floor(z + halfWidth);
        for (int nearX = (int) Math.floor(x - halfWidth); nearX <= maxX; nearX++) {
            for (int nearZ = (int) Math.floor(z - halfWidth); nearZ <= maxZ; nearZ++) {
                if (world.getType(nearX, blockY, nearZ) == Material.DIRT_PATH) return true;
            }
        }
        return false;
    }

    private void applyStepHeight(Player player) {
        if (!plugin.getPluginConfig().isPathSteps()) return;

        AttributeInstance stepHeight = player.getAttribute(Attribute.STEP_HEIGHT);
        if (stepHeight != null && stepHeight.getModifier(stepKey) == null) {
            // Transient: never written to the player's save file
            stepHeight.addTransientModifier(stepModifier);
        }
    }

    private void removeStepHeight(Player player) {
        AttributeInstance stepHeight = player.getAttribute(Attribute.STEP_HEIGHT);
        if (stepHeight != null) {
            stepHeight.removeModifier(stepKey);
        }
    }

    private void applySpeedEffect(Player player) {
        if (pathEffect == null) return;

        // Leave it alone if the player already has equal or better speed that isn't about to run out,
        // whether that is our own effect or a potion or beacon.
        PotionEffect current = player.getPotionEffect(PotionEffectType.SPEED);
        if (current != null
                && current.getAmplifier() >= pathEffect.getAmplifier()
                && (current.isInfinite() || current.getDuration() > EFFECT_RENEW_TICKS)) {
            return;
        }
        player.addPotionEffect(pathEffect);
    }

    private void removeSpeedEffect(Player player) {
        PotionEffect current = player.getPotionEffect(PotionEffectType.SPEED);
        if (current == null || !isPathEffect(current)) return;

        player.removePotionEffect(PotionEffectType.SPEED);

        // A weaker but longer potion is kept hidden underneath ours and was removed along with it, so give it back
        for (PotionEffect hidden = current.getHiddenPotionEffect(); hidden != null; hidden = hidden.getHiddenPotionEffect()) {
            if (!isPathEffect(hidden)) {
                player.addPotionEffect(hidden);
            }
        }
    }

    /** Potions and beacons show particles or an icon and usually last longer, so they never match. */
    private static boolean isPathEffect(PotionEffect effect) {
        return !effect.isInfinite()
                && effect.getDuration() <= EFFECT_DURATION_TICKS
                && !effect.isAmbient()
                && !effect.hasParticles()
                && !effect.hasIcon();
    }
}
