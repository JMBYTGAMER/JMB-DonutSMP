package com.jmb.donut;

import java.util.UUID;

public final class MailEntry {
    public final UUID owner;
    public final String item;
    public int amount;

    public MailEntry(UUID owner, String item, int amount) {
        this.owner = owner;
        this.item = item;
        this.amount = amount;
    }
}
