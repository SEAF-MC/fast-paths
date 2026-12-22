package com.github.fastpaths.command;

import com.github.fastpaths.FastPathsPlugin;
import com.github.fastpaths.config.FastPathsConfig;
import io.papermc.paper.command.brigadier.BasicCommand;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

public class FastPathsCommand implements BasicCommand {

    private final FastPathsPlugin plugin;
    private final MiniMessage miniMessage = MiniMessage.miniMessage();

    public FastPathsCommand(FastPathsPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public void execute(CommandSourceStack source, String[] args) {
        CommandSender sender = source.getSender();
        if (!sender.hasPermission("fastpath.admin")) {
            sender.sendMessage(miniMessage.deserialize("<red>You do not have permission to use this command.</red>"));
            return;
        }

        if (args.length > 0 && args[0].equalsIgnoreCase("reload")) {
            plugin.getPluginConfig().load();
            plugin.getPathManager().reload();
            sender.sendMessage(miniMessage.deserialize("<green>[FastPath]</green> <white>Configuration reloaded successfully!</white>"));
            return;
        }

        if (args.length > 0 && args[0].equalsIgnoreCase("info")) {
            FastPathsConfig config = plugin.getPluginConfig();
            sender.sendMessage(miniMessage.deserialize("<gold>=== FastPath Status ===</gold>"));
            sender.sendMessage(miniMessage.deserialize("<yellow>Path Speed:</yellow> <white>" + config.getPathSpeed() + "</white>"));
            sender.sendMessage(miniMessage.deserialize("<yellow>Path Steps:</yellow> <white>" + config.isPathSteps() + "</white>"));
            List<Player> players = plugin.getPathManager().getPlayersOnPath();
            sender.sendMessage(miniMessage.deserialize("<yellow>Players currently on paths:</yellow> <white>" + players.size() + "</white>"));
            if (!players.isEmpty()) {
                String names = players.stream().map(Player::getName).sorted().collect(Collectors.joining(", "));
                sender.sendMessage(miniMessage.deserialize("<white><names></white>", Placeholder.unparsed("names", names)));
            }
            return;
        }

        sender.sendMessage(miniMessage.deserialize("<gold>=== FastPath Help ===</gold>"));
        sender.sendMessage(miniMessage.deserialize("<yellow>/fastpath reload</yellow> - <white>Reload configuration</white>"));
        sender.sendMessage(miniMessage.deserialize("<yellow>/fastpath info</yellow> - <white>View current configuration & active stats</white>"));
    }

    @Override
    public Collection<String> suggest(CommandSourceStack source, String[] args) {
        if (!source.getSender().hasPermission("fastpath.admin")) {
            return Collections.emptyList();
        }

        if (args.length <= 1) {
            String input = args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
            List<String> completions = new ArrayList<>();
            for (String sub : List.of("reload", "info")) {
                if (sub.startsWith(input)) {
                    completions.add(sub);
                }
            }
            return completions;
        }

        return Collections.emptyList();
    }

    @Override
    public String permission() {
        return "fastpath.admin";
    }
}
