package com.jmb.donut;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.minecraft.server.level.ServerPlayer;

public final class JmbDonutSmp implements ModInitializer {
    public static final String MOD_ID = "jmb_donutsmp";
    private static JmbMarket market;

    @Override
    public void onInitialize() {
        market = new JmbMarket();
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) ->
                JmbCommands.register(dispatcher, market));

        ServerLifecycleEvents.SERVER_STARTED.register(server -> market.start(server));
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> market.stop(server));
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            market.tick(server);
            JmbTabList.tick(server);
        });
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            market.onPlayerJoin(handler.player, server);
            JmbTabList.refresh(server);
        });
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) ->
                JmbTabList.refresh(server));
        ServerLivingEntityEvents.AFTER_DEATH.register((entity, source) -> {
            if (entity instanceof ServerPlayer victim && source.getEntity() instanceof ServerPlayer killer) {
                market.onPlayerKill(killer, victim);
            }
        });
    }

    public static JmbMarket market() {
        return market;
    }
}
