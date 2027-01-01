package com.jmb.donut;

import com.mojang.authlib.GameProfile;
import net.fabricmc.fabric.api.entity.FakePlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundTabListPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

/**
 * Lightweight tab-list presentation for the offline AI survivor profiles.
 * The profile rows are client-side tab entries only: they are not connected
 * players or ticking world entities and therefore do not keep chunks loaded.
 */
public final class JmbTabList {
    private record BotProfile(String name, UUID id) {}

    private static final List<BotProfile> AI_PROFILES = List.of(
            profile("AI_Miner"),
            profile("AI_Farmer"),
            profile("AI_Hunter"),
            profile("AI_Explorer")
    );

    private static int lastOnlineCount = -1;
    private static int tickCounter;

    private JmbTabList() {}

    public static void refresh(MinecraftServer server) {
        List<ServerPlayer> viewers = server.getPlayerList().getPlayers();
        if (viewers.isEmpty()) {
            lastOnlineCount = -1;
            return;
        }

        for (ServerPlayer viewer : viewers) {
            for (BotProfile entry : AI_PROFILES) {
                FakePlayer fake = FakePlayer.get(server.overworld(),
                        new GameProfile(entry.id(), entry.name()));
                viewer.connection.send(ClientboundPlayerInfoUpdatePacket
                        .createPlayerInitializing(List.of(fake)));
            }

            Component header = Component.literal("◆ JMB DONUTSMP ◆")
                    .withStyle(Style.EMPTY.withColor(TextColor.fromRgb(0xFFCC55)).withBold(true))
                    .append(Component.literal("\nSURVIVAL  •  ECONOMY  •  AUCTIONS")
                            .withStyle(Style.EMPTY.withColor(TextColor.fromRgb(0x55D7FF))));
            Component footer = Component.literal("REAL PLAYERS  ")
                    .withStyle(Style.EMPTY.withColor(TextColor.fromRgb(0xAAB4C4)))
                    .append(Component.literal(String.valueOf(viewers.size()))
                            .withStyle(Style.EMPTY.withColor(TextColor.fromRgb(0x55DD88)).withBold(true)))
                    .append(Component.literal("    AI ADVENTURERS  ")
                            .withStyle(Style.EMPTY.withColor(TextColor.fromRgb(0xAAB4C4))))
                    .append(Component.literal(String.valueOf(AI_PROFILES.size()))
                            .withStyle(Style.EMPTY.withColor(TextColor.fromRgb(0xC58AFF)).withBold(true)))
                    .append(Component.literal("\n/jmb  •  /ah  •  /market")
                            .withStyle(Style.EMPTY.withColor(TextColor.fromRgb(0x55D7FF))));
            viewer.connection.send(new ClientboundTabListPacket(header, footer));
        }

        lastOnlineCount = viewers.size();
    }

    public static void tick(MinecraftServer server) {
        tickCounter++;
        if (tickCounter < 20) return;
        tickCounter = 0;
        int online = server.getPlayerList().getPlayerCount();
        if (online != lastOnlineCount) refresh(server);
    }

    private static BotProfile profile(String name) {
        UUID id = UUID.nameUUIDFromBytes(("jmb-donutsmp-ai:" + name).getBytes(StandardCharsets.UTF_8));
        return new BotProfile(name, id);
    }
}
