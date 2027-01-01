package com.jmb.donut;

import java.util.UUID;

public final class Account {
    public final UUID uuid;
    public String name;
    public double balance;

    // Persistent player progression and economy statistics.
    public String job = "none";
    public long jobXp;
    public double totalEarned;
    public double totalSpent;
    public long trades;
    public int kills;
    public int deaths;
    public long lastDailyDay = -1L;
    public int dailyStreak;
    public int crateKeys;

    public Account(UUID uuid, String name, double balance) {
        this.uuid = uuid;
        this.name = name;
        this.balance = balance;
    }

    public int jobLevel() {
        return (int)Math.min(100L, 1L + Math.max(0L, jobXp) / 250L);
    }
}
