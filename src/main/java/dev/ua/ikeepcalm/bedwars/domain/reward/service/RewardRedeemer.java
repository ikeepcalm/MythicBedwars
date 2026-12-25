package dev.ua.ikeepcalm.bedwars.domain.reward.service;

import dev.ua.ikeepcalm.bedwars.MythicBedwars;
import dev.ua.ikeepcalm.bedwars.config.models.source.MessageKind;
import dev.ua.ikeepcalm.bedwars.domain.reward.model.CoiCapabilities;
import dev.ua.ikeepcalm.bedwars.domain.reward.model.RewardBundle;
import dev.ua.ikeepcalm.bedwars.domain.reward.model.RewardGrant;
import dev.ua.ikeepcalm.bedwars.domain.reward.model.source.ClaimOutcome;
import dev.ua.ikeepcalm.bedwars.domain.reward.model.source.RewardItemKind;
import dev.ua.ikeepcalm.bedwars.domain.reward.model.source.RewardKind;
import dev.ua.ikeepcalm.coi.api.CircleOfImaginationApi;
import dev.ua.ikeepcalm.coi.api.model.ActingGrantRequest;
import dev.ua.ikeepcalm.coi.api.model.ActingGrantResult;
import dev.ua.ikeepcalm.coi.api.model.BeyonderView;
import dev.ua.ikeepcalm.coi.api.model.PathwayView;
import lombok.RequiredArgsConstructor;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@RequiredArgsConstructor
public class RewardRedeemer {

    private static final Comparator<RewardGrant> APPLY_ORDER =
            Comparator.comparingInt(grant -> grant.getKind().getApplyOrder());

    private final MythicBedwars plugin;
    private final RewardConfig config;
    private final RewardQueue queue;

    public void redeemOnJoin(Player player) {
        if (!config.isEnabled()) {
            return;
        }

        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (player.isOnline()) {
                drain(player);
            }
        }, config.redeemDelayTicks());
    }

    static String number(long value) {
        return String.format(Locale.ROOT, "%,d", value).replace(',', ' ');
    }

    static String percent(double value) {
        return String.format(Locale.ROOT, "%.1f", value);
    }

    static String multiplier(double value) {
        return String.format(Locale.ROOT, "%.2f", value);
    }

    static String formatDuration(int seconds) {
        if (seconds >= 3600) {
            int hours = seconds / 3600;
            int minutes = (seconds % 3600) / 60;
            return minutes == 0 ? hours + "h" : hours + "h " + minutes + "m";
        }
        if (seconds >= 60) {
            return (seconds / 60) + "m";
        }
        return seconds + "s";
    }

    private void drain(Player player) {
        UUID playerId = player.getUniqueId();
        // One drain at a time across the network, and anything a previous attempt left behind goes to staff
        if (!queue.beginDrain(playerId)) {
            return;
        }
        queue.reportStuck(playerId);

        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            List<RewardBundle> claimed = claimPending(player);
            if (claimed.isEmpty()) {
                queue.endDrain(playerId);
                return;
            }
            Bukkit.getScheduler().runTask(plugin, () -> {
                try {
                    applyClaimed(player, claimed);
                } finally {
                    queue.endDrain(playerId);
                }
            });
        });
    }

    private List<RewardBundle> claimPending(Player player) {
        List<RewardBundle> claimed = new ArrayList<>();
        for (int i = 0; i < config.maxBundlesPerJoin(); i++) {
            RewardBundle bundle = queue.poll(player.getUniqueId()).orElse(null);
            if (bundle == null) {
                break;
            }

            // Popped but not yet granted: keep it in Redis until the outcome is known
            queue.park(bundle);

            ClaimOutcome outcome = queue.claim(bundle);
            if (outcome == ClaimOutcome.UNAVAILABLE) {
                queue.unpark(bundle);
                queue.returnToQueue(bundle);
                break;
            }
            if (outcome == ClaimOutcome.CLAIMED) {
                claimed.add(bundle);
            } else {
                queue.unpark(bundle);
            }
        }
        return claimed;
    }

    private void applyClaimed(Player player, List<RewardBundle> claimed) {
        List<RewardBundle> giveBack = new ArrayList<>();
        List<RewardBundle> settled = new ArrayList<>();

        // Resolved now: a quick reconnect can otherwise hand the rewards to the previous session
        Player target = Bukkit.getPlayer(player.getUniqueId());

        if (target == null || !target.isOnline()) {
            giveBack.addAll(claimed);
        } else {
            for (RewardBundle bundle : claimed) {
                try {
                    int before = giveBack.size();
                    apply(target, bundle, giveBack);
                    if (giveBack.size() == before) {
                        settled.add(bundle);
                    }
                } catch (RuntimeException exception) {
                    plugin.log("Failed to apply rewards for {} ({}): {}",
                            target.getName(), bundle.getEventId(), String.valueOf(exception.getMessage()));
                    giveBack.add(bundle);
                }
            }
        }

        settled.forEach(queue::unpark);
        if (!giveBack.isEmpty()) {
            giveBack.forEach(queue::unpark);
            plugin.offMainThread(() -> giveBack.reversed().forEach(queue::returnToQueue));
        }
    }

    private void apply(Player player, RewardBundle bundle, List<RewardBundle> giveBack) {
        CircleOfImaginationApi api = plugin.getCircleOfImaginationApi();
        String pathway = primaryPathway(api, player);
        boolean beyonder = pathway != null;

        if (!beyonder && !config.substituteForNonBeyonders()) {
            giveBack.add(bundle);
            plugin.getLocaleManager().send(player, MessageKind.WARNING, "magic.redeem.held_until_awakened");
            return;
        }

        int needed = beyonder ? api.progression().actingRequiredForNext(player.getUniqueId(), pathway).orElse(0) : 0;
        Redemption redemption = new Redemption(api, plugin.getCoiCapabilities(), player, pathway, needed, bundle.getEventId());

        List<RewardGrant> ordered = new ArrayList<>(bundle.getGrants());
        ordered.sort(APPLY_ORDER);
        for (RewardGrant grant : ordered) {
            try {
                applyGrant(redemption, grant);
            } catch (RuntimeException exception) {
                // Never rethrow: grants before this one already landed, so a requeue would pay them twice.
                plugin.log("Skipped a {} reward for {} ({}): {}", grant.getKind(), player.getName(),
                        bundle.getEventId(), String.valueOf(exception.getMessage()));
            }
        }

        sendSummary(player, bundle, redemption);
        if (ordered.stream().anyMatch(RewardGrant::isEpic)) {
            player.playSound(player.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 0.7f, 1.1f);
        }
    }

    private void sendSummary(Player player, RewardBundle bundle, Redemption redemption) {
        plugin.getLocaleManager().send(player, MessageKind.REWARD, "magic.redeem.received",
                "pathway", bundle.getEventPathway() == null ? "?" : bundle.getEventPathway(),
                "result", plugin.getLocaleManager().getMessage(player,
                        bundle.isWon() ? "magic.redeem.result_victory" : "magic.redeem.result_participation"),
                "ago", describeAge(bundle.getEarnedAtEpochMs()));

        if (!redemption.isBeyonder()) {
            plugin.getLocaleManager().send(player, MessageKind.REWARD, "magic.redeem.not_beyonder");
        }

        redemption.summary.forEach(line -> plugin.getLocaleManager().send(player, MessageKind.REWARD, line));
        giveItems(player, bundle, redemption.items, redemption.itemGrants);
    }

    private void applyGrant(Redemption r, RewardGrant grant) {
        if (grant.getKind() == RewardKind.ITEM) {
            buildItem(r.api, r.needed, grant).ifPresent(stack -> r.addItem(stack, grant));
            return;
        }
        if (!r.isBeyonder()) {
            substitute(r, grant);
            return;
        }

        switch (grant.getKind()) {
            case ACTING_PERCENT -> applyActing(r, grant.getAmount());
            case COOLDOWN_CREDIT -> {
                if (r.capabilities.isCooldownCredit()) {
                    applyCooldown(r, grant);
                } else {
                    applyActing(r, cooldownFallbackPercent(grant));
                }
            }
            case ACTING_SPEED -> applySpeed(r, grant);
            case ACTING_ITEM_MULT -> applyItemMultiplier(r, grant);
        }
    }

    private void applyActing(Redemption r, double percentOfBar) {
        Player player = r.player;
        if (r.needed <= 0) {
            r.summary.add(message(player, "magic.redeem.acting_not_applicable"));
            return;
        }

        if (Math.round(r.needed * percentOfBar / 100.0) <= 0) {
            return;
        }

        ActingGrantResult result = r.api.acting().grant(ActingGrantRequest.builder()
                .player(player.getUniqueId())
                .pathway(r.pathway)
                .sourceId(CoiCapabilities.REWARD_SOURCE)
                .unit(ActingGrantRequest.Unit.PERCENT)
                .amount(percentOfBar)
                .receiptKey(r.nextReceipt())
                .build());
        int granted = result.getBarPoints();
        if (granted <= 0) {
            r.summary.add(message(player, "magic.redeem.acting_capped"));
            return;
        }

        r.summary.add(message(player, "magic.redeem.acting_granted",
                "amount", number(granted),
                "percent", percent(granted * 100.0 / r.needed),
                "sequence", r.api.beyonders().find(player.getUniqueId()).map(BeyonderView::getLowestSequence).orElse(9)));
    }

    private void applyCooldown(Redemption r, RewardGrant grant) {
        Player player = r.player;
        UUID playerId = player.getUniqueId();
        String methodId = r.api.acting().methodId(playerId, r.pathway).orElse(null);
        if (methodId == null) {
            r.summary.add(message(player, "magic.redeem.acting_not_applicable"));
            return;
        }

        long seconds = Math.round(r.api.acting().methodCooldownSeconds(methodId) * grant.getAmount() / 100.0);
        if (seconds <= 0) {
            return;
        }

        long credited = r.api.acting().creditCooldown(playerId, methodId, seconds);
        if (credited <= 0) {
            r.summary.add(message(player, "magic.redeem.cooldown_ready"));
            applyActing(r, cooldownFallbackPercent(grant));
            return;
        }

        long remaining = r.api.acting().cooldownRemaining(playerId, methodId);
        r.summary.add(message(player, "magic.redeem.cooldown_credited",
                "credited", formatDuration((int) credited),
                "remaining", formatDuration((int) Math.max(0, remaining))));
    }

    private void applySpeed(Redemption r, RewardGrant grant) {
        if (r.api.acting().speedBoost(r.player.getUniqueId(), CoiCapabilities.SPEED_BOOST_KEY) >= grant.getAmount()) {
            r.summary.add(message(r.player, "magic.redeem.buff_kept"));
            return;
        }

        r.api.acting().setSpeedBoost(r.player.getUniqueId(), CoiCapabilities.SPEED_BOOST_KEY, grant.getAmount(), grant.getIntArg() * 1000L);
        r.summary.add(message(r.player, "magic.redeem.speed_applied",
                "percent", Math.round(grant.getAmount() * 100),
                "duration", formatDuration(grant.getIntArg())));
    }

    private void applyItemMultiplier(Redemption r, RewardGrant grant) {
        if (r.api.acting().itemMultiplier(r.player.getUniqueId()) >= grant.getAmount()) {
            r.summary.add(message(r.player, "magic.redeem.buff_kept"));
            return;
        }

        r.api.acting().setItemMultiplier(r.player.getUniqueId(), grant.getAmount(), grant.getIntArg() * 1000L);
        r.summary.add(message(r.player, "magic.redeem.item_mult_applied",
                "multiplier", multiplier(grant.getAmount()),
                "duration", formatDuration(grant.getIntArg())));
    }

    private String primaryPathway(CircleOfImaginationApi api, Player player) {
        if (!api.beyonders().isBeyonder(player.getUniqueId())) {
            return null;
        }
        List<PathwayView> pathways = api.beyonders().find(player.getUniqueId()).map(BeyonderView::getOwnedPathways).orElse(List.of());
        return pathways.isEmpty() ? null : pathways.getFirst().getKey();
    }

    private void substitute(Redemption r, RewardGrant grant) {
        double share = switch (grant.getKind()) {
            case ACTING_PERCENT -> Math.max(1.0, grant.getAmount());
            case COOLDOWN_CREDIT -> Math.max(1.0, cooldownFallbackPercent(grant));
            default -> 1.0;
        };

        int acting = (int) Math.round(config.fallbackBottleActing() * share / 2.0);
        ItemStack bottle = item(r.api, "acting-bottle?amount=" + Math.max(1, acting));
        if (bottle != null) {
            r.addItem(bottle, grant);
        }
    }

    private double cooldownFallbackPercent(RewardGrant grant) {
        return Math.min(config.cooldownSubstitutePercent(), grant.getAmount() * config.cooldownSubstituteRatio());
    }

    private Optional<ItemStack> buildItem(CircleOfImaginationApi api, int needed, RewardGrant grant) {
        RewardItemKind kind = grant.getItem();
        if (kind == null) {
            return Optional.empty();
        }

        String tier = grant.getStrArg() == null ? "small" : grant.getStrArg();
        int sequence = tokenCeiling(grant);
        int intArg = Math.max(1, grant.getIntArg());

        String id = switch (kind) {
            case ACTING_BOTTLE -> "acting-bottle?amount=" + bottleActing(needed, grant);
            case SPIRITUALITY_POTION -> "spirituality-potion-" + tier + "?restore-percentage=" + Math.min(100, intArg);
            case ACTING_MULTIPLIER -> "acting-multiplier-" + tier + boost(grant.getAmount(), intArg);
            case SPIRITUALITY_REGEN -> "spirituality-regen-booster-" + tier + boost(grant.getAmount(), intArg);
            case ANTI_CONTROL_CHARM -> "anti-control-charm";
            case RITUAL_BOOK -> "ritual-book-tier" + Math.clamp(intArg, 1, 3);
            case INGREDIENT_TOKEN -> "ingredient-token";
            case RECIPE_TOKEN -> "recipe-token?max-sequence=" + sequence;
            case POTION_TOKEN -> "potion-token?max-sequence=" + sequence;
            case UNIVERSAL_RECIPE_TOKEN -> "universal-recipe-token?max-sequence=" + sequence;
            case UNIVERSAL_POTION_TOKEN -> "universal-potion-token?max-sequence=" + sequence;
            case PATHWAY_TRANSFER_TOKEN -> "pathway-transfer-token";
        };
        ItemStack stack = item(api, id);

        if (stack != null && grant.getCount() > 1) {
            stack.setAmount(Math.min(stack.getMaxStackSize(), grant.getCount()));
        }
        return Optional.ofNullable(stack);
    }

    private static String boost(double multiplier, int durationSeconds) {
        return "?multiplier=" + Math.max(1.0, multiplier) + "&duration-seconds=" + durationSeconds;
    }

    private static ItemStack item(CircleOfImaginationApi api, String id) {
        return api.items().create(id, 1).orElse(null);
    }

    private static int tokenCeiling(RewardGrant grant) {
        int rolled = grant.getMaxSequence();
        return !grant.isExchangeToken() || rolled < 1 || rolled > 9 ? 9 : rolled;
    }

    private int bottleActing(int needed, RewardGrant grant) {
        if (needed <= 0) {
            return Math.max(1, config.fallbackBottleActing());
        }
        return Math.max(1, (int) Math.round(needed * grant.getAmount() / 100.0));
    }

    private void giveItems(Player player, RewardBundle bundle, List<ItemStack> items, List<RewardGrant> itemGrants) {
        if (items.isEmpty()) {
            return;
        }

        ItemStack[] offered = items.stream().map(ItemStack::clone).toArray(ItemStack[]::new);
        Map<Integer, ItemStack> leftovers = player.getInventory().addItem(offered);

        List<RewardGrant> unplaced = new ArrayList<>();
        List<ItemStack> unplacedStacks = new ArrayList<>();
        List<ItemStack> partial = new ArrayList<>();

        for (int i = 0; i < items.size(); i++) {
            ItemStack rejected = leftovers.get(i);
            if (rejected == null) {
                RewardGrant grant = itemGrants.get(i);
                plugin.getLocaleManager().send(player, MessageKind.REWARD,
                        grant.isEpic() ? "magic.redeem.item_given_epic" : "magic.redeem.item_given",
                        "amount", items.get(i).getAmount(), "item", describeItem(items.get(i)));
            } else if (rejected.getAmount() >= items.get(i).getAmount()) {
                unplaced.add(itemGrants.get(i));
                unplacedStacks.add(rejected);
            } else {
                partial.add(rejected);
            }
        }

        handleOverflow(player, bundle, unplaced, unplacedStacks, partial);
    }

    private void handleOverflow(Player player, RewardBundle bundle, List<RewardGrant> unplaced,
                                List<ItemStack> unplacedStacks, List<ItemStack> partial) {
        partial.forEach(stack -> player.getWorld().dropItem(player.getLocation(), stack));

        if (config.requeueOverflow() && !unplaced.isEmpty()) {
            RewardBundle overflow = new RewardBundle(
                    RewardBundle.SCHEMA, bundle.getEventId() + ":overflow", bundle.getArena(),
                    bundle.getPlayerId(), bundle.getPlayerName(), bundle.getEventPathway(), bundle.isWon(),
                    bundle.getEarnedAtEpochMs(), List.copyOf(unplaced));
            plugin.offMainThread(() -> queue.returnToQueue(overflow));
            plugin.getLocaleManager().send(player, MessageKind.WARNING, "magic.redeem.item_requeued", "count", unplaced.size());
        } else if (!unplacedStacks.isEmpty()) {
            unplacedStacks.forEach(stack -> player.getWorld().dropItem(player.getLocation(), stack));
            plugin.getLocaleManager().send(player, MessageKind.WARNING, "magic.redeem.item_dropped", "count", unplacedStacks.size());
        }

        if (!partial.isEmpty()) {
            plugin.getLocaleManager().send(player, MessageKind.WARNING, "magic.redeem.item_dropped", "count", partial.size());
        }
    }

    private String describeItem(ItemStack stack) {
        return stack.getItemMeta() != null && stack.getItemMeta().hasDisplayName()
                ? PlainTextComponentSerializer.plainText().serialize(stack.getItemMeta().displayName())
                : stack.getType().name().toLowerCase(Locale.ROOT).replace('_', ' ');
    }

    private static String describeAge(long earnedAt) {
        long minutes = Math.max(0, (System.currentTimeMillis() - earnedAt) / 60_000);
        if (minutes < 60) {
            return minutes + "m ago";
        }
        if (minutes < 1440) {
            return (minutes / 60) + "h ago";
        }
        return (minutes / 1440) + "d ago";
    }

    private Component message(Player player, String key, Object... args) {
        return plugin.getLocaleManager().chatMessage(player, key, args);
    }

    @RequiredArgsConstructor
    private static class Redemption {
        private final CircleOfImaginationApi api;
        private final CoiCapabilities capabilities;
        private final Player player;
        private final String pathway;
        private final int needed;
        private final String eventId;
        private final List<Component> summary = new ArrayList<>();
        private final List<ItemStack> items = new ArrayList<>();
        private final List<RewardGrant> itemGrants = new ArrayList<>();

        private int receipts;

        boolean isBeyonder() {
            return pathway != null;
        }

        String nextReceipt() {
            return eventId + "/" + receipts++;
        }

        void addItem(ItemStack stack, RewardGrant grant) {
            items.add(stack);
            itemGrants.add(grant);
        }
    }
}
