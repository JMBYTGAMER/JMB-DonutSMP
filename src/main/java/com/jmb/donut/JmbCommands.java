package com.jmb.donut;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.LongArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.Permissions;

import java.util.Locale;

public final class JmbCommands {
    private JmbCommands() {}

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher, JmbMarket market) {
        dispatcher.register(Commands.literal("jmb")
                .executes(context -> {
                    ServerPlayer player = context.getSource().getPlayerOrException();
                    JmbMenus.openDashboard(player, market);
                    return 1;
                })
                .then(Commands.literal("help").executes(context -> {
                    ServerPlayer player = context.getSource().getPlayerOrException();
                    JmbMenus.openHelp(player);
                    return 1;
                })));

        dispatcher.register(Commands.literal("menu").executes(context -> {
            ServerPlayer player = context.getSource().getPlayerOrException();
            JmbMenus.openDashboard(player, market);
            return 1;
        }));

        dispatcher.register(Commands.literal("aiplayers").executes(context -> {
            context.getSource().sendSystemMessage(Component.literal(market.aiPlayersText()));
            return 1;
        }));
        dispatcher.register(Commands.literal("balance").executes(context -> {
            ServerPlayer player = context.getSource().getPlayerOrException();
            market.register(player, context.getSource().getServer());
            context.getSource().sendSystemMessage(Component.literal(
                    "§6JMB Balance: §a$" + String.format(Locale.US, "%.2f", market.account(player).balance)));
            return 1;
        }));

        dispatcher.register(Commands.literal("bal").executes(context ->
                dispatcher.getRoot().getChild("balance").getCommand().run(context)));

        dispatcher.register(Commands.literal("pay")
                .then(Commands.argument("player", net.minecraft.commands.arguments.EntityArgument.player())
                .then(Commands.argument("amount", DoubleArgumentType.doubleArg(0.01))
                .executes(context -> {
                    ServerPlayer sender = context.getSource().getPlayerOrException();
                    ServerPlayer receiver = net.minecraft.commands.arguments.EntityArgument.getPlayer(context, "player");
                    try {
                        market.pay(sender, receiver, DoubleArgumentType.getDouble(context, "amount"));
                        sender.sendSystemMessage(Component.literal("§aPayment sent."));
                        receiver.sendSystemMessage(Component.literal("§aYou received a JMB payment."));
                        return 1;
                    } catch (Exception exception) {
                        sender.sendSystemMessage(Component.literal("§c" + exception.getMessage()));
                        return 0;
                    }
                }))));

        dispatcher.register(Commands.literal("sell")
                .then(Commands.argument("item", StringArgumentType.word())
                .then(Commands.argument("amount", IntegerArgumentType.integer(1))
                .executes(context -> {
                    ServerPlayer player = context.getSource().getPlayerOrException();
                    try {
                        market.register(player, context.getSource().getServer());
                        double payout = market.sell(player, StringArgumentType.getString(context, "item"),
                                IntegerArgumentType.getInteger(context, "amount"));
                        player.sendSystemMessage(Component.literal("§aSold successfully for §e$"
                                + String.format(Locale.US, "%.2f", payout) + "§a."));
                        return 1;
                    } catch (Exception exception) {
                        player.sendSystemMessage(Component.literal("§c" + exception.getMessage()));
                        return 0;
                    }
                }))));

        dispatcher.register(Commands.literal("shop")
                .executes(context -> {
                    context.getSource().sendSystemMessage(Component.literal(market.marketText()));
                    return 1;
                })
                .then(Commands.literal("buy")
                .then(Commands.argument("item", StringArgumentType.word())
                .then(Commands.argument("amount", IntegerArgumentType.integer(1, 2304))
                .executes(context -> {
                    ServerPlayer player = context.getSource().getPlayerOrException();
                    try {
                        double total = market.shopBuy(player, StringArgumentType.getString(context, "item"),
                                IntegerArgumentType.getInteger(context, "amount"));
                        player.sendSystemMessage(Component.literal("§aPurchase complete · paid §e$"
                                + String.format(Locale.US, "%.2f", total) + "§a."));
                        return 1;
                    } catch (Exception exception) {
                        player.sendSystemMessage(Component.literal("§c" + exception.getMessage()));
                        return 0;
                    }
                })))));

        LiteralArgumentBuilder<CommandSourceStack> marketCommand = Commands.literal("market")
                .executes(context -> {
                    context.getSource().sendSystemMessage(Component.literal(market.marketText()));
                    return 1;
                });
        marketCommand.then(Commands.argument("item", StringArgumentType.word()).executes(context -> {
            context.getSource().sendSystemMessage(Component.literal(
                    market.marketText(StringArgumentType.getString(context, "item"))));
            return 1;
        }));
        dispatcher.register(marketCommand);

        LiteralArgumentBuilder<CommandSourceStack> auction = Commands.literal("ah")
                .executes(context -> {
                    context.getSource().sendSystemMessage(Component.literal(market.ahText()));
                    return 1;
                });

        auction.then(Commands.literal("list")
                .then(Commands.argument("item", StringArgumentType.word())
                .then(Commands.argument("amount", IntegerArgumentType.integer(1, 2304))
                .then(Commands.argument("price", DoubleArgumentType.doubleArg(0.01))
                .executes(context -> {
                    ServerPlayer player = context.getSource().getPlayerOrException();
                    try {
                        long id = market.list(player, StringArgumentType.getString(context, "item"),
                                IntegerArgumentType.getInteger(context, "amount"),
                                DoubleArgumentType.getDouble(context, "price"));
                        player.sendSystemMessage(Component.literal("§aAuction listing created: §e#" + id));
                        return 1;
                    } catch (Exception exception) {
                        player.sendSystemMessage(Component.literal("§c" + exception.getMessage()));
                        return 0;
                    }
                })))));

        auction.then(Commands.literal("buy")
                .then(Commands.argument("id", LongArgumentType.longArg(1))
                .executes(context -> buyAuction(context.getSource().getPlayerOrException(), market,
                        LongArgumentType.getLong(context, "id"), -1))
                .then(Commands.argument("amount", IntegerArgumentType.integer(1, 2304))
                .executes(context -> buyAuction(context.getSource().getPlayerOrException(), market,
                        LongArgumentType.getLong(context, "id"),
                        IntegerArgumentType.getInteger(context, "amount"))))));

        auction.then(Commands.literal("cancel")
                .then(Commands.argument("id", LongArgumentType.longArg(1))
                .executes(context -> {
                    ServerPlayer player = context.getSource().getPlayerOrException();
                    boolean cancelled = market.cancelListing(player, LongArgumentType.getLong(context, "id"));
                    player.sendSystemMessage(Component.literal(cancelled
                            ? "§aListing cancelled and its items were returned to your mailbox."
                            : "§cYou do not own that active listing."));
                    return cancelled ? 1 : 0;
                })));

        auction.then(Commands.literal("mine").executes(context -> {
            ServerPlayer player = context.getSource().getPlayerOrException();
            context.getSource().sendSystemMessage(Component.literal(market.myListingsText(player)));
            return 1;
        }));
        dispatcher.register(auction);

        dispatcher.register(Commands.literal("order")
                .then(Commands.argument("item", StringArgumentType.word())
                .then(Commands.argument("amount", IntegerArgumentType.integer(1, 2304))
                .then(Commands.argument("maxPrice", DoubleArgumentType.doubleArg(0.01))
                .executes(context -> {
                    ServerPlayer player = context.getSource().getPlayerOrException();
                    try {
                        long id = market.createOrder(player, StringArgumentType.getString(context, "item"),
                                IntegerArgumentType.getInteger(context, "amount"),
                                DoubleArgumentType.getDouble(context, "maxPrice"));
                        player.sendSystemMessage(Component.literal("§aBuy order created: §e#" + id
                                + " §7· your money is held safely in escrow."));
                        return 1;
                    } catch (Exception exception) {
                        player.sendSystemMessage(Component.literal("§c" + exception.getMessage()));
                        return 0;
                    }
                })))));

        dispatcher.register(Commands.literal("ordercancel")
                .then(Commands.argument("id", LongArgumentType.longArg(1))
                .executes(context -> {
                    ServerPlayer player = context.getSource().getPlayerOrException();
                    boolean cancelled = market.cancelOrder(player, LongArgumentType.getLong(context, "id"));
                    player.sendSystemMessage(Component.literal(cancelled
                            ? "§aOrder cancelled · remaining escrow refunded."
                            : "§cYou do not own that active order."));
                    return cancelled ? 1 : 0;
                })));

        dispatcher.register(Commands.literal("orders").executes(context -> {
            context.getSource().sendSystemMessage(Component.literal(market.orderText()));
            return 1;
        }));

        dispatcher.register(Commands.literal("mail").executes(context -> {
            ServerPlayer player = context.getSource().getPlayerOrException();
            int delivered = market.claimMailbox(player);
            player.sendSystemMessage(Component.literal("§6JMB Mailbox: §a" + delivered
                    + " item(s) delivered. §7" + market.mailText(player).replace("§6§lJMB MAILBOX§r\n", "")));
            return 1;
        }));

        dispatcher.register(Commands.literal("traders").executes(context -> {
            context.getSource().sendSystemMessage(Component.literal(market.traderText()));
            return 1;
        }));

        dispatcher.register(Commands.literal("sellall").executes(context -> {
            ServerPlayer player = context.getSource().getPlayerOrException();
            try {
                double payout = market.sellAll(player);
                player.sendSystemMessage(Component.literal("§aSold all supported market items for §e$"
                        + String.format(Locale.US, "%.2f", payout) + "§a."));
                return 1;
            } catch (Exception exception) {
                player.sendSystemMessage(Component.literal("§c" + exception.getMessage()));
                return 0;
            }
        }));

        dispatcher.register(Commands.literal("worth").executes(context -> {
            ServerPlayer player = context.getSource().getPlayerOrException();
            double worth = market.worthInHand(player);
            player.sendSystemMessage(Component.literal(worth <= 0
                    ? "§cThat item is not traded in the JMB market."
                    : "§6Sell value of your held stack: §a$" + String.format(Locale.US, "%.2f", worth)));
            return worth > 0 ? 1 : 0;
        }));

        dispatcher.register(Commands.literal("stats").executes(context -> {
            ServerPlayer player = context.getSource().getPlayerOrException();
            context.getSource().sendSystemMessage(Component.literal(market.statsText(player)));
            return 1;
        }));

        dispatcher.register(Commands.literal("daily").executes(context -> {
            ServerPlayer player = context.getSource().getPlayerOrException();
            if (!market.claimDaily(player)) {
                player.sendSystemMessage(Component.literal(market.dailyText(player)));
            }
            return 1;
        }));

        dispatcher.register(Commands.literal("job")
                .executes(context -> {
                    ServerPlayer player = context.getSource().getPlayerOrException();
                    context.getSource().sendSystemMessage(Component.literal(market.jobText(player)));
                    return 1;
                })
                .then(Commands.argument("name", StringArgumentType.word())
                .executes(context -> {
                    ServerPlayer player = context.getSource().getPlayerOrException();
                    try {
                        player.sendSystemMessage(Component.literal(market.chooseJob(player,
                                StringArgumentType.getString(context, "name"))));
                        return 1;
                    } catch (Exception exception) {
                        player.sendSystemMessage(Component.literal("§c" + exception.getMessage()));
                        return 0;
                    }
                })));

        dispatcher.register(Commands.literal("crate")
                .executes(context -> {
                    ServerPlayer player = context.getSource().getPlayerOrException();
                    context.getSource().sendSystemMessage(Component.literal(market.crateText(player)));
                    return 1;
                })
                .then(Commands.literal("open").executes(context -> {
                    ServerPlayer player = context.getSource().getPlayerOrException();
                    player.sendSystemMessage(Component.literal(market.openCrate(player)));
                    return 1;
                })));

        dispatcher.register(Commands.literal("bounty")
                .executes(context -> {
                    ServerPlayer player = context.getSource().getPlayerOrException();
                    context.getSource().sendSystemMessage(Component.literal(market.bountyText()));
                    context.getSource().sendSystemMessage(Component.literal(market.bountyOf(player)));
                    return 1;
                })
                .then(Commands.literal("set")
                .then(Commands.argument("player", net.minecraft.commands.arguments.EntityArgument.player())
                .then(Commands.argument("amount", DoubleArgumentType.doubleArg(10.0, 1000000.0))
                .executes(context -> {
                    ServerPlayer issuer = context.getSource().getPlayerOrException();
                    ServerPlayer target = net.minecraft.commands.arguments.EntityArgument.getPlayer(context, "player");
                    double amount = DoubleArgumentType.getDouble(context, "amount");
                    try {
                        market.placeBounty(issuer, target, amount);
                        issuer.sendSystemMessage(Component.literal("§aBounty placed: §e$"
                                + String.format(Locale.US, "%.2f", amount) + " §aon " + target.getScoreboardName() + "."));
                        target.sendSystemMessage(Component.literal("§cA bounty of §e$"
                                + String.format(Locale.US, "%.2f", amount) + " §cwas placed on you!"));
                        return 1;
                    } catch (Exception exception) {
                        issuer.sendSystemMessage(Component.literal("§c" + exception.getMessage()));
                        return 0;
                    }
                })))));

        dispatcher.register(Commands.literal("baltop").executes(context -> {
            var balances = market.balances();
            context.getSource().sendSystemMessage(Component.literal("§6§lJMB BALTOP"));
            for (int i = 0; i < Math.min(10, balances.size()); i++) {
                Account account = balances.get(i);
                context.getSource().sendSystemMessage(Component.literal("§e#" + (i + 1) + " §f"
                        + account.name + " §a$" + String.format(Locale.US, "%.2f", account.balance)));
            }
            return 1;
        }));

        dispatcher.register(Commands.literal("jmbadmin")
                .requires(source -> source.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER))
                .then(Commands.literal("give")
                .then(Commands.argument("player", net.minecraft.commands.arguments.EntityArgument.player())
                .then(Commands.argument("amount", DoubleArgumentType.doubleArg(0.01))
                .executes(context -> {
                    ServerPlayer player = net.minecraft.commands.arguments.EntityArgument.getPlayer(context, "player");
                    try {
                        market.give(player, DoubleArgumentType.getDouble(context, "amount"));
                        context.getSource().sendSystemMessage(Component.literal("§aBalance updated."));
                        return 1;
                    } catch (Exception exception) {
                        context.getSource().sendSystemMessage(Component.literal("§c" + exception.getMessage()));
                        return 0;
                    }
                }))))
                .then(Commands.literal("price")
                .then(Commands.argument("item", StringArgumentType.word())
                .then(Commands.argument("price", DoubleArgumentType.doubleArg(0.01))
                .executes(context -> {
                    try {
                        market.setPrice(StringArgumentType.getString(context, "item"),
                                DoubleArgumentType.getDouble(context, "price"));
                        context.getSource().sendSystemMessage(Component.literal("§aMarket price updated."));
                        return 1;
                    } catch (Exception exception) {
                        context.getSource().sendSystemMessage(Component.literal("§c" + exception.getMessage()));
                        return 0;
                    }
                })))));
    }

    private static int buyAuction(ServerPlayer player, JmbMarket market, long id, int amount) {
        boolean bought = market.buyListing(player, id, amount);
        player.sendSystemMessage(Component.literal(bought
                ? "§aPurchase complete. Items were sent to your inventory/mailbox."
                : "§cListing unavailable, invalid amount, or insufficient funds."));
        return bought ? 1 : 0;
    }
}
