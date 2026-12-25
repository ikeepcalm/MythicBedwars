package dev.ua.ikeepcalm.bedwars.command.spectator;

import de.marcely.bedwars.api.BedwarsAPI;
import de.marcely.bedwars.api.arena.Arena;
import dev.ua.ikeepcalm.bedwars.MythicBedwars;
import dev.ua.ikeepcalm.bedwars.config.LocaleLoader;
import dev.ua.ikeepcalm.bedwars.config.models.source.MessageKind;
import dev.ua.ikeepcalm.bedwars.domain.spectator.model.SpectatorData;
import dev.ua.ikeepcalm.bedwars.util.command.Completions;
import lombok.RequiredArgsConstructor;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.Locale;

@RequiredArgsConstructor
public class SpectatorCommand implements CommandExecutor, TabCompleter {

    private final MythicBedwars plugin;

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command command, @NotNull String label, String[] args) {
        if (!(sender instanceof Player player)) {
            plugin.getLocaleManager().send(sender, MessageKind.WARNING, "magic.commands.player_only");
            return true;
        }

        if (!player.hasPermission("mythicbedwars.spectator")) {
            plugin.getLocaleManager().send(player, MessageKind.WARNING, "magic.commands.no_permission");
            return true;
        }

        Arena arena = BedwarsAPI.getGameAPI().getArenaByPlayer(player);
        if (arena == null || player.getGameMode() != GameMode.SPECTATOR
                || !plugin.getSpectatorManager().canUseSpectatorFeatures(player, arena)) {
            plugin.getLocaleManager().send(player, MessageKind.WARNING, "magic.commands.not_spectating");
            return true;
        }

        String argument = args.length > 1 ? args[1] : null;
        switch (args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT)) {
            case "toggle" -> handleToggle(player, argument);
            case "target" -> handleTarget(player, arena, argument);
            case "teams" -> handleTeams(player, arena);
            case "inspect" -> handleInspect(player, arena, argument);
            case "settings" -> handleSettings(player);
            default -> sendHelpMessage(player);
        }
        return true;
    }

    private SpectatorData spectatorData(Player player) {
        SpectatorData data = plugin.getSpectatorManager().getSpectatorData(player);
        if (data == null) {
            plugin.getLocaleManager().send(player, MessageKind.WARNING, "magic.commands.spectator_not_found");
        }
        return data;
    }

    private void handleToggle(Player player, String option) {
        if (option == null) {
            say(player, MessageKind.WARNING, "Say what to toggle: &e/mbspec toggle <hud|actionbar|detailed>");
            return;
        }

        SpectatorData data = spectatorData(player);
        if (data == null) {
            return;
        }

        switch (option.toLowerCase(Locale.ROOT)) {
            case "hud" -> {
                data.setHudEnabled(!data.isHudEnabled());
                sendToggled(player, "Boss bar HUD", data.isHudEnabled());
            }
            case "actionbar" -> {
                data.setActionBarEnabled(!data.isActionBarEnabled());
                sendToggled(player, "Action bar", data.isActionBarEnabled());
            }
            case "detailed" -> {
                data.setDetailedMode(!data.isDetailedMode());
                sendToggled(player, "Detailed mode", data.isDetailedMode());
            }
            default -> say(player, MessageKind.WARNING, "There is no such display. Use &e/mbspec toggle <hud|actionbar|detailed>");
        }
    }

    private void sendToggled(Player player, String feature, boolean enabled) {
        say(player, MessageKind.INFO, feature + (enabled ? " &aenabled" : " &cdisabled"));
    }

    private void handleTarget(Player player, Arena arena, String targetName) {
        SpectatorData data = spectatorData(player);
        if (data == null) {
            return;
        }

        if (targetName == null) {
            data.setTargetPlayer(null);
            say(player, MessageKind.INFO, "Target cleared. The action bar shows the nearest player.");
            return;
        }

        Player target = findArenaPlayer(player, arena, targetName);
        if (target != null) {
            data.setTargetPlayer(target);
            plugin.getLocaleManager().send(player, MessageKind.INFO, "magic.spectator.target_set", "player", target.getName());
        }
    }

    private void handleInspect(Player player, Arena arena, String targetName) {
        if (targetName == null) {
            say(player, MessageKind.WARNING, "Say whom to inspect: &e/mbspec inspect <player>");
            return;
        }

        Player target = findArenaPlayer(player, arena, targetName);
        if (target != null) {
            plugin.getSpectatorManager().showPlayerDetails(player, target);
        }
    }

    private Player findArenaPlayer(Player player, Arena arena, String name) {
        Player target = Bukkit.getPlayer(name);
        if (target == null) {
            plugin.getLocaleManager().send(player, MessageKind.WARNING, "magic.commands.player_not_found");
            return null;
        }
        if (!arena.getPlayers().contains(target)) {
            plugin.getLocaleManager().send(player, MessageKind.WARNING, "magic.commands.target_not_in_arena");
            return null;
        }
        return target;
    }

    private void handleTeams(Player player, Arena arena) {
        plugin.getLocaleManager().send(player, MessageKind.INFO, "magic.spectator.team_pathways");

        for (var team : arena.getAliveTeams()) {
            String pathway = plugin.getArenaPathwayManager().getTeamPathwayDisplay(arena, team);
            if (pathway != null) {
                plugin.getLocaleManager().send(player, MessageKind.INFO, Component.empty()
                        .append(Component.text(team.getDisplayName(), teamColor(team.getDisplayName())))
                        .append(LocaleLoader.chat(": &e" + pathway)));
            }
        }
    }

    private void handleSettings(Player player) {
        SpectatorData data = spectatorData(player);
        if (data == null) {
            return;
        }

        say(player, MessageKind.INFO, "Your spectator settings:");
        sendSetting(player, "Boss Bar HUD", data.isHudEnabled());
        sendSetting(player, "Action Bar", data.isActionBarEnabled());
        sendSetting(player, "Detailed Mode", data.isDetailedMode());

        if (data.getTargetPlayer() != null) {
            say(player, MessageKind.INFO, "Current target: &e" + data.getTargetPlayer().getName());
        } else {
            say(player, MessageKind.INFO, "Current target: automatic, the nearest player");
        }
    }

    private void sendSetting(Player player, String name, boolean enabled) {
        say(player, MessageKind.INFO, name + ": " + (enabled ? "&aenabled" : "&cdisabled"));
    }

    private void sendHelpMessage(Player player) {
        say(player, MessageKind.INFO, "&e/mbspec toggle <hud|actionbar|detailed> &7- Toggle display options");
        say(player, MessageKind.INFO, "&e/mbspec target [player] &7- Set target player (or clear)");
        say(player, MessageKind.INFO, "&e/mbspec teams &7- Show team overview");
        say(player, MessageKind.INFO, "&e/mbspec inspect <player> &7- Inspect player's magic");
        say(player, MessageKind.INFO, "&e/mbspec settings &7- View current settings");
        plugin.getLocaleManager().send(player, MessageKind.INFO, "magic.spectator.right_click_hint");
    }

    private void say(Player player, MessageKind kind, String message) {
        plugin.getLocaleManager().send(player, kind, LocaleLoader.chat(message));
    }

    private NamedTextColor teamColor(String teamName) {
        return switch (teamName.toLowerCase(Locale.ROOT)) {
            case "red" -> NamedTextColor.RED;
            case "blue" -> NamedTextColor.BLUE;
            case "green" -> NamedTextColor.GREEN;
            case "yellow" -> NamedTextColor.YELLOW;
            case "aqua", "cyan" -> NamedTextColor.AQUA;
            case "pink" -> NamedTextColor.LIGHT_PURPLE;
            case "gray", "grey" -> NamedTextColor.GRAY;
            default -> NamedTextColor.WHITE;
        };
    }

    @Override
    public List<String> onTabComplete(@NotNull CommandSender sender, @NotNull Command command, @NotNull String alias, String[] args) {
        if (args.length == 1) {
            return Completions.matching(List.of("toggle", "target", "teams", "inspect", "settings"), args[0]);
        }
        if (args.length != 2 || !(sender instanceof Player player)) {
            return List.of();
        }

        return switch (args[0].toLowerCase(Locale.ROOT)) {
            case "toggle" -> Completions.matching(List.of("hud", "actionbar", "detailed"), args[1]);
            case "target", "inspect" -> {
                Arena arena = BedwarsAPI.getGameAPI().getArenaByPlayer(player);
                if (arena == null || !plugin.getSpectatorManager().canUseSpectatorFeatures(player, arena)) {
                    yield List.of();
                }
                yield Completions.matching(arena.getPlayers().stream()
                        .filter(p -> p.getGameMode() != GameMode.SPECTATOR)
                        .map(Player::getName)
                        .toList(), args[1]);
            }
            default -> List.of();
        };
    }
}
