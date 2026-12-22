package com.github.fastpaths;

import com.destroystokyo.paper.event.player.PlayerPostRespawnEvent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Vehicle;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityPotionEffectEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.vehicle.VehicleEnterEvent;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import org.mockbukkit.mockbukkit.world.WorldMock;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Drives the real plugin through server events. The world is flat grass with its surface at y=5;
 * paths replace grass blocks, so a player standing on one has their feet at 4.9375.
 */
class FastPathsTest {

    private static final int GROUND = 4;
    private static final double ON_GRASS = GROUND + 1;
    private static final double ON_PATH = GROUND + 0.9375;
    private static final NamespacedKey STEP_KEY = new NamespacedKey("fastpaths", "path_step");

    private ServerMock server;
    private WorldMock world;
    private FastPathsPlugin plugin;
    private PlayerMock player;

    @BeforeEach
    void setUp() {
        server = MockBukkit.mock();
        world = new WorldMock(Material.GRASS_BLOCK, GROUND);
        server.addWorld(world);
        plugin = MockBukkit.load(FastPathsPlugin.class);
        player = new TestPlayer(server);
        server.addPlayer(player);
        player.setGameMode(GameMode.SURVIVAL);
        player.teleport(at(0.5, ON_GRASS));
        server.getScheduler().performTicks(1);
    }

    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
    }

    // --- Core behaviour ---

    @Test
    void walkingOntoPathGivesSpeedAndStepHeight() {
        assertFalse(hasSpeed());
        assertFalse(hasStep());

        walkOntoPath(1);

        assertEquals(1, player.getPotionEffect(PotionEffectType.SPEED).getAmplifier());
        assertEquals(1.0, player.getAttribute(Attribute.STEP_HEIGHT).getValue(), 1e-9);
    }

    @Test
    void leavingPathDropsStepAtOnceAndSpeedAfterGracePeriod() {
        walkOntoPath(1);
        move(at(2.5, ON_GRASS));

        assertFalse(hasStep());
        server.getScheduler().performTicks(15);
        assertTrue(hasSpeed(), "speed must survive the one second grace period");
        server.getScheduler().performTicks(10);
        assertFalse(hasSpeed());
    }

    @Test
    void speedNeverLapsesWhileStandingOnPath() {
        walkOntoPath(1);
        for (int tick = 0; tick < 400; tick++) {
            server.getScheduler().performTicks(1);
            assertTrue(hasSpeed(), "speed lapsed at tick " + tick);
        }
    }

    @Test
    void breakingThePathUnderneathIsNoticedWithoutMoving() {
        walkOntoPath(1);
        world.getBlockAt(1, GROUND, 0).setType(Material.DIRT);
        server.getScheduler().performTicks(6);
        assertFalse(hasStep());
        server.getScheduler().performTicks(30);
        assertFalse(hasSpeed());
    }

    @Test
    void carpetOnPathStillCounts() {
        world.getBlockAt(1, GROUND, 0).setType(Material.DIRT_PATH);
        world.getBlockAt(1, GROUND + 1, 0).setType(Material.WHITE_CARPET);
        move(at(1.5, GROUND + 1.0625));
        assertTrue(hasStep());
    }

    @Test
    void landingOnCarpetedPathIsDetected() {
        world.getBlockAt(1, GROUND, 0).setType(Material.DIRT_PATH);
        world.getBlockAt(1, GROUND + 1, 0).setType(Material.WHITE_CARPET);
        move(at(1.5, GROUND + 1.9));
        assertFalse(hasStep());
        move(at(1.5, GROUND + 1.0625));
        assertTrue(hasStep());
    }

    @Test
    void steppingUpKeepsStepHeightWhileOverhangingTheNextPath() {
        // Stairs of paths along x: the client steps up as soon as the hitbox touches the next
        // block, while the player's centre is still over the lower one.
        world.getBlockAt(2, GROUND + 1, 0).setType(Material.DIRT_PATH);
        walkOntoPath(1);
        move(at(1.75, ON_PATH + 1));
        assertTrue(hasStep(), "step height must not flicker in the middle of a step up");
    }

    @Test
    void farmlandBesidePathIsNotPath() {
        world.getBlockAt(1, GROUND, 0).setType(Material.DIRT_PATH);
        world.getBlockAt(2, GROUND, 0).setType(Material.FARMLAND);
        move(at(2.1, ON_PATH));
        assertFalse(hasStep());
    }

    // --- Not interfering with other speed sources ---

    @Test
    void infiniteSpeedFromElsewhereSurvives() {
        player.addPotionEffect(new PotionEffect(PotionEffectType.SPEED, PotionEffect.INFINITE_DURATION, 3));
        walkOntoPath(1);
        enterVehicle();
        assertTrue(hasSpeed());
        assertTrue(player.getPotionEffect(PotionEffectType.SPEED).isInfinite());
    }

    @Test
    void weakerBrewedPotionIsRestoredAfterPath() {
        player.addPotionEffect(new PotionEffect(PotionEffectType.SPEED, 3600, 0));
        walkOntoPath(1);
        assertEquals(1, player.getPotionEffect(PotionEffectType.SPEED).getAmplifier());

        enterVehicle();

        PotionEffect speed = player.getPotionEffect(PotionEffectType.SPEED);
        assertNotNull(speed, "the brewed potion was deleted along with the path speed");
        assertEquals(0, speed.getAmplifier());
        assertTrue(speed.getDuration() > 3500);
    }

    @Test
    void weakerInfiniteEffectIsRestoredAfterGracePeriod() {
        player.addPotionEffect(new PotionEffect(PotionEffectType.SPEED, PotionEffect.INFINITE_DURATION, 0));
        walkOntoPath(1);
        server.getScheduler().performTicks(100);
        move(at(2.5, ON_GRASS));
        server.getScheduler().performTicks(30);

        PotionEffect speed = player.getPotionEffect(PotionEffectType.SPEED);
        assertNotNull(speed);
        assertEquals(0, speed.getAmplifier());
        assertTrue(speed.isInfinite());
    }

    @Test
    void strongerPotionIsNotReplaced() {
        player.addPotionEffect(new PotionEffect(PotionEffectType.SPEED, 3600, 4));
        walkOntoPath(1);
        server.getScheduler().performTicks(100);
        assertEquals(4, player.getPotionEffect(PotionEffectType.SPEED).getAmplifier());
        enterVehicle();
        assertEquals(4, player.getPotionEffect(PotionEffectType.SPEED).getAmplifier());
    }

    @Test
    void expiringPotionIsLeftAloneWhenNeverOnPath() {
        player.addPotionEffect(new PotionEffect(PotionEffectType.SPEED, 45, 0));
        enterVehicle();
        assertTrue(hasSpeed());
    }

    // --- State clean-up ---

    @Test
    void enteringVehicleClearsBoth() {
        walkOntoPath(1);
        enterVehicle();
        assertFalse(hasStep());
        assertFalse(hasSpeed());
    }

    @Test
    void switchingToSpectatorClearsWithoutMoving() {
        walkOntoPath(1);
        player.setGameMode(GameMode.SPECTATOR);
        server.getScheduler().performTicks(6);
        assertFalse(hasStep());
        assertFalse(hasSpeed());
    }

    @Test
    void reloadDoesNotAffectSpectators() {
        world.getBlockAt(0, GROUND, 0).setType(Material.DIRT_PATH);
        player.setGameMode(GameMode.SPECTATOR);
        assertTrue(server.dispatchCommand(server.getConsoleSender(), "fastpath reload"));
        assertFalse(hasStep());
        assertFalse(hasSpeed());
    }

    @Test
    void stepModifierLeftBehindByCrashIsRemovedOnJoin() {
        player.disconnect();
        AttributeInstance step = player.getAttribute(Attribute.STEP_HEIGHT);
        step.addModifier(new AttributeModifier(STEP_KEY, 0.4, AttributeModifier.Operation.ADD_NUMBER));
        player.reconnect();
        server.getScheduler().performTicks(2);
        assertFalse(hasStep());
    }

    @Test
    void joiningWhileOnPathWorksWithoutMoving() {
        world.getBlockAt(0, GROUND, 0).setType(Material.DIRT_PATH);
        player.setLocation(at(0.5, ON_PATH));
        player.disconnect();
        player.reconnect();
        server.getScheduler().performTicks(2);
        assertTrue(hasStep());
        assertTrue(hasSpeed());
    }

    @Test
    void respawningClearsAndRechecks() {
        walkOntoPath(1);
        player.setLocation(at(0.5, ON_GRASS));
        new PlayerPostRespawnEvent(player, player.getLocation(), false, false, false, PlayerRespawnEvent.RespawnReason.DEATH).callEvent();
        assertFalse(hasStep());
        assertFalse(hasSpeed());
        server.getScheduler().performTicks(2);
        assertFalse(hasStep());
    }

    @Test
    void quittingClearsEverything() {
        walkOntoPath(1);
        player.disconnect();
        assertFalse(hasStep());
        assertFalse(hasSpeed());
    }

    @Test
    void teleportOntoPathAndAway() {
        world.getBlockAt(8, GROUND, 0).setType(Material.DIRT_PATH);
        player.teleport(at(8.5, ON_PATH));
        server.getScheduler().performTicks(1);
        assertTrue(hasStep());
        player.teleport(at(0.5, ON_GRASS));
        server.getScheduler().performTicks(1);
        assertFalse(hasStep());
    }

    @Test
    void disablingClearsEverything() {
        walkOntoPath(1);
        server.getPluginManager().disablePlugin(plugin);
        assertFalse(hasStep());
        assertFalse(hasSpeed());
    }

    // --- Configuration and commands ---

    @Test
    void reloadAppliesNewSettingsToPlayersOnPaths() {
        walkOntoPath(1);
        setConfig(4, false);
        assertEquals(3, player.getPotionEffect(PotionEffectType.SPEED).getAmplifier());
        assertFalse(hasStep());

        setConfig(0, true);
        assertFalse(hasSpeed());
        assertTrue(hasStep());
    }

    @Test
    void speedIsClampedTo255() {
        setConfig(9000, true);
        walkOntoPath(1);
        assertEquals(254, player.getPotionEffect(PotionEffectType.SPEED).getAmplifier());
    }

    @Test
    void infoListsPlayersOnPaths() {
        walkOntoPath(1);
        player.setOp(true);
        player.performCommand("fastpath info");
        StringBuilder output = new StringBuilder();
        for (var line = player.nextComponentMessage(); line != null; line = player.nextComponentMessage()) {
            output.append(PlainTextComponentSerializer.plainText().serialize(line)).append('\n');
        }
        assertTrue(output.toString().contains(player.getName()), output.toString());
    }

    @Test
    void commandNeedsPermission() {
        walkOntoPath(1);
        player.performCommand("fastpath info");
        for (var line = player.nextComponentMessage(); line != null; line = player.nextComponentMessage()) {
            assertFalse(PlainTextComponentSerializer.plainText().serialize(line).contains("Status"));
        }
    }

    // --- Efficiency ---

    @Test
    void speedIsNotResentOnEveryHeartbeat() {
        walkOntoPath(1);
        int[] updates = {0};
        server.getPluginManager().registerEvents(new Listener() {
            @EventHandler
            public void onEffect(EntityPotionEffectEvent event) {
                updates[0]++;
            }
        }, plugin);
        server.getScheduler().performTicks(200);
        assertTrue(updates[0] <= 7, "effect sent " + updates[0] + " times in 10 seconds");
    }

    // --- Helpers ---

    private Location at(double x, double y) {
        return new Location(world, x, y, 0.5);
    }

    private void move(Location to) {
        new PlayerMoveEvent(player, player.getLocation(), to).callEvent();
        player.setLocation(to);
    }

    private void walkOntoPath(int x) {
        world.getBlockAt(x, GROUND, 0).setType(Material.DIRT_PATH);
        move(at(x + 0.5, ON_PATH));
    }

    private void enterVehicle() {
        Vehicle boat = (Vehicle) world.spawnEntity(player.getLocation(), EntityType.OAK_BOAT);
        new VehicleEnterEvent(boat, player).callEvent();
    }

    private void setConfig(int speed, boolean steps) {
        plugin.getConfig().set("path-speed", speed);
        plugin.getConfig().set("path-steps", steps);
        plugin.saveConfig();
        server.dispatchCommand(server.getConsoleSender(), "fastpath reload");
    }

    private boolean hasSpeed() {
        return player.hasPotionEffect(PotionEffectType.SPEED);
    }

    private boolean hasStep() {
        return player.getAttribute(Attribute.STEP_HEIGHT).getModifier(STEP_KEY) != null;
    }
}
