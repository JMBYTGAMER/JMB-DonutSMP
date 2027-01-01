package com.jmb.donut;

import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;
import net.minecraft.server.level.ServerPlayer;

import java.util.Locale;

/**
 * Clickable, chat-native dashboard for the offline JMB DonutSMP economy.
 * All actions execute existing server commands, so the menu stays lightweight
 * and works without a client-side companion mod.
 */
public final class JmbMenus {
    private static final int CYAN = 0x55D7FF;
    private static final int GOLD = 0xFFCC55;
    private static final int GREEN = 0x55DD88;
    private static final int PURPLE = 0xC58AFF;
    private static final int RED = 0xFF7777;
    private static final int WHITE = 0xF2F5FA;
    private static final int MUTED = 0xAAB4C4;

    private JmbMenus() {}

    public static void openDashboard(ServerPlayer player, JmbMarket market) {
        Account account = market.account(player);
        String job = account.job == null ? "NONE" : account.job.toUpperCase(Locale.ROOT);

        player.sendSystemMessage(line("================================================", MUTED));
        player.sendSystemMessage(Component.literal("          ◆ JMB DONUTSMP ◆")
                .withStyle(Style.EMPTY.withColor(TextColor.fromRgb(GOLD)).withBold(true)));
        player.sendSystemMessage(Component.literal("       SURVIVAL ECONOMY  •  PLAYER AUCTIONS")
                .withStyle(Style.EMPTY.withColor(TextColor.fromRgb(CYAN)).withBold(true)));
        player.sendSystemMessage(line("================================================", MUTED));

        Component profile = Component.literal("PLAYER  ").withStyle(Style.EMPTY.withColor(TextColor.fromRgb(MUTED)))
                .append(Component.literal(player.getScoreboardName())
                        .withStyle(Style.EMPTY.withColor(TextColor.fromRgb(WHITE)).withBold(true)))
                .append(Component.literal("     WALLET  ").withStyle(Style.EMPTY.withColor(TextColor.fromRgb(MUTED))))
                .append(Component.literal("$" + money(account.balance))
                        .withStyle(Style.EMPTY.withColor(TextColor.fromRgb(GREEN)).withBold(true)));
        player.sendSystemMessage(profile);

        Component progress = Component.literal("JOB  ").withStyle(Style.EMPTY.withColor(TextColor.fromRgb(MUTED)))
                .append(Component.literal(job + "  Lv." + account.jobLevel())
                        .withStyle(Style.EMPTY.withColor(TextColor.fromRgb(PURPLE)).withBold(true)))
                .append(Component.literal("     DAILY STREAK  ").withStyle(Style.EMPTY.withColor(TextColor.fromRgb(MUTED))))
                .append(Component.literal(String.valueOf(account.dailyStreak))
                        .withStyle(Style.EMPTY.withColor(TextColor.fromRgb(GOLD)).withBold(true)))
                .append(Component.literal("     KEYS  ").withStyle(Style.EMPTY.withColor(TextColor.fromRgb(MUTED))))
                .append(Component.literal(String.valueOf(account.crateKeys))
                        .withStyle(Style.EMPTY.withColor(TextColor.fromRgb(CYAN)).withBold(true)));
        player.sendSystemMessage(progress);
        player.sendSystemMessage(Component.literal("  " + market.dashboardStatus())
                .withStyle(Style.EMPTY.withColor(TextColor.fromRgb(CYAN)).withBold(true)));

        player.sendSystemMessage(line("------------------------------------------------", MUTED));
        player.sendSystemMessage(Component.literal("  QUICK ACCESS")
                .withStyle(Style.EMPTY.withColor(TextColor.fromRgb(WHITE)).withBold(true)));
        player.sendSystemMessage(row(
                button("BALANCE", "/balance", "View your wallet balance.", GREEN),
                button("SHOP", "/shop", "Browse items and shop prices.", GOLD),
                button("MARKET", "/market", "View live market prices and trends.", CYAN)));
        player.sendSystemMessage(row(
                button("AUCTION HOUSE", "/ah", "Browse player and trader listings by price.", PURPLE),
                button("ORDERS", "/orders", "View active buy orders.", CYAN),
                button("TRADERS", "/traders", "Meet the five offline trader agents.", GOLD)));
        player.sendSystemMessage(row(
                button("DAILY", "/daily", "Claim today's reward and build your streak.", GREEN),
                button("JOBS", "/job", "View jobs, XP and sale bonuses.", PURPLE),
                button("CRATES", "/crate", "Check your keys and crate rewards.", GOLD)));
        player.sendSystemMessage(row(
                button("MAIL", "/mail", "Claim items waiting in your mailbox.", CYAN),
                button("STATS", "/stats", "View your survival and economy stats.", GREEN),
                button("BOUNTIES", "/bounty", "View active player bounties.", RED)));

        player.sendSystemMessage(row(
                button("AI PLAYERS", "/aiplayers", "See the virtual AI survivors, levels and loot.", CYAN),
                button("BALTOP", "/baltop", "View the richest accounts.", GOLD),
                button("HELP", "/jmb help", "Open the command guide.", PURPLE)));

        player.sendSystemMessage(line("------------------------------------------------", MUTED));
        player.sendSystemMessage(Component.literal("TIP  ").withStyle(Style.EMPTY.withColor(TextColor.fromRgb(GOLD)).withBold(true))
                .append(Component.literal("Click any button. Use /jmb help for examples.")
                        .withStyle(Style.EMPTY.withColor(TextColor.fromRgb(WHITE)))));
        player.sendSystemMessage(Component.literal("          Built for offline worlds  |  JMB")
                .withStyle(Style.EMPTY.withColor(TextColor.fromRgb(MUTED)).withItalic(true)));
        player.sendSystemMessage(line("================================================", MUTED));
    }

    public static void openHelp(ServerPlayer player) {
        player.sendSystemMessage(line("================================================", MUTED));
        player.sendSystemMessage(Component.literal("              JMB COMMAND GUIDE")
                .withStyle(Style.EMPTY.withColor(TextColor.fromRgb(GOLD)).withBold(true)));
        player.sendSystemMessage(Component.literal("  Click safe shortcuts. Commands with arguments show their syntax.")
                .withStyle(Style.EMPTY.withColor(TextColor.fromRgb(MUTED))));
        player.sendSystemMessage(line("------------------------------------------------", MUTED));

        helpRow(player, "Economy", "Check your or another saved player's balance", "/bal [player]", GREEN);
        helpRow(player, "Economy", "Pay an online player (500k, 1m, 2.5m)", "/pay <player> <amount>", GREEN);
        helpRow(player, "Trading", "Browse shop", "/shop", GOLD);
        helpRow(player, "Trading", "Buy from shop", "/shop buy <item> <amount>", GOLD);
        helpRow(player, "Trading", "Sell held items", "/sell <item> <amount>", GOLD);
        helpRow(player, "Trading", "Sell supported inventory items", "/sellall", GOLD);
        helpRow(player, "Trading", "Check held-stack value", "/worth", GOLD);
        helpRow(player, "Auction", "Browse live listings", "/ah", PURPLE);
        helpRow(player, "Auction", "Search listings by item", "/ah search <item>", PURPLE);
        helpRow(player, "Auction", "List held items (price per item; 500k or 1m)", "/ah list <item> <amount> <price>", PURPLE);
        helpRow(player, "Auction", "Buy a listing", "/ah buy <id> [amount]", PURPLE);
        helpRow(player, "Auction", "Cancel your listing", "/ah cancel <id>", PURPLE);
        helpRow(player, "Orders", "Create an escrow buy order (supports 1m, 500k)", "/order <item> <amount> <maxPrice>", CYAN);
        helpRow(player, "Orders", "View your own escrow and orders", "/orders mine", CYAN);
        helpRow(player, "Orders", "Cancel a buy order", "/ordercancel <id>", CYAN);
        helpRow(player, "Progress", "Claim daily reward", "/daily", GREEN);
        helpRow(player, "Progress", "View or choose a job", "/job [miner|farmer|hunter|trader]", GREEN);
        helpRow(player, "Progress", "Open a crate", "/crate open", GREEN);
        helpRow(player, "Progress", "View your stats", "/stats", GREEN);
        helpRow(player, "Mailbox", "Claim delivered items", "/mail", CYAN);
        helpRow(player, "PvP", "View or place a bounty", "/bounty [set <player> <amount>]", RED);
        helpRow(player, "Ranking", "Top balances", "/baltop", GOLD);

        player.sendSystemMessage(line("------------------------------------------------", MUTED));
        player.sendSystemMessage(button("BACK TO DASHBOARD", "/jmb", "Return to the JMB dashboard.", CYAN));
        player.sendSystemMessage(line("================================================", MUTED));
    }

    private static void helpRow(ServerPlayer player, String section, String description, String command, int color) {
        MutableComponent prefix = Component.literal(" " + section + "  ")
                .withStyle(Style.EMPTY.withColor(TextColor.fromRgb(color)).withBold(true));
        if (command.contains("<") || command.contains("[") || command.equals("/sellall")) {
            player.sendSystemMessage(prefix.append(Component.literal(description + "  " + command)
                    .withStyle(Style.EMPTY.withColor(TextColor.fromRgb(WHITE)))));
        } else {
            player.sendSystemMessage(prefix.append(button(description + "  " + command,
                    command, "Run: " + command, color)));
        }
    }

    private static Component row(Component first, Component second, Component third) {
        return Component.empty().append(first).append(Component.literal("  "))
                .append(second).append(Component.literal("  ")).append(third);
    }

    private static Component button(String label, String command, String hint, int color) {
        Style style = Style.EMPTY
                .withColor(TextColor.fromRgb(color))
                .withBold(true)
                .withClickEvent(new ClickEvent.RunCommand(command))
                .withHoverEvent(new HoverEvent.ShowText(Component.literal(hint)));
        return Component.literal("[ " + label + " ]").withStyle(style);
    }

    private static Component line(String text, int color) {
        return Component.literal(text).withStyle(Style.EMPTY.withColor(TextColor.fromRgb(color)));
    }

    private static String money(double amount) {
        return String.format(Locale.US, "%,.2f", amount);
    }
}
