package dev.ua.ikeepcalm.bedwars.net.smp.service;

import dev.ua.ikeepcalm.bedwars.MythicBedwars;
import dev.ua.ikeepcalm.bedwars.config.LocaleLoader;
import dev.ua.ikeepcalm.bedwars.config.models.source.MessageKind;
import dev.ua.ikeepcalm.bedwars.net.smp.model.ScheduleOutlook;
import org.bukkit.Bukkit;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

public class ScheduleAnnouncer {

    private static final long CHECK_PERIOD_TICKS = 20L * 20L;

    private final MythicBedwars plugin;
    private final RecruitmentManager recruitment;
    private final Set<Integer> firedMarks = new HashSet<>();

    private long trackedWindow = Long.MIN_VALUE;
    private volatile BukkitTask task;

    public ScheduleAnnouncer(MythicBedwars plugin, RecruitmentManager recruitment) {
        this.plugin = plugin;
        this.recruitment = recruitment;
    }

    public void start() {
        stop();

        if (!plugin.getConfigManager().isEventCountdownEnabled()) {
            return;
        }

        if (plugin.getConfigManager().getEventCountdownMarks().isEmpty()) {
            plugin.log("Event countdown has no broadcast marks configured; nothing will be announced.");
            return;
        }

        task = Bukkit.getScheduler().runTaskTimer(plugin, this::tick, CHECK_PERIOD_TICKS, CHECK_PERIOD_TICKS);
    }

    public void stop() {
        BukkitTask existing = task;
        if (existing != null) {
            existing.cancel();
            task = null;
        }
    }

    private void tick() {
        ScheduleOutlook outlook = recruitment.outlook();
        if (!outlook.isEnabled()) {
            return;
        }

        long window = recruitment.windowStamp();
        if (window != trackedWindow) {
            trackedWindow = window;
            firedMarks.clear();
        }

        long minutes = outlook.getMinutesUntilDue();
        if (outlook.isEventInFlight() || minutes <= 0L) {
            return;
        }

        if (dueMark(minutes) != null) {
            broadcast(outlook, minutes);
        }
    }

    private Integer dueMark(long minutesRemaining) {
        List<Integer> marks = plugin.getConfigManager().getEventCountdownMarks();
        Integer best = marks.stream()
                .filter(mark -> minutesRemaining <= mark && !firedMarks.contains(mark))
                .max(Integer::compare)
                .orElse(null);

        // every mark at or above the one announced is behind us too; do not walk down them tick by tick
        if (best != null) {
            marks.stream().filter(mark -> mark >= best).forEach(firedMarks::add);
        }
        return best;
    }

    private void broadcast(ScheduleOutlook outlook, long minutes) {
        boolean warn = outlook.isShortfall() && minutes <= plugin.getConfigManager().getEventCountdownWarnMinutes();

        for (Player player : Bukkit.getOnlinePlayers()) {
            if (player.hasPermission("mythicbedwars.event.exempt")) {
                continue;
            }

            plugin.getLocaleManager().send(player, MessageKind.FATE,
                    "magic.event.countdown.upcoming", "minutes", minutes);
            if (warn) {
                sendShortfall(player, outlook);
            }
            player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_BELL, 0.5f, 1.6f);
        }

        plugin.log("Announced the next event in {} minute(s){}.", minutes, warn ? " with a player shortfall warning" : "");
    }

    public void describeTo(Player player) {
        LocaleLoader locale = plugin.getLocaleManager();
        ScheduleOutlook outlook = recruitment.outlook();

        if (!outlook.isEnabled()) {
            locale.send(player, MessageKind.INFO, "magic.event.countdown.disabled");
            return;
        }

        if (outlook.isEventInFlight()) {
            locale.send(player, MessageKind.FATE, "magic.event.countdown.in_flight");
            return;
        }

        if (outlook.getMillisUntilDue() <= 0L) {
            locale.send(player, MessageKind.FATE, "magic.event.countdown.due_now");
        } else {
            locale.send(player, MessageKind.FATE, "magic.event.countdown.upcoming", "minutes", outlook.getMinutesUntilDue());
        }
        locale.send(player, MessageKind.INFO, "magic.event.countdown.population",
                "online", outlook.getOnlineEligible(), "needed", outlook.getRequiredPlayers());
        if (outlook.isShortfall()) {
            sendShortfall(player, outlook);
        }
    }

    private void sendShortfall(Player player, ScheduleOutlook outlook) {
        plugin.getLocaleManager().send(player, MessageKind.WARNING, "magic.event.countdown.shortfall",
                "online", outlook.getOnlineEligible(),
                "needed", outlook.getRequiredPlayers(),
                "missing", outlook.getMissing());
    }
}
