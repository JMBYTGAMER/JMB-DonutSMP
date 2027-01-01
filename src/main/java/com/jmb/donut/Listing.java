package com.jmb.donut;

import java.util.UUID;

public final class Listing {
    public static final long LIFETIME_MILLIS = 72L * 60L * 60L * 1000L;

    public long id;
    public String seller;
    /** Stable owner identity; null only for legacy records and offline traders. */
    public final UUID sellerUuid;
    public String item;
    public int amount;
    public double unitPrice;
    public long expiresAt;

    public Listing(long id, String seller, String item, int amount, double unitPrice) {
        this(id, seller, null, item, amount, unitPrice,
                System.currentTimeMillis() + LIFETIME_MILLIS);
    }

    public Listing(long id, String seller, UUID sellerUuid, String item, int amount, double unitPrice) {
        this(id, seller, sellerUuid, item, amount, unitPrice,
                System.currentTimeMillis() + LIFETIME_MILLIS);
    }

    public Listing(long id, String seller, String item, int amount, double unitPrice, long expiresAt) {
        this(id, seller, null, item, amount, unitPrice, expiresAt);
    }

    public Listing(long id, String seller, UUID sellerUuid, String item, int amount,
                   double unitPrice, long expiresAt) {
        this.id = id;
        this.seller = seller;
        this.sellerUuid = sellerUuid;
        this.item = item;
        this.amount = amount;
        this.unitPrice = unitPrice;
        this.expiresAt = expiresAt;
    }
}
