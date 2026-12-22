package com.github.fastpaths;

import com.github.fastpaths.command.FastPathsCommand;
import com.github.fastpaths.config.FastPathsConfig;
import com.github.fastpaths.listener.PlayerMoveListener;
import com.github.fastpaths.manager.PathManager;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.List;

public class FastPathsPlugin extends JavaPlugin {

    private FastPathsConfig pluginConfig;
    private PathManager pathManager;

    @Override
    public void onEnable() {
        // 1. Load configuration
        this.pluginConfig = new FastPathsConfig(this);
        this.pluginConfig.load();

        // 2. Initialize path manager
        this.pathManager = new PathManager(this);
        this.pathManager.start();

        // 3. Register listeners
        getServer().getPluginManager().registerEvents(new PlayerMoveListener(pathManager), this);

        // 4. Register command natively for Paper plugins (JavaPlugin#registerCommand)
        registerCommand(
                "fastpath",
                "FastPath plugin management command",
                List.of(),
                new FastPathsCommand(this)
        );

        getLogger().info("FastPaths v" + getPluginMeta().getVersion() + " successfully enabled!");
        getLogger().info("path-speed: " + pluginConfig.getPathSpeed() + ", path-steps: " + pluginConfig.isPathSteps());
    }

    @Override
    public void onDisable() {
        if (pathManager != null) {
            pathManager.stop();
        }
        getLogger().info("FastPaths successfully disabled and all modifiers cleaned up.");
    }

    public FastPathsConfig getPluginConfig() {
        return pluginConfig;
    }

    public PathManager getPathManager() {
        return pathManager;
    }
}
