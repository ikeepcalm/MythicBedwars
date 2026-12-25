package dev.ua.ikeepcalm.bedwars.net.smp.service;

import dev.ua.ikeepcalm.bedwars.MythicBedwars;
import dev.ua.ikeepcalm.bedwars.config.LocaleLoader;
import dev.ua.ikeepcalm.bedwars.config.models.source.MessageKind;
import lombok.RequiredArgsConstructor;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickCallback;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import org.bukkit.Bukkit;
import org.bukkit.Sound;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.time.Duration;
import java.util.List;
import java.util.function.Consumer;

@RequiredArgsConstructor
public class RecruitmentAnnouncer {

    private static final Duration CALLBACK_LIFETIME = Duration.ofMinutes(15);

    private final MythicBedwars plugin;

    public void announceOpen(int count, int max, long secondsLeft, Consumer<Player> onJoin) {
        // one callback per announcement, not per recipient: each registers a server-side token
        Component button = joinButtonFor(null, onJoin);

        for (Player player : recipients()) {
            sendOpening(player, count, max, secondsLeft, button);
            player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_PLING, 0.8f, 1.4f);
        }
    }

    public void preview(CommandSender viewer, int max, long secondsLeft) {
        sendOpening(viewer, 0, max, secondsLeft, joinButtonFor(viewer, player -> {
        }));
    }

    private void sendOpening(CommandSender viewer, int count, int max, long secondsLeft, Component button) {
        LocaleLoader locale = plugin.getLocaleManager();
        locale.send(viewer, MessageKind.FATE, "magic.event.announce.title");
        locale.chatMessageList(viewer, "magic.event.announce.rewards").forEach(line -> locale.send(viewer, MessageKind.REWARD, line));
        locale.chatMessageList(viewer, "magic.event.announce.flow").forEach(line -> locale.send(viewer, MessageKind.INFO, line));
        locale.send(viewer, MessageKind.FATE, message(viewer, "magic.event.announce.slots", "count", count, "max", max, "seconds", secondsLeft)
                .append(Component.space())
                .append(button));
    }

    public void announceReminder(int count, int max, long secondsLeft, Consumer<Player> onJoin) {
        Component button = joinButtonFor(null, onJoin);

        for (Player player : recipients()) {
            plugin.getLocaleManager().send(player, MessageKind.FATE, message(player, "magic.event.announce.reminder",
                    "count", count, "max", max, "seconds", secondsLeft)
                    .append(Component.space())
                    .append(button));
        }
    }

    public void broadcast(MessageKind kind, String localeKey, Object... args) {
        for (Player player : recipients()) {
            plugin.getLocaleManager().send(player, kind, localeKey, args);
        }
    }

    public void announceSignup(String playerName, int count, int max) {
        broadcast(MessageKind.INFO, "magic.event.announce.joined", "player", playerName, "count", count, "max", max);
    }

    private Component joinButtonFor(CommandSender viewer, Consumer<Player> onJoin) {
        ClickCallback.Options options = ClickCallback.Options.builder()
                .uses(ClickCallback.UNLIMITED_USES)
                .lifetime(CALLBACK_LIFETIME)
                .build();

        return message(viewer, "magic.event.announce.join_button")
                .hoverEvent(HoverEvent.showText(message(viewer, "magic.event.announce.join_hover")))
                .clickEvent(ClickEvent.callback(audience -> {
                    if (audience instanceof Player player) {
                        onJoin.accept(player);
                    }
                }, options));
    }

    private List<? extends Player> recipients() {
        return Bukkit.getOnlinePlayers().stream()
                .filter(player -> !player.hasPermission("mythicbedwars.event.exempt"))
                .toList();
    }

    private Component message(CommandSender viewer, String key, Object... args) {
        return plugin.getLocaleManager().chatMessage(viewer, key, args);
    }
}
