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
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

public final class JmbMarket {
    private static final double STARTING_BALANCE = 1000.0;
    private static final double SHOP_MARKUP = 1.12;
    private static final double SELL_PAYOUT = 0.90;
    private static final long CYCLE_MILLIS = 60_000L;
    private static final long PRICE_MILLIS = 300_000L;

    private final Map<UUID, Account> accounts = new HashMap<>();
    private final Map<String, MarketItem> market = new HashMap<>();
    private final List<Listing> listings = new ArrayList<>();
    private final List<Order> orders = new ArrayList<>();
    private final List<MailEntry> mailbox = new ArrayList<>();
    private final Map<String, Double> botMoney = new HashMap<>();
    private final Map<String, Map<String, Integer>> botInventory = new HashMap<>();
    private final List<OfflineTraderAI> traders = List.of(
            new OfflineTraderAI("JMB_MarketBot", OfflineTraderAI.Style.BALANCED, ""),
            new OfflineTraderAI("DiamondDealer", OfflineTraderAI.Style.SPECIALIST, "gems"),
            new OfflineTraderAI("BlockBroker", OfflineTraderAI.Style.VOLUME, ""),
            new OfflineTraderAI("SMPTrader", OfflineTraderAI.Style.MOMENTUM, ""),
            new OfflineTraderAI("NightTrader", OfflineTraderAI.Style.HIGH_RISK, "")
    );

    private long nextId = 1000;
    private long lastMarketUpdate = System.currentTimeMillis();
    private long lastPriceUpdate = System.currentTimeMillis();
    private Path saveFile;
    private MinecraftServer server;

    public void start(MinecraftServer minecraftServer) {
        server = minecraftServer;
        saveFile = server.getWorldPath(LevelResource.ROOT).resolve("jmb_donutsmp.properties");
        seedMarket();
        load();
        initializeBots();

        long elapsed = Math.max(0L, System.currentTimeMillis() - lastMarketUpdate);
        int catchupCycles = (int)Math.min(120L, elapsed / CYCLE_MILLIS);
        for (int i = 0; i < catchupCycles; i++) runTraderCycle();

        expireStaleOrdersAndListings();
        lastMarketUpdate = System.currentTimeMillis();
        save();
        System.out.println("[JMB DonutSMP] Offline economy and trader agents are ready.");
    }

    public void stop(MinecraftServer minecraftServer) {
        server = minecraftServer;
        save();
    }

    public void tick(MinecraftServer minecraftServer) {
        server = minecraftServer;
        long now = System.currentTimeMillis();

        if (now - lastMarketUpdate >= CYCLE_MILLIS) {
            runTraderCycle();
            lastMarketUpdate = now;
            save();
        }

        if (now - lastPriceUpdate >= PRICE_MILLIS) {
            market.values().forEach(item -> item.update(0.35, 3.5));
            lastPriceUpdate = now;
            save();
        }

        if (now % 15_000L < 50L) expireStaleOrdersAndListings();
    }

    public void onPlayerJoin(ServerPlayer player, MinecraftServer minecraftServer) {
        server = minecraftServer;
        registerPlayer(player);
        claimMailbox(player);
    }

    private void runTraderCycle() {
        seedMarket();
        for (OfflineTraderAI trader : traders) {
            MarketItem chosen = chooseItemFor(trader);
            if (chosen == null) continue;

            Map<String, Integer> inventory = inventoryFor(trader.name);
            int stock = inventory.getOrDefault(chosen.id, 0);
            int target = trader.targetStock(chosen.id, chosen.basePrice);
            int amount = trader.quantity(stock, target, chosen.basePrice);

            if (stock > target + 1) {
                amount = Math.min(amount, stock);
                double ask = trader.askPrice(chosen);
                inventory.put(chosen.id, stock - amount);
                listings.add(new Listing(nextId++, trader.name, chosen.id, amount, round(ask)));
                chosen.supply += amount;
            } else {
                double bid = trader.bidPrice(chosen);
                amount = Math.max(1, amount);
                double reserve = bid * amount;
                double wallet = botMoney.getOrDefault(trader.name, 0.0);
                if (wallet < reserve) continue;
                botMoney.put(trader.name, wallet - reserve);
                orders.add(new Order(nextId++, trader.name, chosen.id, amount, round(bid),
                        round(reserve), System.currentTimeMillis() + Order.LIFETIME_MILLIS));
                chosen.demand += amount;
            }
        }
        matchOrders();
    }

    private MarketItem chooseItemFor(OfflineTraderAI trader) {
        MarketItem best = null;
        double bestScore = -Double.MAX_VALUE;
        Map<String, Integer> inventory = inventoryFor(trader.name);
        for (MarketItem candidate : market.values()) {
            boolean hasAsk = listings.stream().anyMatch(l ->
                    l.seller.equalsIgnoreCase(trader.name) && l.item.equals(candidate.id));
            boolean hasBid = orders.stream().anyMatch(o ->
                    o.buyer.equalsIgnoreCase(trader.name) && o.item.equals(candidate.id));
            if (hasAsk || hasBid) continue;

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
        List<Order> sortedOrders = new ArrayList<>(orders);
        sortedOrders.sort(Comparator
                .comparingDouble((Order order) -> order.maxUnitPrice).reversed()
                .thenComparingLong(order -> order.id));

        for (Order order : sortedOrders) {
            while (orders.contains(order) && order.amount > 0) {
                Listing best = listings.stream()
                        .filter(listing -> listing.amount > 0
                                && listing.item.equals(order.item)
                                && listing.unitPrice <= order.maxUnitPrice
                                && !listing.seller.equalsIgnoreCase(order.buyer))
                        .min(Comparator.comparingDouble((Listing listing) -> listing.unitPrice)
                                .thenComparingLong(listing -> listing.id))
                        .orElse(null);
                if (best == null) break;

                Account buyerAccount = isBot(order.buyer) ? null : accountByName(order.buyer);
                Account sellerAccount = isBot(best.seller) ? null : accountByName(best.seller);
                if (!isBot(order.buyer) && buyerAccount == null) break;
                if (!isBot(best.seller) && sellerAccount == null) break;

                int quantity = Math.min(order.amount, best.amount);
                double reserved = round(order.maxUnitPrice * quantity);
                double total = round(best.unitPrice * quantity);
                if (order.escrowRemaining + 0.0001 < reserved || total > reserved + 0.0001) break;

                order.escrowRemaining = round(order.escrowRemaining - reserved);
                double refund = round(reserved - total);
                if (isBot(order.buyer)) {
                    botMoney.merge(order.buyer, refund, Double::sum);
                    inventoryFor(order.buyer).merge(order.item, quantity, Integer::sum);
                } else {
                    buyerAccount.balance += refund;
                    deliver(buyerAccount.uuid, order.item, quantity);
                }

                if (isBot(best.seller)) {
                    botMoney.merge(best.seller, total, Double::sum);
                } else {
                    sellerAccount.balance += total;
                }

                order.amount -= quantity;
                best.amount -= quantity;
                MarketItem marketItem = market.get(order.item);
                if (marketItem != null) marketItem.recordTrade(quantity);
            }
        }

        orders.removeIf(order -> order.amount <= 0);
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
            changed = true;
        }
        int delivered = claimMailbox(player);
        if (changed || delivered > 0) save();
    }

    public Account account(ServerPlayer player) {
        registerPlayer(player);
        return accounts.get(player.getUUID());
    }

    public void pay(ServerPlayer from, ServerPlayer to, double amount) {
        if (!Double.isFinite(amount) || amount <= 0) throw new IllegalArgumentException("Enter a valid amount.");
        Account sender = account(from);
        Account receiver = account(to);
        if (sender.balance < amount) throw new IllegalArgumentException("Insufficient funds.");
        sender.balance = round(sender.balance - amount);
        receiver.balance = round(receiver.balance + amount);
        save();
    }

    public double sell(ServerPlayer player, String requestedItem, int amount) {
        String itemId = normalizeItemId(requestedItem);
        if (amount <= 0) throw new IllegalArgumentException("Amount must be positive.");
        Item item = item(itemId);
        if (item == null) throw new IllegalArgumentException("Unknown item: " + itemId);

        ItemStack held = player.getMainHandItem();
        if (held.isEmpty() || !BuiltInRegistries.ITEM.getKey(held.getItem()).toString().equals(itemId)) {
            throw new IllegalArgumentException("Hold the item you want to sell in your main hand.");
        }
        if (held.getCount() < amount) throw new IllegalArgumentException("You are not holding that many items.");

        MarketItem marketItem = marketItem(itemId);
        double payout = round(marketItem.price * amount * SELL_PAYOUT);
        held.shrink(amount);
        account(player).balance = round(account(player).balance + payout);
        marketItem.supply += amount;
        save();
        return payout;
    }

    public double shopBuy(ServerPlayer player, String requestedItem, int amount) {
        String itemId = normalizeItemId(requestedItem);
        Item item = item(itemId);
        if (item == null || amount <= 0 || amount > 2304) throw new IllegalArgumentException("Invalid shop purchase (maximum 2304 items).");

        MarketItem marketItem = marketItem(itemId);
        double total = round(marketItem.price * amount * SHOP_MARKUP);
        Account buyer = account(player);
        if (buyer.balance < total) throw new IllegalArgumentException("Insufficient balance.");

        buyer.balance = round(buyer.balance - total);
        giveItems(player, item, amount);
        marketItem.demand += amount;
        marketItem.recordTrade(amount);
        save();
        return total;
    }

    public long list(ServerPlayer player, String requestedItem, int amount, double price) {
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
        listings.add(new Listing(id, player.getScoreboardName(), itemId, amount, round(price)));
        marketItem(itemId).supply += amount;
        matchOrders();
        save();
        return id;
    }

    public boolean buyListing(ServerPlayer player, long id) {
        return buyListing(player, id, -1);
    }

    public boolean buyListing(ServerPlayer player, long id, int requestedAmount) {
        Listing listing = listings.stream().filter(entry -> entry.id == id).findFirst().orElse(null);
        if (listing == null || listing.amount <= 0 || listing.seller.equalsIgnoreCase(player.getScoreboardName())) return false;

        int quantity = requestedAmount < 0 ? listing.amount : Math.min(requestedAmount, listing.amount);
        if (quantity <= 0) return false;
        Account buyer = account(player);
        Account seller = isBot(listing.seller) ? null : accountByName(listing.seller);
        if (!isBot(listing.seller) && seller == null) return false;

        double total = round(quantity * listing.unitPrice);
        if (buyer.balance < total) return false;
        Item item = item(listing.item);
        if (item == null) return false;

        buyer.balance = round(buyer.balance - total);
        if (isBot(listing.seller)) botMoney.merge(listing.seller, total, Double::sum);
        else seller.balance = round(seller.balance + total);

        listing.amount -= quantity;
        deliver(player.getUUID(), listing.item, quantity);
        claimMailbox(player);
        marketItem(listing.item).recordTrade(quantity);
        listings.removeIf(entry -> entry.amount <= 0);
        matchOrders();
        save();
        return true;
    }

    public boolean cancelListing(ServerPlayer player, long id) {
        Listing listing = listings.stream().filter(entry -> entry.id == id).findFirst().orElse(null);
        if (listing == null || !listing.seller.equalsIgnoreCase(player.getScoreboardName())) return false;
        listings.remove(listing);
        deliver(player.getUUID(), listing.item, listing.amount);
        claimMailbox(player);
        save();
        return true;
    }

    public long createOrder(ServerPlayer player, String requestedItem, int amount, double maxPrice) {
        String itemId = normalizeItemId(requestedItem);
        if (item(itemId) == null || amount <= 0 || amount > 2304
                || !Double.isFinite(maxPrice) || maxPrice <= 0) {
            throw new IllegalArgumentException("Invalid order.");
        }

        double reserve = round(amount * maxPrice);
        Account buyer = account(player);
        if (buyer.balance < reserve) throw new IllegalArgumentException("You need $" + String.format(Locale.US, "%.2f", reserve) + " to reserve this order.");

        buyer.balance = round(buyer.balance - reserve);
        long id = nextId++;
        orders.add(new Order(id, player.getScoreboardName(), itemId, amount, round(maxPrice), reserve,
                System.currentTimeMillis() + Order.LIFETIME_MILLIS));
        marketItem(itemId).demand += amount;
        matchOrders();
        save();
        return id;
    }

    public boolean cancelOrder(ServerPlayer player, long id) {
        Order order = orders.stream().filter(entry -> entry.id == id).findFirst().orElse(null);
        if (order == null || !order.buyer.equalsIgnoreCase(player.getScoreboardName())) return false;
        refundOrder(order);
        orders.remove(order);
        save();
        return true;
    }

    private void refundOrder(Order order) {
        double refund = Math.max(0.0, order.escrowRemaining);
        if (isBot(order.buyer)) botMoney.merge(order.buyer, refund, Double::sum);
        else {
            Account buyer = accountByName(order.buyer);
            if (buyer != null) buyer.balance = round(buyer.balance + refund);
        }
        order.escrowRemaining = 0;
        order.amount = 0;
    }

    private void expireStaleOrdersAndListings() {
        long now = System.currentTimeMillis();
        for (Order order : new ArrayList<>(orders)) {
            if (order.expiresAt > 0 && order.expiresAt <= now) {
                refundOrder(order);
                orders.remove(order);
            }
        }
        for (Listing listing : new ArrayList<>(listings)) {
            if (listing.expiresAt > 0 && listing.expiresAt <= now) {
                returnListing(listing);
                listings.remove(listing);
            }
        }
        save();
    }

    private void returnListing(Listing listing) {
        if (isBot(listing.seller)) {
            inventoryFor(listing.seller).merge(listing.item, listing.amount, Integer::sum);
        } else {
            Account seller = accountByName(listing.seller);
            if (seller != null) deliver(seller.uuid, listing.item, listing.amount);
        }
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
                mailbox.remove(i);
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
        int total = mailbox.stream().filter(entry -> entry.owner.equals(player.getUUID()))
                .mapToInt(entry -> entry.amount).sum();
        return "§6§lJMB MAILBOX§r\n" + (total == 0
                ? "§7Your mailbox is empty."
                : "§a" + total + " item(s) are waiting. Use /mail to claim what fits in your inventory.");
    }

    public String marketText() {
        StringBuilder text = new StringBuilder("§6§lJMB LIVE MARKET§r\n§7Prices change with supply, demand and trader activity.\n");
        market.values().stream()
                .sorted(Comparator.comparing(item -> item.id))
                .limit(24)
                .forEach(item -> text.append("§e").append(shortId(item.id))
                        .append(" §a$").append(money(item.price))
                        .append(" §7(").append(trendText(item.trend())).append("§7)")
                        .append(" §8· volume ").append(item.volume).append("\n"));
        text.append("§8Use /market <item> for details.");
        return text.toString();
    }

    public String marketText(String requestedItem) {
        String itemId = normalizeItemId(requestedItem);
        MarketItem item = marketItem(itemId);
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
        return listings.stream().filter(listing -> listing.item.equals(itemId))
                .map(listing -> listing.unitPrice).min(Double::compareTo)
                .map(JmbMarket::money).orElse("—");
    }

    private String highestBid(String itemId) {
        return orders.stream().filter(order -> order.item.equals(itemId))
                .map(order -> order.maxUnitPrice).max(Double::compareTo)
                .map(JmbMarket::money).orElse("—");
    }

    public String ahText() {
        StringBuilder text = new StringBuilder("§6§lJMB AUCTION HOUSE§r\n");
        if (listings.isEmpty()) return text.append("§7No active listings.").toString();
        listings.stream().sorted(Comparator.comparingDouble((Listing listing) -> listing.unitPrice)
                .thenComparingLong(listing -> listing.id)).limit(24).forEach(listing ->
                text.append("§e#").append(listing.id).append(" §f").append(shortId(listing.item))
                        .append(" §7x").append(listing.amount).append(" §a$").append(money(listing.unitPrice))
                        .append(" §8by ").append(listing.seller).append("\n"));
        text.append("§8Use /ah buy <id> [amount] or /ah list <item> <amount> <price>.");
        return text.toString();
    }

    public String myListingsText(ServerPlayer player) {
        StringBuilder text = new StringBuilder("§6§lYOUR AUCTION LISTINGS§r\n");
        List<Listing> mine = listings.stream()
                .filter(listing -> listing.seller.equalsIgnoreCase(player.getScoreboardName())).toList();
        if (mine.isEmpty()) return text.append("§7You have no active listings.").toString();
        mine.forEach(listing -> text.append("§e#").append(listing.id).append(" §f")
                .append(shortId(listing.item)).append(" §7x").append(listing.amount)
                .append(" §a$").append(money(listing.unitPrice)).append("\n"));
        text.append("§8Cancel with /ah cancel <id>.");
        return text.toString();
    }

    public String orderText() {
        StringBuilder text = new StringBuilder("§6§lJMB BUY ORDERS§r\n");
        if (orders.isEmpty()) return text.append("§7No active orders.").toString();
        orders.stream().sorted(Comparator.comparingDouble((Order order) -> order.maxUnitPrice).reversed()
                .thenComparingLong(order -> order.id)).limit(24).forEach(order ->
                text.append("§e#").append(order.id).append(" §f").append(shortId(order.item))
                        .append(" §7x").append(order.amount).append(" §b≤$").append(money(order.maxUnitPrice))
                        .append(" §8by ").append(order.buyer).append("\n"));
        text.append("§8Cancel with /ordercancel <id>.");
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
        account.balance = round(account.balance + amount);
        save();
    }

    public void setPrice(String requestedItem, double price) {
        if (!Double.isFinite(price) || price <= 0) throw new IllegalArgumentException("Price must be positive.");
        MarketItem item = marketItem(normalizeItemId(requestedItem));
        item.price = Math.max(item.basePrice * 0.1, Math.min(item.basePrice * 10.0, price));
        save();
    }

    private Account accountByName(String name) {
        return accounts.values().stream()
                .filter(account -> account.name.equalsIgnoreCase(name)).findFirst().orElse(null);
    }

    private boolean isBot(String name) {
        return traders.stream().anyMatch(trader -> trader.name.equalsIgnoreCase(name));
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
        return Math.round(value * 100.0) / 100.0;
    }

    private static void giveItems(ServerPlayer player, Item item, int amount) {
        int remaining = amount;
        while (remaining > 0) {
            int stackSize = Math.min(remaining, item.getDefaultMaxStackSize());
            ItemStack stack = new ItemStack(item, stackSize);
            if (!player.getInventory().add(stack)) player.drop(stack, false);
            remaining -= stackSize;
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
    }

    private void put(String id, double basePrice) {
        market.putIfAbsent(id, new MarketItem(id, basePrice));
    }

    private void load() {
        if (saveFile == null || !Files.exists(saveFile)) return;
        Properties properties = new Properties();
        try (InputStream input = Files.newInputStream(saveFile)) {
            properties.load(input);
            nextId = Long.parseLong(properties.getProperty("nextId", "1000"));
            lastMarketUpdate = Long.parseLong(properties.getProperty("lastMarketUpdate",
                    String.valueOf(System.currentTimeMillis())));
            lastPriceUpdate = Long.parseLong(properties.getProperty("lastPriceUpdate",
                    String.valueOf(System.currentTimeMillis())));

            for (MarketItem item : market.values()) {
                item.price = Double.parseDouble(properties.getProperty("price." + item.id,
                        String.valueOf(item.basePrice)));
                item.previousPrice = Double.parseDouble(properties.getProperty("previous." + item.id,
                        String.valueOf(item.price)));
                item.demand = Double.parseDouble(properties.getProperty("demand." + item.id, "0"));
                item.supply = Double.parseDouble(properties.getProperty("supply." + item.id, "0"));
                item.trades = Long.parseLong(properties.getProperty("trades." + item.id, "0"));
                item.volume = Long.parseLong(properties.getProperty("volume." + item.id, "0"));
            }

            for (OfflineTraderAI trader : traders) {
                botMoney.put(trader.name, Double.parseDouble(properties.getProperty("botmoney." + trader.name, "1000000")));
                Map<String, Integer> inventory = inventoryFor(trader.name);
                for (MarketItem item : market.values()) {
                    String key = "botstock." + trader.name + "." + item.id;
                    if (properties.containsKey(key)) inventory.put(item.id, Integer.parseInt(properties.getProperty(key)));
                }
            }

            int accountCount = Integer.parseInt(properties.getProperty("accounts.count", "0"));
            for (int i = 0; i < accountCount; i++) {
                String key = "account." + i + ".";
                UUID uuid = UUID.fromString(properties.getProperty(key + "uuid"));
                accounts.put(uuid, new Account(uuid, properties.getProperty(key + "name", "Player"),
                        Double.parseDouble(properties.getProperty(key + "balance", "1000"))));
            }

            int listingCount = Integer.parseInt(properties.getProperty("listings.count", "0"));
            for (int i = 0; i < listingCount; i++) {
                String key = "listing." + i + ".";
                listings.add(new Listing(
                        Long.parseLong(properties.getProperty(key + "id")),
                        properties.getProperty(key + "seller"),
                        properties.getProperty(key + "item"),
                        Integer.parseInt(properties.getProperty(key + "amount")),
                        Double.parseDouble(properties.getProperty(key + "price")),
                        Long.parseLong(properties.getProperty(key + "expiresAt",
                                String.valueOf(System.currentTimeMillis() + Listing.LIFETIME_MILLIS)))
                ));
            }

            int orderCount = Integer.parseInt(properties.getProperty("orders.count", "0"));
            for (int i = 0; i < orderCount; i++) {
                String key = "order." + i + ".";
                String buyer = properties.getProperty(key + "buyer");
                int amount = Integer.parseInt(properties.getProperty(key + "amount"));
                double maxPrice = Double.parseDouble(properties.getProperty(key + "maxPrice"));
                double escrow = Double.parseDouble(properties.getProperty(key + "escrow",
                        String.valueOf(amount * maxPrice)));
                if (!properties.containsKey(key + "escrow") && isBot(buyer)) {
                    double wallet = botMoney.getOrDefault(buyer, 0.0);
                    escrow = Math.min(escrow, wallet);
                    botMoney.put(buyer, wallet - escrow);
                    amount = maxPrice <= 0 ? 0 : Math.min(amount, (int)Math.floor(escrow / maxPrice));
                }
                if (amount > 0) orders.add(new Order(
                        Long.parseLong(properties.getProperty(key + "id")), buyer,
                        properties.getProperty(key + "item"), amount, maxPrice, escrow,
                        Long.parseLong(properties.getProperty(key + "expiresAt",
                                String.valueOf(System.currentTimeMillis() + Order.LIFETIME_MILLIS)))
                ));
            }

            int mailCount = Integer.parseInt(properties.getProperty("mail.count", "0"));
            for (int i = 0; i < mailCount; i++) {
                String key = "mail." + i + ".";
                mailbox.add(new MailEntry(UUID.fromString(properties.getProperty(key + "owner")),
                        properties.getProperty(key + "item"),
                        Integer.parseInt(properties.getProperty(key + "amount"))));
            }
        } catch (Exception exception) {
            System.err.println("[JMB DonutSMP] Save load warning: " + exception.getMessage());
        }
    }

    private void save() {
        if (saveFile == null) return;
        Properties properties = new Properties();
        properties.setProperty("schema", "2");
        properties.setProperty("nextId", String.valueOf(nextId));
        properties.setProperty("lastMarketUpdate", String.valueOf(lastMarketUpdate));
        properties.setProperty("lastPriceUpdate", String.valueOf(lastPriceUpdate));

        for (MarketItem item : market.values()) {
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

        properties.setProperty("accounts.count", String.valueOf(accounts.size()));
        int accountIndex = 0;
        for (Account account : accounts.values()) {
            String key = "account." + accountIndex++ + ".";
            properties.setProperty(key + "uuid", account.uuid.toString());
            properties.setProperty(key + "name", account.name);
            properties.setProperty(key + "balance", String.valueOf(account.balance));
        }

        properties.setProperty("listings.count", String.valueOf(listings.size()));
        int listingIndex = 0;
        for (Listing listing : listings) {
            String key = "listing." + listingIndex++ + ".";
            properties.setProperty(key + "id", String.valueOf(listing.id));
            properties.setProperty(key + "seller", listing.seller);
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
        try {
            Files.createDirectories(saveFile.getParent());
            try (OutputStream output = Files.newOutputStream(temporary)) {
                properties.store(output, "JMB DonutSMP Offline Economy");
            }
            try {
                Files.move(temporary, saveFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException ignored) {
                Files.move(temporary, saveFile, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException exception) {
            System.err.println("[JMB DonutSMP] Save error: " + exception.getMessage());
        }
    }
}
