package com.jmb.donut;

import java.util.HashMap;
import java.util.Map;

/**
 * Persistent, lightweight survival profile for a virtual AI player.
 * It advances in occasional server-thread cycles; it creates no ticking
 * entities, worker threads, or extra chunk tickets.
 */
public final class OfflinePlayerAI {
    public enum Role { MINER, FARMER, HUNTER, EXPLORER }

    public final String name;
    public final Role role;
    public long experience;
    public long actions;
    public long rareLootFinds;
    public double balance = 1000.0;
    public final Map<String, Integer> inventory = new HashMap<>();

    public OfflinePlayerAI(String name, Role role) {
        this.name = name;
        this.role = role;
    }

    public int level() {
        return (int) Math.min(100L, 1L + Math.max(0L, experience) / 600L);
    }

    public int itemCount() {
        int total = 0;
        for (int amount : inventory.values()) {
            if (amount > 0) total += amount;
        }
        return total;
    }

    public void collect(String itemId, int amount) {
        if (itemId == null || amount <= 0) return;
        inventory.merge(itemId, amount, (current, added) -> Math.min(64, current + added));
    }

    public String roleName() {
        return role.name().toLowerCase(java.util.Locale.ROOT);
    }
}
