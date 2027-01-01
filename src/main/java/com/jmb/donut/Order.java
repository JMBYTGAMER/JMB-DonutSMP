package com.jmb.donut;

import java.util.UUID;

public final class Order {
    public static final long LIFETIME_MILLIS = 72L * 60L * 60L * 1000L;

    public long id;
    public String buyer;
    /** Stable owner identity; null only for legacy records and offline traders. */
    public final UUID buyerUuid;
    public String item;
    public int amount;
    public double maxUnitPrice;
    public double escrowRemaining;
    public long expiresAt;

    public Order(long id, String buyer, String item, int amount, double maxUnitPrice) {
        this(id, buyer, null, item, amount, maxUnitPrice, amount * maxUnitPrice,
                System.currentTimeMillis() + LIFETIME_MILLIS);
    }

    public Order(long id, String buyer, UUID buyerUuid, String item, int amount, double maxUnitPrice,
                 double escrowRemaining, long expiresAt) {
        this.id = id;
        this.buyer = buyer;
        this.buyerUuid = buyerUuid;
        this.item = item;
        this.amount = amount;
        this.maxUnitPrice = maxUnitPrice;
        this.escrowRemaining = escrowRemaining;
        this.expiresAt = expiresAt;
    }

    public Order(long id, String buyer, String item, int amount, double maxUnitPrice,
                 double escrowRemaining, long expiresAt) {
        this(id, buyer, null, item, amount, maxUnitPrice, escrowRemaining, expiresAt);
    }
}
