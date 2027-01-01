package com.jmb.donut;

public final class Order {
    public static final long LIFETIME_MILLIS = 72L * 60L * 60L * 1000L;

    public long id;
    public String buyer;
    public String item;
    public int amount;
    public double maxUnitPrice;
    public double escrowRemaining;
    public long expiresAt;

    public Order(long id, String buyer, String item, int amount, double maxUnitPrice) {
        this(id, buyer, item, amount, maxUnitPrice, amount * maxUnitPrice,
                System.currentTimeMillis() + LIFETIME_MILLIS);
    }

    public Order(long id, String buyer, String item, int amount, double maxUnitPrice,
                 double escrowRemaining, long expiresAt) {
        this.id = id;
        this.buyer = buyer;
        this.item = item;
        this.amount = amount;
        this.maxUnitPrice = maxUnitPrice;
        this.escrowRemaining = escrowRemaining;
        this.expiresAt = expiresAt;
    }
}
