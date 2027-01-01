package com.jmb.donut;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.storage.LevelResource;

import java.io.InputStream;
import java.io.OutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.Properties;
import java.util.UUID;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.concurrent.ThreadLocalRandom;

public final class JmbMarket {
    private static final double STARTING_BALANCE = 1000.0;
    private static final double SHOP_MARKUP = 1.12;
    private static final double SELL_PAYOUT = 0.90;
    // Server-tick schedules avoid wall-clock checks and offline catch-up spikes.
    private static final long TRADER_INTERVAL_TICKS = 2_400L;
    private static final long AI_PLAYER_INTERVAL_TICKS = 2_400L;
    private static final long PRICE_INTERVAL_TICKS = 6_000L;
    private static final long EXPIRY_INTERVAL_TICKS = 1_200L;
    private static final int MAX_ACTIVE_LISTINGS = 500;
    private static final int MAX_ACTIVE_ORDERS = 500;

    private final Map<UUID, Account> accounts = new HashMap<>();
    private final Map<String, MarketItem> market = new HashMap<>();
    private final List<Listing> listings = new ArrayList<>();
    private final List<Order> orders = new ArrayList<>();
    private final List<MailEntry> mailbox = new ArrayList<>();
    private final Map<UUID, Double> bounties = new HashMap<>();
    private final Map<String, Double> botMoney = new HashMap<>();
    private final Map<String, Map<String, Integer>> botInventory = new HashMap<>();
    private final List<OfflineTraderAI> traders = List.of(
            new OfflineTraderAI("JMB_MarketBot", OfflineTraderAI.Style.BALANCED, ""),
            new OfflineTraderAI("DiamondDealer", OfflineTraderAI.Style.SPECIALIST, "gems"),
            new OfflineTraderAI("BlockBroker", OfflineTraderAI.Style.VOLUME, ""),
            new OfflineTraderAI("SMPTrader", OfflineTraderAI.Style.MOMENTUM, ""),
            new OfflineTraderAI("NightTrader", OfflineTraderAI.Style.HIGH_RISK, "")
    );
    private final List<OfflinePlayerAI> aiPlayers = List.of(
            new OfflinePlayerAI("AI_Miner", OfflinePlayerAI.Role.MINER),
            new OfflinePlayerAI("AI_Farmer", OfflinePlayerAI.Role.FARMER),
            new OfflinePlayerAI("AI_Hunter", OfflinePlayerAI.Role.HUNTER),
            new OfflinePlayerAI("AI_Explorer", OfflinePlayerAI.Role.EXPLORER)
    );

    private long nextId = 1000;
    private long serverTickCounter;
    private long nextTraderTick = TRADER_INTERVAL_TICKS;
    private long nextAiPlayerTick = AI_PLAYER_INTERVAL_TICKS;
    private long nextPriceTick = PRICE_INTERVAL_TICKS;
    private long nextExpiryTick = EXPIRY_INTERVAL_TICKS;
    private long lastMarketUpdate = System.currentTimeMillis();
    private long lastPriceUpdate = System.currentTimeMillis();
    private Path saveFile;
    private MinecraftServer server;

    public void start(MinecraftServer minecraftServer) {
        server = minecraftServer;
        saveFile = server.getWorldPath(LevelResource.ROOT).resolve("jmb_donutsmp.properties");

        // A Minecraft client can open several single-player worlds in one JVM.
        // Clear the previous world's in-memory economy before reading this world's
        // save, otherwise data from a world without an existing save could leak.
        market.clear();
        seedMarket();
        resetLoadedState();
        load();
        initializeBots();

        // Do not replay missed market cycles after downtime: that creates avoidable
        // startup CPU spikes on low-memory computers.
        serverTickCounter = 0L;
        nextTraderTick = TRADER_INTERVAL_TICKS;
        nextAiPlayerTick = AI_PLAYER_INTERVAL_TICKS;
        nextPriceTick = PRICE_INTERVAL_TICKS;
        nextExpiryTick = EXPIRY_INTERVAL_TICKS;
        expireStaleOrdersAndListings();
        lastMarketUpdate = System.currentTimeMillis();
        lastPriceUpdate = lastMarketUpdate;
        save();
        System.out.println("[JMB DonutSMP] Offline economy and trader agents are ready.");
    }

    public void stop(MinecraftServer minecraftServer) {
        server = minecraftServer;
        save();
    }

    public void tick(MinecraftServer minecraftServer) {
        // The server reference is set at startup; avoid rewriting it on the hot path.
        serverTickCounter++;

        // Heavy economy work runs on coarse intervals, never every game tick.
        if (serverTickCounter % 20L != 0L) return;

        long now = System.currentTimeMillis();
        boolean changed = false;

        if (serverTickCounter >= nextTraderTick) {
            runTraderCycle();
            nextTraderTick = serverTickCounter + TRADER_INTERVAL_TICKS;
            lastMarketUpdate = now;
            changed = true;
        }

        if (serverTickCounter >= nextAiPlayerTick) {
            runAiPlayerCycle();
            nextAiPlayerTick = serverTickCounter + AI_PLAYER_INTERVAL_TICKS;
            changed = true;
        }

        if (serverTickCounter >= nextPriceTick) {
            market.values().forEach(item -> item.update(0.35, 3.5));
            nextPriceTick = serverTickCounter + PRICE_INTERVAL_TICKS;
            lastPriceUpdate = now;
            changed = true;
        }

        if (serverTickCounter >= nextExpiryTick) {
            // Expiry returns whether it modified persistent state.
            // Keep the assignment explicit to avoid a void/boolean mismatch.
            if (expireStaleOrdersAndListings()) {
                changed = true;
            }
            nextExpiryTick = serverTickCounter + EXPIRY_INTERVAL_TICKS;
        }

        if (changed) save();
    }

    public void onPlayerJoin(ServerPlayer player, MinecraftServer minecraftServer) {
        server = minecraftServer;
        registerPlayer(player);
    }

    private void runTraderCycle() {
        seedMarket();

        // Index each trader's active item reservations once per cycle. This
        // avoids rescanning the full order and listing books for every trader.
        Map<String, Set<String>> unavailableByTrader = new HashMap<>();
        long now = System.currentTimeMillis();
        for (Listing listing : listings) {
            if (listing.amount > 0 && (listing.expiresAt <= 0 || listing.expiresAt > now) && isBot(listing)) {
                unavailableByTrader.computeIfAbsent(listing.seller.toLowerCase(Locale.ROOT),
                        ignored -> new HashSet<>()).add(listing.item);
            }
        }
        for (Order order : orders) {
            if (order.amount > 0 && (order.expiresAt <= 0 || order.expiresAt > now) && isBot(order)) {
                unavailableByTrader.computeIfAbsent(order.buyer.toLowerCase(Locale.ROOT),
                        ignored -> new HashSet<>()).add(order.item);
            }
        }

        for (OfflineTraderAI trader : traders) {
            Set<String> unavailable = unavailableByTrader.get(trader.name.toLowerCase(Locale.ROOT));
            MarketItem chosen = chooseItemFor(trader, unavailable);
            if (chosen == null) continue;

            Map<String, Integer> inventory = inventoryFor(trader.name);
            int stock = inventory.getOrDefault(chosen.id, 0);
            int target = trader.targetStock(chosen.id, chosen.basePrice);
            int amount = trader.quantity(stock, target, chosen.basePrice);

            if (stock > target + 1) {
                if (listings.size() >= MAX_ACTIVE_LISTINGS) continue;
                amount = Math.min(amount, stock);
                double ask = trader.askPrice(chosen);
                inventory.put(chosen.id, stock - amount);
                listings.add(new Listing(nextId++, trader.name, chosen.id, amount, round(ask)));
                chosen.supply += amount;
            } else {
                if (orders.size() >= MAX_ACTIVE_ORDERS) continue;
                double bid = trader.bidPrice(chosen);
                amount = Math.max(1, amount);
                double normalizedBid = round(bid);
                double reserve = round(normalizedBid * amount);
                double wallet = botMoney.getOrDefault(trader.name, 0.0);
                if (wallet < reserve) continue;
                botMoney.put(trader.name, wallet - reserve);
                orders.add(new Order(nextId++, trader.name, chosen.id, amount, normalizedBid,
                        reserve, System.currentTimeMillis() + Order.LIFETIME_MILLIS));
                chosen.demand += amount;
            }
        }
        matchOrders();
    }

    /**
     * Runs a tiny offline survival simulation for four clearly labelled AI
     * profiles. It uses data only: no pathfinding, world entities, extra chunks,
     * worker threads, network calls, or per-tick thinking.
     */
    private void runAiPlayerCycle() {
        ThreadLocalRandom random = ThreadLocalRandom.current();
        for (OfflinePlayerAI ai : aiPlayers) {
            String[] commonLoot = switch (ai.role) {
                case MINER -> new String[] {
                        "minecraft:coal", "minecraft:iron_ingot", "minecraft:redstone",
                        "minecraft:gold_ingot", "minecraft:lapis_lazuli", "minecraft:diamond"
                };
                case FARMER -> new String[] {
                        "minecraft:wheat", "minecraft:carrot", "minecraft:potato",
                        "minecraft:apple", "minecraft:bread", "minecraft:baked_potato"
                };
                case HUNTER -> new String[] {
                        "minecraft:bone", "minecraft:string", "minecraft:leather",
                        "minecraft:rotten_flesh", "minecraft:spider_eye", "minecraft:gunpowder"
                };
                case EXPLORER -> new String[] {
                        "minecraft:quartz", "minecraft:obsidian", "minecraft:ender_pearl",
                        "minecraft:amethyst_shard", "minecraft:prismarine_shard"
                };
            };

            String[] rareLoot = switch (ai.role) {
                case MINER -> new String[] {
                        "minecraft:diamond", "minecraft:emerald", "minecraft:ancient_debris",
                        "minecraft:netherite_scrap", "minecraft:diamond_block"
                };
                case FARMER -> new String[] {
                        "minecraft:golden_apple", "minecraft:golden_carrot",
                        "minecraft:enchanted_golden_apple"
                };
                case HUNTER -> new String[] {
                        "minecraft:totem_of_undying", "minecraft:shulker_shell",
                        "minecraft:phantom_membrane", "minecraft:enchanted_golden_apple"
                };
                case EXPLORER -> new String[] {
                        "minecraft:elytra", "minecraft:shulker_shell",
                        "minecraft:netherite_scrap", "minecraft:totem_of_undying"
                };
            };

            double rareChance = Math.min(0.075, 0.012 + ai.level() * 0.0012);
            boolean rare = random.nextDouble() < rareChance;
            String itemId = rare
                    ? rareLoot[random.nextInt(rareLoot.length)]
                    : commonLoot[random.nextInt(commonLoot.length)];
            int amount = rare ? 1 : random.nextInt(2, 5);

            ai.collect(itemId, amount);
            ai.experience += 30L + amount * 8L;
            ai.actions++;
            if (rare) ai.rareLootFinds++;

            MarketItem marketItem = marketItem(itemId);
            // Gathering increases available supply; it is not a completed market trade.
            marketItem.supply += amount;

            // Experienced players occasionally sell common resources to fund
            // upgrades. Rare drops stay in their inventory as their trophy loot.
            if (ai.actions % 3L == 0L && ai.itemCount() >= 18) settleAiInventory(ai);
        }
    }

    private void settleAiInventory(OfflinePlayerAI ai) {
        String itemId = ai.inventory.entrySet().stream()
                .filter(entry -> entry.getValue() >= 4)
                .filter(entry -> !isRareAiLoot(entry.getKey()))
                .min(Comparator.comparingDouble(entry -> marketItem(entry.getKey()).price))
                .map(Map.Entry::getKey)
                .orElse(null);
        if (itemId == null) return;

        int stock = ai.inventory.getOrDefault(itemId, 0);
        int amount = Math.max(1, stock / 2);
        if (stock <= amount) ai.inventory.remove(itemId);
        else ai.inventory.put(itemId, stock - amount);

        MarketItem marketItem = marketItem(itemId);
        ai.balance = round(ai.balance + marketItem.price * amount * 0.78);
        marketItem.recordTrade(amount);
    }

    private boolean isRareAiLoot(String itemId) {
        return itemId.endsWith(":diamond")
                || itemId.endsWith(":emerald")
                || itemId.endsWith(":ancient_debris")
                || itemId.endsWith(":netherite_scrap")
                || itemId.endsWith(":diamond_block")
                || itemId.endsWith(":golden_apple")
                || itemId.endsWith(":golden_carrot")
                || itemId.endsWith(":enchanted_golden_apple")
                || itemId.endsWith(":totem_of_undying")
                || itemId.endsWith(":shulker_shell")
                || itemId.endsWith(":phantom_membrane")
                || itemId.endsWith(":elytra");
    }

    public String aiPlayersText() {
        StringBuilder text = new StringBuilder("§b§lJMB AI SURVIVORS§r\n")
                .append("§7Virtual survival profiles · fully offline · low CPU mode\n");
        for (OfflinePlayerAI ai : aiPlayers) {
            String loot = ai.inventory.entrySet().stream()
                    .sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                    .limit(4)
                    .map(entry -> shortId(entry.getKey()) + " x" + entry.getValue())
                    .reduce((left, right) -> left + ", " + right)
                    .orElse("gathering supplies");
            text.append("\n§b").append(ai.name).append(" §7· §e").append(ai.roleName().toUpperCase(Locale.ROOT))
                    .append(" §7Lv.§f").append(ai.level())
                    .append("\n§7Wallet: §a$").append(money(ai.balance))
                    .append(" §7· Actions: §f").append(ai.actions)
                    .append(" §7· Rare finds: §d").append(ai.rareLootFinds)
                    .append("\n§7Loot: §f").append(loot).append("\n");
        }
        text.append("\n§8These are simulated AI profiles, not extra connected human accounts.");
        return text.toString();
    }

    private MarketItem chooseItemFor(OfflineTraderAI trader, Set<String> unavailable) {
        MarketItem best = null;
        double bestScore = -Double.MAX_VALUE;
        Map<String, Integer> inventory = inventoryFor(trader.name);

        for (MarketItem candidate : market.values()) {
            if (unavailable != null && unavailable.contains(candidate.id)) continue;
            int stock = inventory.getOrDefault(candidate.id, 0);
            int target = trader.targetStock(candidate.id, candidate.basePrice);
            double score = trader.score(candidate, stock)
                    + ThreadLocalRandom.current().nextDouble(-0.08, 0.08);
            if (stock > target + 1) score += 0.12;
            if (stock < target - 1) score -= 0.02;
            if (score > bestScore) {
                best = candidate;
                bestScore = score;
            }
        }
        return best;
    }

    private void initializeBots() {
        ThreadLocalRandom random = ThreadLocalRandom.current();
        for (OfflineTraderAI trader : traders) {
            botMoney.putIfAbsent(trader.name, 1_000_000.0);
            Map<String, Integer> inventory = inventoryFor(trader.name);
            for (MarketItem item : market.values()) {
                if (!inventory.containsKey(item.id)) {
                    int target = trader.targetStock(item.id, item.basePrice);
                    int initial = Math.max(0, target + random.nextInt(-Math.max(2, target / 5), Math.max(3, target / 5) + 1));
                    inventory.put(item.id, initial);
                }
            }
        }
    }

    private Map<String, Integer> inventoryFor(String traderName) {
        return botInventory.computeIfAbsent(traderName, ignored -> new HashMap<>());
    }

    private void matchOrders() {
        if (orders.isEmpty() || listings.isEmpty()) return;

        List<Order> sortedOrders = new ArrayList<>(orders);
        sortedOrders.sort(Comparator
                .comparingDouble((Order order) -> order.maxUnitPrice).reversed()
                .thenComparingLong(order -> order.id));

        // Index and sort asks once. The previous implementation streamed the
        // complete listing collection again for every matching order.
        Map<String, List<Listing>> asksByItem = new HashMap<>();
        long now = System.currentTimeMillis();
        for (Listing listing : listings) {
            if (listing.amount > 0 && (listing.expiresAt <= 0 || listing.expiresAt > now)) {
                asksByItem.computeIfAbsent(listing.item, ignored -> new ArrayList<>()).add(listing);
            }
        }
        for (List<Listing> asks : asksByItem.values()) {
            asks.sort(Comparator.comparingDouble((Listing listing) -> listing.unitPrice)
                    .thenComparingLong(listing -> listing.id));
        }

        for (Order order : sortedOrders) {
            if (order.amount <= 0 || (order.expiresAt > 0 && order.expiresAt <= now)) continue;
            List<Listing> asks = asksByItem.get(order.item);
            if (asks == null) continue;
            boolean buyerIsBot = isBot(order);
            Account buyerAccount = buyerIsBot ? null : accountForOrder(order);
            if (!buyerIsBot && buyerAccount == null) continue;

            for (Listing best : asks) {
                if (order.amount <= 0) break;
                if (best.amount <= 0) continue;
                if (best.unitPrice > order.maxUnitPrice) break;
                if (sameOwner(order, best)) continue;

                boolean sellerIsBot = isBot(best);
                Account sellerAccount = sellerIsBot ? null : accountForListing(best);
                if (!sellerIsBot && sellerAccount == null) continue;

                int quantity = Math.min(order.amount, best.amount);
                double reserved = round(order.maxUnitPrice * quantity);
                double total = round(best.unitPrice * quantity);
                if (order.escrowRemaining + 0.0001 < reserved || total > reserved + 0.0001) continue;

                order.escrowRemaining = round(order.escrowRemaining - reserved);
                double refund = round(reserved - total);
                if (buyerIsBot) {
                    botMoney.merge(order.buyer, refund, Double::sum);
                    inventoryFor(order.buyer).merge(order.item, quantity, Integer::sum);
                } else {
                    buyerAccount.balance = round(buyerAccount.balance + refund);
                    buyerAccount.totalSpent = round(buyerAccount.totalSpent + total);
                    buyerAccount.trades++;
                    deliver(buyerAccount.uuid, order.item, quantity);
                }

                if (sellerIsBot) {
                    botMoney.merge(best.seller, total, Double::sum);
                } else {
                    sellerAccount.balance = round(sellerAccount.balance + total);
                    sellerAccount.totalEarned = round(sellerAccount.totalEarned + total);
                    sellerAccount.trades++;
                }

                order.amount -= quantity;
                best.amount -= quantity;
                MarketItem traded = market.get(order.item);
                if (traded != null) {
                    traded.demand = Math.max(0.0, traded.demand - quantity);
                    traded.supply = Math.max(0.0, traded.supply - quantity);
                    traded.recordTrade(quantity);
                }
            }
        }

        for (Order order : orders) {
            if (order.amount <= 0 && order.escrowRemaining > 0.0) refundOrder(order);
        }
        orders.removeIf(order -> order.amount <= 0 && order.escrowRemaining <= 0.0);
        listings.removeIf(listing -> listing.amount <= 0);
    }

    public void register(ServerPlayer player, MinecraftServer minecraftServer) {
        server = minecraftServer;
        registerPlayer(player);
    }

    private void registerPlayer(ServerPlayer player) {
        Account account = accounts.get(player.getUUID());
        boolean changed = false;
        if (account == null) {
            accounts.put(player.getUUID(), new Account(player.getUUID(), player.getScoreboardName(), STARTING_BALANCE));
            changed = true;
        } else if (!account.name.equals(player.getScoreboardName())) {
            account.name = player.getScoreboardName();
            for (Listing listing : listings) {
                if (player.getUUID().equals(listing.sellerUuid)) listing.seller = account.name;
            }
            for (Order order : orders) {
                if (player.getUUID().equals(order.buyerUuid)) order.buyer = account.name;
            }
            changed = true;
        }
        int delivered = claimMailbox(player);
        // claimMailbox persists successful deliveries itself; only save here for a
        // newly-created or renamed account when no items were delivered.
        if (changed && delivered == 0) save();
    }

    public Account account(ServerPlayer player) {
        registerPlayer(player);
        return accounts.get(player.getUUID());
    }

    public String balanceText(String playerName) {
        if (playerName == null || playerName.isBlank()) return null;
        Account target = accountByName(playerName.trim());
        if (target == null) return null;
        return "§6§lJMB PLAYER BALANCE§r\n"
                + "§7Player: §f" + target.name
                + "\n§7Balance: §a$" + String.format(Locale.US, "%,.2f", target.balance);
    }

    public void pay(ServerPlayer from, ServerPlayer to, double amount) {
        if (!Double.isFinite(amount) || amount <= 0) throw new IllegalArgumentException("Enter a valid amount.");
        if (from.getUUID().equals(to.getUUID())) throw new IllegalArgumentException("You cannot pay yourself.");
        Account sender = account(from);
        Account receiver = account(to);
        if (sender.balance < amount) throw new IllegalArgumentException("Insufficient funds.");
        double newSenderBalance = round(sender.balance - amount);
        double newReceiverBalance = round(receiver.balance + amount);
        double newTotalSpent = round(sender.totalSpent + amount);
        double newTotalEarned = round(receiver.totalEarned + amount);
        if (!Double.isFinite(newSenderBalance) || !Double.isFinite(newReceiverBalance)
                || !Double.isFinite(newTotalSpent) || !Double.isFinite(newTotalEarned)) {
            throw new IllegalArgumentException("That payment is too large to process safely.");
        }
        sender.balance = newSenderBalance;
        receiver.balance = newReceiverBalance;
        sender.totalSpent = newTotalSpent;
        receiver.totalEarned = newTotalEarned;
        sender.trades++;
        receiver.trades++;
        save();
    }

    public double sell(ServerPlayer player, String requestedItem, int amount) {
        String itemId = normalizeItemId(requestedItem);
        if (amount <= 0) throw new IllegalArgumentException("Amount must be positive.");
        if (!market.containsKey(itemId)) {
            throw new IllegalArgumentException("That item is not listed in the JMB market.");
        }
        Item item = item(itemId);
        if (item == null) throw new IllegalArgumentException("Unknown item: " + itemId);

        ItemStack held = player.getMainHandItem();
        if (held.isEmpty() || !BuiltInRegistries.ITEM.getKey(held.getItem()).toString().equals(itemId)) {
            throw new IllegalArgumentException("Hold the item you want to sell in your main hand.");
        }
        if (held.getCount() < amount) throw new IllegalArgumentException("You are not holding that many items.");

        held.shrink(amount);
        double payout = creditSale(account(player), itemId, amount);
        save();
        return payout;
    }

    public double sellAll(ServerPlayer player) {
        Account seller = account(player);
        double total = 0.0;
        int totalItems = 0;
        for (int slot = 0; slot < Math.min(36, player.getInventory().getContainerSize()); slot++) {
            ItemStack stack = player.getInventory().getItem(slot);
            if (stack.isEmpty()) continue;
            String itemId = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
            if (!market.containsKey(itemId)) continue;
            int amount = stack.getCount();
            ItemStack removed = player.getInventory().removeItem(slot, amount);
            if (removed.isEmpty()) continue;
            total += creditSale(seller, itemId, removed.getCount());
            totalItems += removed.getCount();
        }
        if (totalItems == 0) throw new IllegalArgumentException("You have no supported market items in your inventory.");
        save();
        return round(total);
    }

    private double creditSale(Account seller, String itemId, int amount) {
        MarketItem item = marketItem(itemId);
        double basePayout = item.price * amount * SELL_PAYOUT;
        boolean jobMatch = jobMatches(seller.job, itemId);
        double multiplier = jobMatch ? 1.0 + Math.min(0.25, seller.jobLevel() * 0.01) : 1.0;
        double payout = round(basePayout * multiplier);
        seller.balance = round(seller.balance + payout);
        seller.totalEarned = round(seller.totalEarned + payout);
        seller.trades++;
        seller.jobXp += jobMatch ? amount : Math.max(1, amount / 8);
        item.supply += amount;
        item.recordTrade(amount);
        return payout;
    }

    public double worthInHand(ServerPlayer player) {
        ItemStack held = player.getMainHandItem();
        if (held.isEmpty()) return 0.0;
        String itemId = BuiltInRegistries.ITEM.getKey(held.getItem()).toString();
        MarketItem marketItem = market.get(itemId);
        if (marketItem == null) return 0.0;
        Account seller = account(player);
        double multiplier = jobMatches(seller.job, itemId)
                ? 1.0 + Math.min(0.25, seller.jobLevel() * 0.01) : 1.0;
        return round(marketItem.price * held.getCount() * SELL_PAYOUT * multiplier);
    }

    public double shopBuy(ServerPlayer player, String requestedItem, int amount) {
        String itemId = normalizeItemId(requestedItem);
        Item item = item(itemId);
        if (item == null || !market.containsKey(itemId) || amount <= 0 || amount > 2304) {
            throw new IllegalArgumentException("That item is not available in the JMB shop (maximum 2304 items).");
        }

        MarketItem marketItem = market.get(itemId);
        double total = round(marketItem.price * amount * SHOP_MARKUP);
        Account buyer = account(player);
        if (buyer.balance < total) throw new IllegalArgumentException("Insufficient balance.");

        buyer.balance = round(buyer.balance - total);
        buyer.totalSpent = round(buyer.totalSpent + total);
        buyer.trades++;
        giveItems(player, item, itemId, amount);
        marketItem.demand += amount;
        marketItem.recordTrade(amount);
        save();
        return total;
    }

    public long list(ServerPlayer player, String requestedItem, int amount, double price) {
        if (listings.size() >= MAX_ACTIVE_LISTINGS) {
            throw new IllegalArgumentException("The auction house is full. Try again after a listing expires or sells.");
        }
        String itemId = normalizeItemId(requestedItem);
        Item item = item(itemId);
        if (item == null || amount <= 0 || amount > 2304 || !Double.isFinite(price) || price <= 0) {
            throw new IllegalArgumentException("Invalid listing.");
        }
        ItemStack held = player.getMainHandItem();
        if (held.isEmpty() || !BuiltInRegistries.ITEM.getKey(held.getItem()).toString().equals(itemId)
                || held.getCount() < amount) {
            throw new IllegalArgumentException("Hold enough of that item in your main hand.");
        }

        account(player);
        held.shrink(amount);
        long id = nextId++;
        listings.add(new Listing(id, player.getScoreboardName(), player.getUUID(),
                itemId, amount, round(price)));
        MarketItem listedMarketItem = market.get(itemId);
        if (listedMarketItem != null) listedMarketItem.supply += amount;
        matchOrders();
        save();
        return id;
    }

    public boolean buyListing(ServerPlayer player, long id) {
        return buyListing(player, id, -1);
    }

    public boolean buyListing(ServerPlayer player, long id, int requestedAmount) {
        Listing listing = listings.stream().filter(entry -> entry.id == id).findFirst().orElse(null);
        if (listing == null || listing.amount <= 0 || ownsListing(listing, player)
                || (listing.expiresAt > 0 && listing.expiresAt <= System.currentTimeMillis())) return false;

        int quantity = requestedAmount < 0 ? listing.amount : Math.min(requestedAmount, listing.amount);
        if (quantity <= 0) return false;
        Account buyer = account(player);
        Account seller = isBot(listing) ? null : accountForListing(listing);
        if (!isBot(listing) && seller == null) return false;

        double total = round(quantity * listing.unitPrice);
        if (buyer.balance < total) return false;
        Item item = item(listing.item);
        if (item == null) return false;

        buyer.balance = round(buyer.balance - total);
        buyer.totalSpent = round(buyer.totalSpent + total);
        buyer.trades++;
        if (isBot(listing)) botMoney.merge(listing.seller, total, Double::sum);
        else {
            seller.balance = round(seller.balance + total);
            seller.totalEarned = round(seller.totalEarned + total);
            seller.trades++;
        }

        listing.amount -= quantity;
        deliver(player.getUUID(), listing.item, quantity);
        claimMailbox(player);
        MarketItem traded = market.get(listing.item);
        if (traded != null) {
            traded.supply = Math.max(0.0, traded.supply - quantity);
            traded.demand += quantity;
            traded.recordTrade(quantity);
        }
        listings.removeIf(entry -> entry.amount <= 0);
        matchOrders();
        save();
        return true;
    }

    public boolean cancelListing(ServerPlayer player, long id) {
        Listing listing = listings.stream().filter(entry -> entry.id == id).findFirst().orElse(null);
        if (listing == null || !ownsListing(listing, player)) return false;
        MarketItem listedMarketItem = market.get(listing.item);
        if (listedMarketItem != null) {
            listedMarketItem.supply = Math.max(0.0, listedMarketItem.supply - listing.amount);
        }
        listings.remove(listing);
        deliver(player.getUUID(), listing.item, listing.amount);
        claimMailbox(player);
        save();
        return true;
    }

    public long createOrder(ServerPlayer player, String requestedItem, int amount, double maxPrice) {
        if (orders.size() >= MAX_ACTIVE_ORDERS) {
            throw new IllegalArgumentException("The order book is full. Cancel or wait for an order to expire.");
        }
        String itemId = normalizeItemId(requestedItem);
        if (item(itemId) == null || amount <= 0 || amount > 2304
                || !Double.isFinite(maxPrice) || maxPrice <= 0) {
            throw new IllegalArgumentException("Invalid order.");
        }

        double normalizedMaxPrice = round(maxPrice);
        double reserve = round(amount * normalizedMaxPrice);
        if (!Double.isFinite(reserve) || reserve <= 0) {
            throw new IllegalArgumentException("That order value is too large to reserve safely.");
        }
        Account buyer = account(player);
        if (buyer.balance < reserve) throw new IllegalArgumentException("You need $" + String.format(Locale.US, "%.2f", reserve) + " to reserve this order.");

        buyer.balance = round(buyer.balance - reserve);
        long id = nextId++;
        orders.add(new Order(id, player.getScoreboardName(), player.getUUID(), itemId, amount,
                normalizedMaxPrice, reserve, System.currentTimeMillis() + Order.LIFETIME_MILLIS));
        MarketItem orderedMarketItem = market.get(itemId);
        if (orderedMarketItem != null) orderedMarketItem.demand += amount;
        matchOrders();
        save();
        return id;
    }

    public boolean cancelOrder(ServerPlayer player, long id) {
        Order order = orders.stream().filter(entry -> entry.id == id).findFirst().orElse(null);
        if (order == null || !ownsOrder(order, player)) return false;
        if (!refundOrder(order)) return false;
        orders.remove(order);
        save();
        return true;
    }

    private boolean refundOrder(Order order) {
        double refund = Math.max(0.0, order.escrowRemaining);
        if (isBot(order)) {
            botMoney.merge(order.buyer, refund, Double::sum);
        } else {
            Account buyer = accountForOrder(order);
            if (buyer == null) {
                System.err.println("[JMB DonutSMP] Keeping order #" + order.id
                        + " because its owner account could not be resolved for an escrow refund.");
                return false;
            }
            double updatedBalance = round(buyer.balance + refund);
            if (!Double.isFinite(updatedBalance)) return false;
            buyer.balance = updatedBalance;
        }
        if (order.amount > 0) {
            MarketItem item = market.get(order.item);
            if (item != null) item.demand = Math.max(0.0, item.demand - order.amount);
        }
        order.escrowRemaining = 0;
        order.amount = 0;
        return true;
    }

    private boolean expireStaleOrdersAndListings() {
        long now = System.currentTimeMillis();
        boolean changed = false;
        // Iterator removal avoids allocating defensive-copy lists each pass.
        for (java.util.Iterator<Order> iterator = orders.iterator(); iterator.hasNext();) {
            Order order = iterator.next();
            if (order.expiresAt > 0 && order.expiresAt <= now && refundOrder(order)) {
                iterator.remove();
                changed = true;
            }
        }
        for (java.util.Iterator<Listing> iterator = listings.iterator(); iterator.hasNext();) {
            Listing listing = iterator.next();
            if (listing.expiresAt > 0 && listing.expiresAt <= now && returnListing(listing)) {
                iterator.remove();
                changed = true;
            }
        }
        return changed;
    }

    private boolean returnListing(Listing listing) {
        if (isBot(listing)) {
            inventoryFor(listing.seller).merge(listing.item, listing.amount, Integer::sum);
        } else {
            UUID ownerId = listing.sellerUuid;
            if (ownerId == null) {
                Account seller = accountByName(listing.seller);
                if (seller == null) {
                    System.err.println("[JMB DonutSMP] Keeping expired legacy listing #" + listing.id
                            + " because its old username cannot be mapped to an account.");
                    return false;
                }
                ownerId = seller.uuid;
            }
            deliver(ownerId, listing.item, listing.amount);
        }
        MarketItem listedMarketItem = market.get(listing.item);
        if (listedMarketItem != null) {
            listedMarketItem.supply = Math.max(0.0, listedMarketItem.supply - listing.amount);
        }
        return true;
    }

    private void deliver(UUID owner, String itemId, int amount) {
        if (amount <= 0) return;
        mailbox.add(new MailEntry(owner, itemId, amount));
        if (server != null) {
            ServerPlayer online = server.getPlayerList().getPlayer(owner);
            if (online != null) claimMailbox(online);
        }
    }

    public int claimMailbox(ServerPlayer player) {
        int delivered = 0;
        for (int i = 0; i < mailbox.size();) {
            MailEntry entry = mailbox.get(i);
            if (!entry.owner.equals(player.getUUID())) {
                i++;
                continue;
            }

            Item item = item(entry.item);
            if (item == null) {
                // Keep unsupported items queued until their registry is available again.
                i++;
                continue;
            }

            int remaining = entry.amount;
            while (remaining > 0) {
                int stackSize = Math.min(remaining, item.getDefaultMaxStackSize());
                ItemStack stack = new ItemStack(item, stackSize);
                player.getInventory().add(stack);
                int inserted = stackSize - stack.getCount();
                delivered += inserted;
                remaining -= inserted;
                if (inserted == 0) break;
            }

            if (remaining <= 0) mailbox.remove(i);
            else {
                entry.amount = remaining;
                i++;
            }
        }
        if (delivered > 0) save();
        return delivered;
    }

    public String mailText(ServerPlayer player) {
        long total = mailbox.stream().filter(entry -> entry.owner.equals(player.getUUID()))
                .mapToLong(entry -> entry.amount).sum();
        long unavailable = mailbox.stream()
                .filter(entry -> entry.owner.equals(player.getUUID()))
                .filter(entry -> item(entry.item) == null)
                .mapToLong(entry -> entry.amount).sum();
        if (total == 0) return "§6§lJMB MAILBOX§r\n§7Your mailbox is empty.";
        String message = "§a" + total + " item(s) are waiting. Use /mail to claim what fits in your inventory.";
        if (unavailable > 0) message += "\n§e" + unavailable
                + " item(s) need their content mod to be installed before they can be claimed.";
        return "§6§lJMB MAILBOX§r\n" + message;
    }

    public String dashboardStatus() {
        int onlinePlayers = server == null ? 0 : server.getPlayerList().getPlayerCount();
        long now = System.currentTimeMillis();
        long activeListings = listings.stream().filter(listing -> listing.amount > 0)
                .filter(listing -> listing.expiresAt <= 0 || listing.expiresAt > now).count();
        long activeOrders = orders.stream().filter(order -> order.amount > 0)
                .filter(order -> order.expiresAt <= 0 || order.expiresAt > now).count();
        return "§bONLINE §f" + onlinePlayers
                + " §8│ §dAUCTIONS §f" + activeListings
                + " §8│ §6BUY ORDERS §f" + activeOrders;
    }

    public String marketText() {
        StringBuilder text = new StringBuilder("§6§lJMB LIVE MARKET§r\n§7Prices change with supply, demand and trader activity.\n");
        market.values().stream()
                .sorted(Comparator.comparingLong((MarketItem item) -> item.volume).reversed()
                        .thenComparing(item -> item.id))
                .limit(36)
                .forEach(item -> text.append("§e").append(shortId(item.id))
                        .append(" §a$").append(money(item.price))
                        .append(" §7(").append(trendText(item.trend())).append("§7)")
                        .append(" §8· volume ").append(item.volume).append("\n"));
        text.append("§8Use /market <item> for details.");
        return text.toString();
    }

    public String marketText(String requestedItem) {
        String itemId = normalizeItemId(requestedItem);
        if (item(itemId) == null) return "§cUnknown Minecraft item: " + requestedItem;
        MarketItem item = market.get(itemId);
        if (item == null) return "§cNo JMB market price is configured for " + shortId(itemId) + ".";
        return "§6§l" + shortId(item.id) + " MARKET DATA§r\n"
                + "§7Current: §a$" + money(item.price) + "\n"
                + "§7Base: §f$" + money(item.basePrice) + "\n"
                + "§7Trend: " + trendText(item.trend()) + "\n"
                + "§7Demand: §e" + money(item.demand) + " §7· Supply: §b" + money(item.supply) + "\n"
                + "§7Completed trades: §f" + item.trades + " §7· Traded units: §f" + item.volume + "\n"
                + "§7Lowest ask: §a$" + lowestAsk(item.id) + "\n"
                + "§7Highest bid: §b$" + highestBid(item.id);
    }

    private String lowestAsk(String itemId) {
        return listings.stream().filter(listing -> listing.expiresAt <= 0 || listing.expiresAt > System.currentTimeMillis())
                .filter(listing -> listing.item.equals(itemId))
                .map(listing -> listing.unitPrice).min(Double::compareTo)
                .map(JmbMarket::money).orElse("—");
    }

    private String highestBid(String itemId) {
        return orders.stream().filter(order -> order.expiresAt <= 0 || order.expiresAt > System.currentTimeMillis())
                .filter(order -> order.item.equals(itemId))
                .map(order -> order.maxUnitPrice).max(Double::compareTo)
                .map(JmbMarket::money).orElse("—");
    }

    public String ahText() {
        return ahText(null);
    }

    public String ahText(String search) {
        String filter = search == null ? "" : search.trim().toLowerCase(Locale.ROOT);
        StringBuilder text = new StringBuilder("§6§lJMB AUCTION HOUSE §8· §7LIVE§r\n")
                .append("§7Sorted by lowest price · listings expire after 72 hours.\n");
        List<Listing> active = listings.stream()
                .filter(listing -> listing.amount > 0)
                .filter(listing -> listing.expiresAt <= 0 || listing.expiresAt > System.currentTimeMillis())
                .filter(listing -> filter.isEmpty() || listing.item.toLowerCase(Locale.ROOT).contains(filter)
                        || shortId(listing.item).toLowerCase(Locale.ROOT).contains(filter))
                .sorted(Comparator.comparingDouble((Listing listing) -> listing.unitPrice)
                        .thenComparingLong(listing -> listing.id))
                .toList();
        if (active.isEmpty()) {
            text.append(filter.isEmpty() ? "§7No active listings yet." : "§7No listings match §f" + search + "§7.");
        } else {
            active.stream().limit(20).forEach(listing ->
                    text.append("\n§e#").append(listing.id).append(" §f").append(shortId(listing.item))
                            .append(" §7x").append(listing.amount).append(" §a$").append(money(listing.unitPrice))
                            .append(" §8by ").append(listing.seller)
                            .append(" §7· ").append(remainingTime(listing.expiresAt)));
        }
        text.append("\n\n§b/ah buy <id> [amount] §8· §b/ah mine")
                .append("\n§b/ah search <item> §8· §b/ah list <item> <amount> <price>");
        return text.toString();
    }

    public String myOrdersText(ServerPlayer player) {
        StringBuilder text = new StringBuilder("§6§lYOUR BUY ORDERS§r\n");
        List<Order> mine = orders.stream()
                .filter(order -> order.amount > 0)
                .filter(order -> order.expiresAt <= 0 || order.expiresAt > System.currentTimeMillis())
                .filter(order -> ownsOrder(order, player))
                .sorted(Comparator.comparingDouble((Order order) -> order.maxUnitPrice).reversed()
                        .thenComparingLong(order -> order.id))
                .toList();
        if (mine.isEmpty()) return text.append("§7You have no active buy orders.").toString();
        mine.forEach(order -> text.append("\n§e#").append(order.id).append(" §f")
                .append(shortId(order.item)).append(" §7x").append(order.amount)
                .append(" §b≤$").append(money(order.maxUnitPrice))
                .append(" §7· escrow $").append(money(order.escrowRemaining))
                .append(" §8· ").append(remainingTime(order.expiresAt)));
        text.append("\n§8Cancel with /ordercancel <id>.");
        return text.toString();
    }

    private static String remainingTime(long expiresAt) {
        if (expiresAt <= 0) return "no expiry";
        long seconds = Math.max(0L, (expiresAt - System.currentTimeMillis()) / 1000L);
        long hours = seconds / 3600L;
        long minutes = (seconds % 3600L) / 60L;
        return hours > 0 ? hours + "h " + minutes + "m left" : Math.max(1L, minutes) + "m left";
    }

    public String myListingsText(ServerPlayer player) {
        StringBuilder text = new StringBuilder("§6§lYOUR AUCTION LISTINGS§r\n");
        List<Listing> mine = listings.stream()
                .filter(listing -> listing.amount > 0)
                .filter(listing -> listing.expiresAt <= 0 || listing.expiresAt > System.currentTimeMillis())
                .filter(listing -> ownsListing(listing, player)).toList();
        if (mine.isEmpty()) return text.append("§7You have no active listings.").toString();
        mine.forEach(listing -> text.append("§e#").append(listing.id).append(" §f")
                .append(shortId(listing.item)).append(" §7x").append(listing.amount)
                .append(" §a$").append(money(listing.unitPrice)).append("\n"));
        text.append("§8Cancel with /ah cancel <id>.");
        return text.toString();
    }

    public String orderText() {
        StringBuilder text = new StringBuilder("§6§lJMB BUY ORDERS §8· §7LIVE§r\n");
        List<Order> active = orders.stream()
                .filter(order -> order.amount > 0)
                .filter(order -> order.expiresAt <= 0 || order.expiresAt > System.currentTimeMillis())
                .sorted(Comparator.comparingDouble((Order order) -> order.maxUnitPrice).reversed()
                        .thenComparingLong(order -> order.id))
                .toList();
        if (active.isEmpty()) return text.append("§7No active orders.").toString();
        active.stream().limit(20).forEach(order ->
                text.append("\n§e#").append(order.id).append(" §f").append(shortId(order.item))
                        .append(" §7x").append(order.amount).append(" §b≤$").append(money(order.maxUnitPrice))
                        .append(" §8by ").append(order.buyer)
                        .append(" §7· ").append(remainingTime(order.expiresAt)));
        text.append("\n\n§8Use /orders mine to view your orders · /ordercancel <id> to cancel.");
        return text.toString();
    }

    public String traderText() {
        StringBuilder text = new StringBuilder("§6§lOFFLINE TRADER AI§r\n§7All agents run locally. No API or internet connection is used.\n");
        for (OfflineTraderAI trader : traders) {
            int totalStock = inventoryFor(trader.name).values().stream().mapToInt(Integer::intValue).sum();
            long asks = listings.stream().filter(listing -> listing.seller.equalsIgnoreCase(trader.name)).count();
            long bids = orders.stream().filter(order -> order.buyer.equalsIgnoreCase(trader.name)).count();
            text.append("\n§e").append(trader.name).append(" §7· $")
                    .append(money(botMoney.getOrDefault(trader.name, 0.0)))
                    .append("\n§f").append(trader.description())
                    .append("\n§7Stock: §f").append(totalStock)
                    .append(" §7· asks: §f").append(asks)
                    .append(" §7· bids: §f").append(bids).append("\n");
        }
        return text.toString();
    }

    public List<Account> balances() {
        return accounts.values().stream()
                .sorted((left, right) -> Double.compare(right.balance, left.balance)).toList();
    }

    public void give(ServerPlayer player, double amount) {
        if (!Double.isFinite(amount) || amount <= 0) throw new IllegalArgumentException("Amount must be positive.");
        Account account = account(player);
        double updatedBalance = round(account.balance + amount);
        if (!Double.isFinite(updatedBalance)) throw new IllegalArgumentException("That amount exceeds the wallet limit.");
        account.balance = updatedBalance;
        save();
    }

    public boolean claimDaily(ServerPlayer player) {
        Account account = account(player);
        long today = LocalDate.now(ZoneOffset.UTC).toEpochDay();
        if (account.lastDailyDay == today) return false;
        account.dailyStreak = account.lastDailyDay == today - 1 ? account.dailyStreak + 1 : 1;
        account.lastDailyDay = today;
        double reward = 250.0 + Math.min(250.0, Math.max(0, account.dailyStreak - 1) * 25.0);
        account.balance = round(account.balance + reward);
        account.totalEarned = round(account.totalEarned + reward);
        account.crateKeys++;
        save();
        player.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                "§6Daily reward: §a$" + money(reward) + " §7· streak §e" + account.dailyStreak
                        + " §7· +1 crate key"));
        return true;
    }

    public String dailyText(ServerPlayer player) {
        Account account = account(player);
        long today = LocalDate.now(ZoneOffset.UTC).toEpochDay();
        if (account.lastDailyDay == today) {
            return "§6§lDAILY REWARD§r\n§aAlready claimed today. §7Current streak: §e" + account.dailyStreak;
        }
        int nextStreak = account.lastDailyDay == today - 1 ? account.dailyStreak + 1 : 1;
        double reward = 250.0 + Math.min(250.0, Math.max(0, nextStreak - 1) * 25.0);
        return "§6§lDAILY REWARD§r\n§7Next reward: §a$" + money(reward)
                + " §7+ §e1 crate key\n§7Current streak: §e" + account.dailyStreak
                + "\n§7Use /daily to claim.";
    }

    public String chooseJob(ServerPlayer player, String requestedJob) {
        String job = requestedJob.toLowerCase(Locale.ROOT);
        if (!List.of("miner", "farmer", "hunter", "trader").contains(job)) {
            throw new IllegalArgumentException("Choose miner, farmer, hunter or trader.");
        }
        Account account = account(player);
        if (account.job.equals(job)) return "§eYou already work as a " + job + ".";
        if (!account.job.equals("none")) {
            if (account.balance < 250.0) throw new IllegalArgumentException("Changing jobs costs $250.");
            account.balance = round(account.balance - 250.0);
            account.totalSpent = round(account.totalSpent + 250.0);
        }
        account.job = job;
        save();
        return "§aYour job is now §e" + job + "§a. Earn job XP by selling matching items.";
    }

    public String jobText(ServerPlayer player) {
        Account account = account(player);
        double bonus = Math.min(25.0, account.jobLevel());
        return "§6§lJMB JOBS§r\n§7Current job: §e" + account.job
                + "\n§7Level: §e" + account.jobLevel() + " §7· XP: §f" + account.jobXp
                + "\n§7Current matching-sale bonus: §a" + String.format(Locale.US, "%.0f", bonus) + "%"
                + "\n§8Jobs: miner, farmer, hunter, trader. Change jobs for $250.";
    }

    private boolean jobMatches(String job, String itemId) {
        String id = shortId(itemId);
        return switch (job) {
            case "miner" -> id.contains("ore") || List.of("diamond", "emerald", "iron_ingot", "gold_ingot",
                    "copper_ingot", "coal", "redstone", "lapis_lazuli", "quartz", "amethyst_shard",
                    "ancient_debris", "netherite_scrap", "netherite_ingot", "cobblestone", "obsidian").contains(id);
            case "farmer" -> List.of("wheat", "carrot", "potato", "beetroot", "melon_slice", "pumpkin",
                    "sugar_cane", "cactus", "apple", "bread", "hay_block", "baked_potato").contains(id);
            case "hunter" -> List.of("rotten_flesh", "bone", "string", "gunpowder", "spider_eye",
                    "ender_pearl", "slime_ball", "leather", "blaze_rod", "blaze_powder", "ghast_tear").contains(id);
            case "trader" -> true;
            default -> false;
        };
    }

    public String statsText(ServerPlayer player) {
        Account account = account(player);
        return "§6§l" + account.name.toUpperCase(Locale.ROOT) + " PROFILE§r\n"
                + "§7Balance: §a$" + money(account.balance)
                + "\n§7Earned: §a$" + money(account.totalEarned)
                + " §7· Spent: §c$" + money(account.totalSpent)
                + "\n§7Trades: §e" + account.trades
                + "\n§7Job: §e" + account.job + " §7(level " + account.jobLevel() + ")"
                + "\n§7Player kills: §c" + account.kills + " §7· Deaths: §f" + account.deaths
                + "\n§7Daily streak: §e" + account.dailyStreak
                + " §7· Crate keys: §e" + account.crateKeys;
    }

    public String crateText(ServerPlayer player) {
        Account account = account(player);
        return "§6§lJMB CRATES§r\n§7Your keys: §e" + account.crateKeys
                + "\n§7Use /crate open to open one key. Daily rewards include one key.";
    }

    public String openCrate(ServerPlayer player) {
        Account account = account(player);
        if (account.crateKeys <= 0) return "§cYou have no crate keys. Claim /daily for another key.";
        account.crateKeys--;
        int roll = ThreadLocalRandom.current().nextInt(100);
        String reward;
        if (roll < 50) {
            double cash = ThreadLocalRandom.current().nextInt(100, 351);
            account.balance = round(account.balance + cash);
            account.totalEarned = round(account.totalEarned + cash);
            reward = "§a$" + money(cash);
        } else {
            String itemId;
            int amount;
            if (roll < 78) { itemId = "minecraft:diamond"; amount = ThreadLocalRandom.current().nextInt(1, 4); }
            else if (roll < 90) { itemId = "minecraft:emerald"; amount = ThreadLocalRandom.current().nextInt(3, 9); }
            else if (roll < 97) { itemId = "minecraft:shulker_shell"; amount = 1; }
            else { itemId = "minecraft:netherite_scrap"; amount = 1; }
            deliver(player.getUUID(), itemId, amount);
            claimMailbox(player);
            reward = "§e" + amount + "x " + shortId(itemId);
        }
        save();
        return "§6§lCRATE OPENED! §rYou won " + reward + "§r.";
    }

    public void placeBounty(ServerPlayer issuer, ServerPlayer target, double amount) {
        if (issuer.getUUID().equals(target.getUUID())) throw new IllegalArgumentException("You cannot place a bounty on yourself.");
        if (!Double.isFinite(amount) || amount < 10.0 || amount > 1_000_000.0) {
            throw new IllegalArgumentException("Bounties must be between $10 and $1,000,000.");
        }
        Account from = account(issuer);
        if (from.balance < amount) throw new IllegalArgumentException("Insufficient balance.");
        double updatedSpent = round(from.totalSpent + amount);
        double updatedBounty = round(bounties.getOrDefault(target.getUUID(), 0.0) + amount);
        if (!Double.isFinite(updatedSpent) || !Double.isFinite(updatedBounty)) {
            throw new IllegalArgumentException("The bounty total is too large to process safely.");
        }
        from.balance = round(from.balance - amount);
        from.totalSpent = updatedSpent;
        bounties.put(target.getUUID(), updatedBounty);
        account(target);
        save();
    }

    public String bountyText() {
        StringBuilder text = new StringBuilder("§6§lJMB BOUNTIES§r\n");
        if (bounties.isEmpty()) return text.append("§7No active player bounties.").toString();
        bounties.entrySet().stream().sorted(Map.Entry.<UUID, Double>comparingByValue().reversed())
                .limit(15).forEach(entry -> {
                    Account target = accounts.get(entry.getKey());
                    String name = target == null ? entry.getKey().toString().substring(0, 8) : target.name;
                    text.append("§e").append(name).append(" §7— §c$").append(money(entry.getValue())).append("\n");
                });
        return text.toString();
    }

    public double onPlayerKill(ServerPlayer killer, ServerPlayer victim) {
        if (killer.getUUID().equals(victim.getUUID())) return 0.0;
        Account hunter = account(killer);
        Account target = account(victim);
        hunter.kills++;
        target.deaths++;
        double reward = bounties.getOrDefault(victim.getUUID(), 0.0);
        if (reward > 0.0) {
            bounties.remove(victim.getUUID());
            hunter.balance = round(hunter.balance + reward);
            hunter.totalEarned = round(hunter.totalEarned + reward);
            hunter.trades++;
            killer.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                    "§6BOUNTY CLAIMED! §a+$" + money(reward) + " §7for eliminating " + victim.getScoreboardName() + "."));
        }
        save();
        return reward;
    }

    public String bountyOf(ServerPlayer player) {
        return "§7Your current bounty: §c$" + money(bounties.getOrDefault(player.getUUID(), 0.0));
    }

    public void setPrice(String requestedItem, double price) {
        if (!Double.isFinite(price) || price <= 0) throw new IllegalArgumentException("Price must be positive.");
        String itemId = normalizeItemId(requestedItem);
        if (item(itemId) == null) throw new IllegalArgumentException("Unknown Minecraft item: " + requestedItem);
        MarketItem item = marketItem(itemId);
        item.price = Math.max(item.basePrice * 0.35, Math.min(item.basePrice * 3.5, price));
        save();
    }

    private Account accountByName(String name) {
        if (name == null) return null;
        return accounts.values().stream()
                .filter(account -> account.name.equalsIgnoreCase(name)).findFirst().orElse(null);
    }

    private Account accountForListing(Listing listing) {
        return listing.sellerUuid != null ? accounts.get(listing.sellerUuid) : accountByName(listing.seller);
    }

    private Account accountForOrder(Order order) {
        return order.buyerUuid != null ? accounts.get(order.buyerUuid) : accountByName(order.buyer);
    }

    private boolean sameOwner(Order order, Listing listing) {
        boolean orderIsBot = isBot(order);
        boolean listingIsBot = isBot(listing);
        if (orderIsBot || listingIsBot) {
            return orderIsBot && listingIsBot && listing.seller.equalsIgnoreCase(order.buyer);
        }
        if (order.buyerUuid != null && listing.sellerUuid != null) {
            return order.buyerUuid.equals(listing.sellerUuid);
        }
        return listing.seller.equalsIgnoreCase(order.buyer);
    }

    private boolean ownsListing(Listing listing, ServerPlayer player) {
        return listing.sellerUuid != null
                ? listing.sellerUuid.equals(player.getUUID())
                : listing.seller.equalsIgnoreCase(player.getScoreboardName());
    }

    private boolean ownsOrder(Order order, ServerPlayer player) {
        return order.buyerUuid != null
                ? order.buyerUuid.equals(player.getUUID())
                : order.buyer.equalsIgnoreCase(player.getScoreboardName());
    }

    private boolean isBot(String name) {
        return name != null && traders.stream().anyMatch(trader -> trader.name.equalsIgnoreCase(name));
    }

    private boolean isBot(Listing listing) {
        return listing.sellerUuid == null && isBot(listing.seller);
    }

    private boolean isBot(Order order) {
        return order.buyerUuid == null && isBot(order.buyer);
    }

    private MarketItem marketItem(String itemId) {
        seedMarket();
        return market.computeIfAbsent(itemId, key -> new MarketItem(key, 100.0));
    }

    private Item item(String itemId) {
        try {
            Item result = BuiltInRegistries.ITEM.getValue(Identifier.parse(itemId));
            return result == Items.AIR ? null : result;
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String normalizeItemId(String requested) {
        String value = requested.toLowerCase(Locale.ROOT);
        return value.contains(":") ? value : "minecraft:" + value;
    }

    private static String shortId(String itemId) {
        int colon = itemId.indexOf(':');
        return colon >= 0 ? itemId.substring(colon + 1) : itemId;
    }

    private static String money(double value) {
        return String.format(Locale.US, "%.2f", value);
    }

    private static String trendText(double trend) {
        if (trend > 0.002) return "§a▲ " + String.format(Locale.US, "%.1f%%", trend * 100.0);
        if (trend < -0.002) return "§c▼ " + String.format(Locale.US, "%.1f%%", Math.abs(trend) * 100.0);
        return "§7— stable";
    }

    private static double round(double value) {
        if (!Double.isFinite(value)) return value;
        // Math.round(double) saturates at Long.MAX_VALUE for very large wallets.
        // Preserve finite high values rather than silently turning them into ~9e16.
        if (Math.abs(value) >= Long.MAX_VALUE / 100.0) return value;
        return Math.round(value * 100.0) / 100.0;
    }

    private void giveItems(ServerPlayer player, Item item, String itemId, int amount) {
        int remaining = amount;
        while (remaining > 0) {
            int stackSize = Math.min(remaining, item.getDefaultMaxStackSize());
            ItemStack stack = new ItemStack(item, stackSize);
            player.getInventory().add(stack);
            int inserted = stackSize - stack.getCount();
            remaining -= inserted;
            if (!stack.isEmpty()) {
                // Never drop a paid shop purchase into the world where it could despawn.
                mailbox.add(new MailEntry(player.getUUID(), itemId, stack.getCount()));
                remaining -= stack.getCount();
            }
        }
    }

    private void seedMarket() {
        put("minecraft:cobblestone", 1.0);
        put("minecraft:coal", 12.0);
        put("minecraft:iron_ingot", 45.0);
        put("minecraft:gold_ingot", 90.0);
        put("minecraft:diamond", 450.0);
        put("minecraft:emerald", 300.0);
        put("minecraft:obsidian", 180.0);
        put("minecraft:ender_pearl", 650.0);
        put("minecraft:blaze_rod", 800.0);
        put("minecraft:quartz", 35.0);
        put("minecraft:ancient_debris", 6500.0);
        put("minecraft:netherite_scrap", 3000.0);
        put("minecraft:gunpowder", 25.0);
        put("minecraft:slime_ball", 40.0);
        put("minecraft:leather", 20.0);
        put("minecraft:book", 15.0);
        put("minecraft:iron_block", 405.0);
        put("minecraft:gold_block", 810.0);
        put("minecraft:diamond_block", 4050.0);
        put("minecraft:amethyst_shard", 18.0);
        put("minecraft:lapis_lazuli", 8.0);
        put("minecraft:redstone", 7.0);
        put("minecraft:blaze_powder", 260.0);
        put("minecraft:shulker_shell", 1200.0);
        put("minecraft:netherite_ingot", 9800.0);
        put("minecraft:elytra", 18000.0);
        put("minecraft:totem_of_undying", 2600.0);
        put("minecraft:enchanted_golden_apple", 4200.0);
        put("minecraft:trident", 7200.0);
        put("minecraft:beacon", 5200.0);
        put("minecraft:nether_star", 2400.0);
        put("minecraft:ghast_tear", 180.0);
        put("minecraft:spider_eye", 8.0);
        put("minecraft:rotten_flesh", 2.0);
        put("minecraft:bone", 5.0);
        put("minecraft:string", 6.0);
        put("minecraft:wheat", 5.0);
        put("minecraft:carrot", 4.0);
        put("minecraft:potato", 3.0);
        put("minecraft:sugar_cane", 4.0);
        put("minecraft:apple", 7.0);
        put("minecraft:bread", 18.0);
        put("minecraft:baked_potato", 12.0);
        put("minecraft:golden_apple", 900.0);
        put("minecraft:golden_carrot", 35.0);
        put("minecraft:phantom_membrane", 110.0);
        put("minecraft:prismarine_shard", 16.0);

        // Building, mining, farming and mob-drop staples for a fuller SMP economy.
        put("minecraft:oak_log", 8.0);
        put("minecraft:spruce_log", 7.0);
        put("minecraft:birch_log", 7.0);
        put("minecraft:jungle_log", 9.0);
        put("minecraft:acacia_log", 7.0);
        put("minecraft:dark_oak_log", 9.0);
        put("minecraft:mangrove_log", 8.0);
        put("minecraft:cherry_log", 8.0);
        put("minecraft:oak_planks", 2.0);
        put("minecraft:spruce_planks", 2.0);
        put("minecraft:stone", 2.0);
        put("minecraft:deepslate", 2.5);
        put("minecraft:dirt", 0.5);
        put("minecraft:sand", 1.0);
        put("minecraft:gravel", 1.2);
        put("minecraft:glass", 5.0);
        put("minecraft:clay_ball", 3.0);
        put("minecraft:terracotta", 7.0);
        put("minecraft:copper_ingot", 18.0);
        put("minecraft:raw_iron", 28.0);
        put("minecraft:raw_gold", 55.0);
        put("minecraft:raw_copper", 7.0);
        put("minecraft:melon_slice", 2.0);
        put("minecraft:pumpkin", 8.0);
        put("minecraft:beetroot", 4.0);
        put("minecraft:beetroot_seeds", 2.0);
        put("minecraft:wheat_seeds", 2.0);
        put("minecraft:feather", 3.0);
        put("minecraft:arrow", 4.0);
        put("minecraft:beef", 6.0);
        put("minecraft:cooked_beef", 10.0);
        put("minecraft:porkchop", 6.0);
        put("minecraft:cooked_porkchop", 10.0);
        put("minecraft:chicken", 5.0);
        put("minecraft:cooked_chicken", 8.0);
        put("minecraft:magma_cream", 80.0);
        put("minecraft:wither_skeleton_skull", 2200.0);
        put("minecraft:chorus_fruit", 15.0);
        put("minecraft:bamboo", 3.0);
        put("minecraft:tnt", 120.0);
    }

    private void put(String id, double basePrice) {
        market.putIfAbsent(id, new MarketItem(id, basePrice));
    }

    private void load() {
        if (saveFile == null) return;
        Path backup = saveFile.resolveSibling(saveFile.getFileName() + ".bak");
        Path source = Files.exists(saveFile) ? saveFile : backup;
        if (!Files.exists(source)) return;

        try {
            loadFrom(source);
            if (!source.equals(saveFile)) {
                Files.copy(source, saveFile, StandardCopyOption.REPLACE_EXISTING);
                save();
                System.err.println("[JMB DonutSMP] Restored the primary economy save from its backup.");
            }
        } catch (Exception primaryFailure) {
            System.err.println("[JMB DonutSMP] Primary save could not be loaded: " + primaryFailure.getMessage());
            resetLoadedState();
            if (source.equals(saveFile) && Files.exists(backup)) {
                try {
                    loadFrom(backup);
                    Files.copy(backup, saveFile, StandardCopyOption.REPLACE_EXISTING);
                    System.err.println("[JMB DonutSMP] Recovered economy data from the automatic backup.");
                    save();
                } catch (Exception backupFailure) {
                    resetLoadedState();
                    System.err.println("[JMB DonutSMP] Backup recovery also failed: " + backupFailure.getMessage());
                }
            }
        }
    }

    private static int countProperty(Properties properties, String key, int maximum) {
        int count = Integer.parseInt(properties.getProperty(key, "0"));
        if (count < 0 || count > maximum) {
            throw new IllegalStateException("Invalid saved record count for " + key + ": " + count);
        }
        return count;
    }

    private void loadFrom(Path source) throws Exception {
        Properties properties = new Properties();
        try (InputStream input = Files.newInputStream(source)) {
            properties.load(input);
            if (properties.isEmpty()) throw new IllegalStateException("Empty economy save file");
            String schemaText = properties.getProperty("schema");
            int schema = 0;
            if (schemaText != null) {
                schema = Integer.parseInt(schemaText);
                if (schema < 1 || schema > 6) {
                    throw new IllegalStateException("Unsupported economy save schema: " + schema);
                }
            } else if (!properties.containsKey("nextId") || !properties.containsKey("accounts.count")) {
                throw new IllegalStateException("Economy save is missing its header fields");
            }
            if (schema >= 4) {
                for (String requiredKey : List.of("nextId", "aiPlayers.count", "accounts.count",
                        "bounties.count", "listings.count", "orders.count", "mail.count")) {
                    if (!properties.containsKey(requiredKey)) {
                        throw new IllegalStateException("Economy save is incomplete: missing " + requiredKey);
                    }
                }
            }
            nextId = Long.parseLong(properties.getProperty("nextId", "1000"));
            lastMarketUpdate = Long.parseLong(properties.getProperty("lastMarketUpdate",
                    String.valueOf(System.currentTimeMillis())));
            lastPriceUpdate = Long.parseLong(properties.getProperty("lastPriceUpdate",
                    String.valueOf(System.currentTimeMillis())));
            if (nextId < 1) throw new IllegalStateException("Invalid market identifier sequence");

            // Restore dynamically registered items (including modded registry items)
            // before loading their price and supply/demand history.
            for (String propertyName : properties.stringPropertyNames()) {
                if (!propertyName.startsWith("price.")) continue;
                String itemId = propertyName.substring("price.".length());
                if (itemId.isBlank()) throw new IllegalStateException("Invalid dynamic market item id");
                if (!market.containsKey(itemId)) {
                    double basePrice = Double.parseDouble(properties.getProperty("base." + itemId, "100.0"));
                    if (!Double.isFinite(basePrice) || basePrice <= 0) {
                        throw new IllegalStateException("Invalid base price for " + itemId);
                    }
                    market.put(itemId, new MarketItem(itemId, basePrice));
                }
            }

            for (MarketItem item : market.values()) {
                item.price = Double.parseDouble(properties.getProperty("price." + item.id,
                        String.valueOf(item.basePrice)));
                item.previousPrice = Double.parseDouble(properties.getProperty("previous." + item.id,
                        String.valueOf(item.price)));
                item.demand = Double.parseDouble(properties.getProperty("demand." + item.id, "0"));
                item.supply = Double.parseDouble(properties.getProperty("supply." + item.id, "0"));
                item.trades = Long.parseLong(properties.getProperty("trades." + item.id, "0"));
                item.volume = Long.parseLong(properties.getProperty("volume." + item.id, "0"));
                if (!Double.isFinite(item.price) || item.price <= 0
                        || !Double.isFinite(item.previousPrice) || item.previousPrice <= 0
                        || !Double.isFinite(item.demand) || item.demand < 0
                        || !Double.isFinite(item.supply) || item.supply < 0
                        || item.trades < 0 || item.volume < 0) {
                    throw new IllegalStateException("Invalid market data for " + item.id);
                }
            }

            for (OfflineTraderAI trader : traders) {
                double wallet = Double.parseDouble(properties.getProperty("botmoney." + trader.name, "1000000"));
                if (!Double.isFinite(wallet) || wallet < 0) throw new IllegalStateException("Invalid trader wallet: " + trader.name);
                botMoney.put(trader.name, wallet);
                Map<String, Integer> inventory = inventoryFor(trader.name);
                for (MarketItem item : market.values()) {
                    String key = "botstock." + trader.name + "." + item.id;
                    if (properties.containsKey(key)) {
                        int stock = Integer.parseInt(properties.getProperty(key));
                        if (stock < 0) throw new IllegalStateException("Invalid trader stock for " + item.id);
                        inventory.put(item.id, stock);
                    }
                }
            }

            int aiPlayerCount = countProperty(properties, "aiPlayers.count", aiPlayers.size());
            for (int i = 0; i < Math.min(aiPlayerCount, aiPlayers.size()); i++) {
                OfflinePlayerAI ai = aiPlayers.get(i);
                String key = "aiPlayer." + i + ".";
                ai.experience = Long.parseLong(properties.getProperty(key + "experience", "0"));
                ai.actions = Long.parseLong(properties.getProperty(key + "actions", "0"));
                ai.rareLootFinds = Long.parseLong(properties.getProperty(key + "rareLootFinds", "0"));
                ai.balance = Double.parseDouble(properties.getProperty(key + "balance", "1000"));
                if (ai.experience < 0 || ai.actions < 0 || ai.rareLootFinds < 0
                        || !Double.isFinite(ai.balance) || ai.balance < 0) {
                    throw new IllegalStateException("Invalid AI survivor data: " + ai.name);
                }
                int lootCount = countProperty(properties, key + "loot.count", 256);
                for (int lootIndex = 0; lootIndex < lootCount; lootIndex++) {
                    String lootKey = key + "loot." + lootIndex + ".";
                    String itemId = properties.getProperty(lootKey + "item");
                    int amount = Integer.parseInt(properties.getProperty(lootKey + "amount", "0"));
                    if (itemId != null && amount > 0) ai.collect(itemId, amount);
                }
            }

            int accountCount = countProperty(properties, "accounts.count", 10000);
            for (int i = 0; i < accountCount; i++) {
                String key = "account." + i + ".";
                UUID uuid = UUID.fromString(properties.getProperty(key + "uuid"));
                String name = properties.getProperty(key + "name", "Player");
                double balance = Double.parseDouble(properties.getProperty(key + "balance", "1000"));
                if (name.isBlank() || !Double.isFinite(balance) || balance < 0) {
                    throw new IllegalStateException("Invalid account data for " + uuid);
                }
                accounts.put(uuid, new Account(uuid, name, balance));
            }

            for (Account account : accounts.values()) {
                String key = "player." + account.uuid + ".";
                account.job = properties.getProperty(key + "job", "none");
                account.jobXp = Long.parseLong(properties.getProperty(key + "jobXp", "0"));
                account.totalEarned = Double.parseDouble(properties.getProperty(key + "earned", "0"));
                account.totalSpent = Double.parseDouble(properties.getProperty(key + "spent", "0"));
                account.trades = Long.parseLong(properties.getProperty(key + "trades", "0"));
                account.kills = Integer.parseInt(properties.getProperty(key + "kills", "0"));
                account.deaths = Integer.parseInt(properties.getProperty(key + "deaths", "0"));
                account.lastDailyDay = Long.parseLong(properties.getProperty(key + "dailyDay", "-1"));
                account.dailyStreak = Integer.parseInt(properties.getProperty(key + "dailyStreak", "0"));
                account.crateKeys = Integer.parseInt(properties.getProperty(key + "crateKeys", "0"));
                if (account.jobXp < 0 || !Double.isFinite(account.totalEarned) || account.totalEarned < 0
                        || !Double.isFinite(account.totalSpent) || account.totalSpent < 0
                        || account.trades < 0 || account.kills < 0 || account.deaths < 0
                        || account.dailyStreak < 0 || account.crateKeys < 0) {
                    throw new IllegalStateException("Invalid player progression for " + account.name);
                }
            }

            int bountyCount = countProperty(properties, "bounties.count", 10000);
            for (int i = 0; i < bountyCount; i++) {
                String key = "bounty." + i + ".";
                UUID target = UUID.fromString(properties.getProperty(key + "target"));
                double amount = Double.parseDouble(properties.getProperty(key + "amount", "0"));
                if (!Double.isFinite(amount) || amount < 0) throw new IllegalStateException("Invalid bounty data");
                if (amount > 0) bounties.put(target, amount);
            }

            int listingCount = countProperty(properties, "listings.count", MAX_ACTIVE_LISTINGS);
            for (int i = 0; i < listingCount; i++) {
                String key = "listing." + i + ".";
                String sellerName = properties.getProperty(key + "seller", "Unknown");
                String sellerUuidText = properties.getProperty(key + "sellerUuid");
                UUID sellerUuid = sellerUuidText == null || sellerUuidText.isBlank()
                        ? null : UUID.fromString(sellerUuidText);
                Account legacySeller = sellerUuid == null && !isBot(sellerName) ? accountByName(sellerName) : null;
                if (legacySeller != null) sellerUuid = legacySeller.uuid;
                Account sellerAccount = sellerUuid == null ? legacySeller : accounts.get(sellerUuid);
                String currentSellerName = sellerAccount == null ? sellerName : sellerAccount.name;
                int amount = Integer.parseInt(properties.getProperty(key + "amount"));
                double price = Double.parseDouble(properties.getProperty(key + "price"));
                if (amount <= 0 || !Double.isFinite(price) || price <= 0) {
                    throw new IllegalStateException("Invalid auction listing at index " + i);
                }
                long listingId = Long.parseLong(properties.getProperty(key + "id"));
                String listingItem = properties.getProperty(key + "item");
                if (listingId <= 0 || listingItem == null || listingItem.isBlank()) {
                    throw new IllegalStateException("Invalid auction listing identity at index " + i);
                }
                listings.add(new Listing(
                        listingId,
                        currentSellerName, sellerUuid, listingItem,
                        amount, price,
                        Long.parseLong(properties.getProperty(key + "expiresAt",
                                String.valueOf(System.currentTimeMillis() + Listing.LIFETIME_MILLIS)))
                ));
            }

            int orderCount = countProperty(properties, "orders.count", MAX_ACTIVE_ORDERS);
            for (int i = 0; i < orderCount; i++) {
                String key = "order." + i + ".";
                String buyer = properties.getProperty(key + "buyer");
                if (buyer == null || buyer.isBlank()) throw new IllegalStateException("Missing buy order owner");
                int amount = Integer.parseInt(properties.getProperty(key + "amount"));
                double maxPrice = Double.parseDouble(properties.getProperty(key + "maxPrice"));
                String buyerUuidText = properties.getProperty(key + "buyerUuid");
                UUID buyerUuid = buyerUuidText == null || buyerUuidText.isBlank()
                        ? null : UUID.fromString(buyerUuidText);
                Account legacyBuyer = buyerUuid == null && !isBot(buyer) ? accountByName(buyer) : null;
                if (legacyBuyer != null) buyerUuid = legacyBuyer.uuid;
                if (amount < 0 || !Double.isFinite(maxPrice) || maxPrice <= 0) {
                    throw new IllegalStateException("Invalid buy order at index " + i);
                }
                double escrow = Double.parseDouble(properties.getProperty(key + "escrow",
                        String.valueOf(amount * maxPrice)));
                if (!properties.containsKey(key + "escrow") && buyerUuid == null && isBot(buyer)) {
                    double wallet = botMoney.getOrDefault(buyer, 0.0);
                    escrow = Math.min(escrow, wallet);
                    botMoney.put(buyer, wallet - escrow);
                    amount = maxPrice <= 0 ? 0 : Math.min(amount, (int)Math.floor(escrow / maxPrice));
                }
                if (!Double.isFinite(escrow) || escrow < 0) {
                    throw new IllegalStateException("Invalid order escrow at index " + i);
                }
                if (amount > 0) {
                    long orderId = Long.parseLong(properties.getProperty(key + "id"));
                    String orderItem = properties.getProperty(key + "item");
                    if (orderId <= 0 || orderItem == null || orderItem.isBlank()) {
                        throw new IllegalStateException("Invalid buy order identity at index " + i);
                    }
                    orders.add(new Order(orderId,
                            legacyBuyer == null ? buyer : legacyBuyer.name, buyerUuid,
                            orderItem, amount, maxPrice, escrow,
                            Long.parseLong(properties.getProperty(key + "expiresAt",
                                    String.valueOf(System.currentTimeMillis() + Order.LIFETIME_MILLIS)))));
                } else if (escrow > 0.0) {
                    if (buyerUuid == null && isBot(buyer)) {
                        botMoney.merge(buyer, escrow, Double::sum);
                    } else {
                        Account owner = buyerUuid == null ? legacyBuyer : accounts.get(buyerUuid);
                        if (owner != null) owner.balance = round(owner.balance + escrow);
                    }
                }
            }

            long maxRecordId = 0L;
            for (Listing listing : listings) maxRecordId = Math.max(maxRecordId, listing.id);
            for (Order order : orders) maxRecordId = Math.max(maxRecordId, order.id);
            nextId = Math.max(nextId, maxRecordId + 1L);

            int mailCount = countProperty(properties, "mail.count", 10000);
            for (int i = 0; i < mailCount; i++) {
                String key = "mail." + i + ".";
                int mailAmount = Integer.parseInt(properties.getProperty(key + "amount"));
                String mailItem = properties.getProperty(key + "item");
                if (mailAmount <= 0 || mailItem == null || mailItem.isBlank()) {
                    throw new IllegalStateException("Invalid mailbox entry at index " + i);
                }
                mailbox.add(new MailEntry(UUID.fromString(properties.getProperty(key + "owner")),
                        mailItem, mailAmount));
            }
        }
    }

    private void resetLoadedState() {
        nextId = 1000L;
        lastMarketUpdate = System.currentTimeMillis();
        lastPriceUpdate = lastMarketUpdate;
        accounts.clear();
        listings.clear();
        orders.clear();
        mailbox.clear();
        bounties.clear();
        botMoney.clear();
        botInventory.clear();
        for (MarketItem item : market.values()) {
            item.price = item.basePrice;
            item.previousPrice = item.basePrice;
            item.demand = 0.0;
            item.supply = 0.0;
            item.trades = 0L;
            item.volume = 0L;
        }
        for (OfflinePlayerAI ai : aiPlayers) {
            ai.experience = 0L;
            ai.actions = 0L;
            ai.rareLootFinds = 0L;
            ai.balance = 1000.0;
            ai.inventory.clear();
        }
    }

    private void save() {
        if (saveFile == null) return;
        Properties properties = new Properties();
        properties.setProperty("schema", "6");
        properties.setProperty("nextId", String.valueOf(nextId));
        properties.setProperty("lastMarketUpdate", String.valueOf(lastMarketUpdate));
        properties.setProperty("lastPriceUpdate", String.valueOf(lastPriceUpdate));

        for (MarketItem item : market.values()) {
            properties.setProperty("base." + item.id, String.valueOf(item.basePrice));
            properties.setProperty("price." + item.id, String.valueOf(item.price));
            properties.setProperty("previous." + item.id, String.valueOf(item.previousPrice));
            properties.setProperty("demand." + item.id, String.valueOf(item.demand));
            properties.setProperty("supply." + item.id, String.valueOf(item.supply));
            properties.setProperty("trades." + item.id, String.valueOf(item.trades));
            properties.setProperty("volume." + item.id, String.valueOf(item.volume));
        }

        for (OfflineTraderAI trader : traders) {
            properties.setProperty("botmoney." + trader.name, String.valueOf(botMoney.getOrDefault(trader.name, 1_000_000.0)));
            for (Map.Entry<String, Integer> stock : inventoryFor(trader.name).entrySet()) {
                properties.setProperty("botstock." + trader.name + "." + stock.getKey(), String.valueOf(stock.getValue()));
            }
        }

        properties.setProperty("aiPlayers.count", String.valueOf(aiPlayers.size()));
        for (int i = 0; i < aiPlayers.size(); i++) {
            OfflinePlayerAI ai = aiPlayers.get(i);
            String key = "aiPlayer." + i + ".";
            properties.setProperty(key + "name", ai.name);
            properties.setProperty(key + "role", ai.role.name());
            properties.setProperty(key + "experience", String.valueOf(ai.experience));
            properties.setProperty(key + "actions", String.valueOf(ai.actions));
            properties.setProperty(key + "rareLootFinds", String.valueOf(ai.rareLootFinds));
            properties.setProperty(key + "balance", String.valueOf(ai.balance));
            properties.setProperty(key + "loot.count", String.valueOf(ai.inventory.size()));
            int lootIndex = 0;
            for (Map.Entry<String, Integer> loot : ai.inventory.entrySet()) {
                String lootKey = key + "loot." + lootIndex++ + ".";
                properties.setProperty(lootKey + "item", loot.getKey());
                properties.setProperty(lootKey + "amount", String.valueOf(loot.getValue()));
            }
        }

        properties.setProperty("accounts.count", String.valueOf(accounts.size()));
        int accountIndex = 0;
        for (Account account : accounts.values()) {
            String key = "account." + accountIndex++ + ".";
            properties.setProperty(key + "uuid", account.uuid.toString());
            properties.setProperty(key + "name", account.name);
            properties.setProperty(key + "balance", String.valueOf(account.balance));
            String playerKey = "player." + account.uuid + ".";
            properties.setProperty(playerKey + "job", account.job);
            properties.setProperty(playerKey + "jobXp", String.valueOf(account.jobXp));
            properties.setProperty(playerKey + "earned", String.valueOf(account.totalEarned));
            properties.setProperty(playerKey + "spent", String.valueOf(account.totalSpent));
            properties.setProperty(playerKey + "trades", String.valueOf(account.trades));
            properties.setProperty(playerKey + "kills", String.valueOf(account.kills));
            properties.setProperty(playerKey + "deaths", String.valueOf(account.deaths));
            properties.setProperty(playerKey + "dailyDay", String.valueOf(account.lastDailyDay));
            properties.setProperty(playerKey + "dailyStreak", String.valueOf(account.dailyStreak));
            properties.setProperty(playerKey + "crateKeys", String.valueOf(account.crateKeys));
        }

        properties.setProperty("bounties.count", String.valueOf(bounties.size()));
        int bountyIndex = 0;
        for (Map.Entry<UUID, Double> bounty : bounties.entrySet()) {
            String key = "bounty." + bountyIndex++ + ".";
            properties.setProperty(key + "target", bounty.getKey().toString());
            properties.setProperty(key + "amount", String.valueOf(bounty.getValue()));
        }

        properties.setProperty("listings.count", String.valueOf(listings.size()));
        int listingIndex = 0;
        for (Listing listing : listings) {
            String key = "listing." + listingIndex++ + ".";
            properties.setProperty(key + "id", String.valueOf(listing.id));
            properties.setProperty(key + "seller", listing.seller);
            if (listing.sellerUuid != null) properties.setProperty(key + "sellerUuid", listing.sellerUuid.toString());
            properties.setProperty(key + "item", listing.item);
            properties.setProperty(key + "amount", String.valueOf(listing.amount));
            properties.setProperty(key + "price", String.valueOf(listing.unitPrice));
            properties.setProperty(key + "expiresAt", String.valueOf(listing.expiresAt));
        }

        properties.setProperty("orders.count", String.valueOf(orders.size()));
        int orderIndex = 0;
        for (Order order : orders) {
            String key = "order." + orderIndex++ + ".";
            properties.setProperty(key + "id", String.valueOf(order.id));
            properties.setProperty(key + "buyer", order.buyer);
            if (order.buyerUuid != null) properties.setProperty(key + "buyerUuid", order.buyerUuid.toString());
            properties.setProperty(key + "item", order.item);
            properties.setProperty(key + "amount", String.valueOf(order.amount));
            properties.setProperty(key + "maxPrice", String.valueOf(order.maxUnitPrice));
            properties.setProperty(key + "escrow", String.valueOf(order.escrowRemaining));
            properties.setProperty(key + "expiresAt", String.valueOf(order.expiresAt));
        }

        properties.setProperty("mail.count", String.valueOf(mailbox.size()));
        for (int i = 0; i < mailbox.size(); i++) {
            MailEntry entry = mailbox.get(i);
            String key = "mail." + i + ".";
            properties.setProperty(key + "owner", entry.owner.toString());
            properties.setProperty(key + "item", entry.item);
            properties.setProperty(key + "amount", String.valueOf(entry.amount));
        }

        Path temporary = saveFile.resolveSibling(saveFile.getFileName() + ".tmp");
        Path backup = saveFile.resolveSibling(saveFile.getFileName() + ".bak");
        Path backupTemporary = saveFile.resolveSibling(saveFile.getFileName() + ".bak.tmp");
        try {
            Files.createDirectories(saveFile.getParent());
            try (OutputStream output = Files.newOutputStream(temporary)) {
                properties.store(output, "JMB DonutSMP Offline Economy · schema 6");
            }

            // Keep a rolling automatic copy of the last known-good data file.
            // If creating the backup fails, do not replace the existing save.
            if (Files.exists(saveFile)) {
                Files.copy(saveFile, backupTemporary, StandardCopyOption.REPLACE_EXISTING);
                try {
                    Files.move(backupTemporary, backup, StandardCopyOption.REPLACE_EXISTING,
                            StandardCopyOption.ATOMIC_MOVE);
                } catch (IOException atomicBackupUnsupported) {
                    Files.move(backupTemporary, backup, StandardCopyOption.REPLACE_EXISTING);
                }
            }

            try {
                Files.move(temporary, saveFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException atomicMoveUnsupported) {
                Files.move(temporary, saveFile, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException exception) {
            System.err.println("[JMB DonutSMP] Save error (previous save preserved where possible): " + exception.getMessage());
        } finally {
            try { Files.deleteIfExists(temporary); } catch (IOException ignored) { }
            try { Files.deleteIfExists(backupTemporary); } catch (IOException ignored) { }
        }
    }
}
