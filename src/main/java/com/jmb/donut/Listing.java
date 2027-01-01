package com.jmb.donut;

public final class Listing {
    public static final long LIFETIME_MILLIS = 72L * 60L * 60L * 1000L;

    public long id;
    public String seller;
    public String item;
    public int amount;
    public double unitPrice;
    public long expiresAt;

    public Listing(long id, String seller, String item, int amount, double unitPrice) {
        this(id, seller, item, amount, unitPrice, System.currentTimeMillis() + LIFETIME_MILLIS);
    }

    public Listing(long id, String seller, String item, int amount, double unitPrice, long expiresAt) {
        this.id = id;
        this.seller = seller;
        this.item = item;
        this.amount = amount;
        this.unitPrice = unitPrice;
        this.expiresAt = expiresAt;
    }
}
