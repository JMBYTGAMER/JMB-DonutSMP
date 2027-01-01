package com.jmb.donut;

public final class MarketItem {
    public final String id;
    public final double basePrice;
    public double price;
    public double previousPrice;
    public double demand;
    public double supply;
    public long trades;
    public long volume;

    public MarketItem(String id, double basePrice) {
        this.id = id;
        this.basePrice = basePrice;
        this.price = basePrice;
        this.previousPrice = basePrice;
    }

    public double trend() {
        return previousPrice <= 0 ? 0.0 : (price - previousPrice) / previousPrice;
    }

    /** Records completed trade statistics only; callers update demand/supply by transaction type. */
    public void recordTrade(int amount) {
        if (amount <= 0) return;
        trades++;
        volume += amount;
    }

    public void update(double floor, double ceiling) {
        previousPrice = price;
        double pressure = (demand - supply) / Math.max(16.0, demand + supply);
        double meanReversion = (basePrice - price) / Math.max(basePrice, price) * 0.025;
        double adjustment = pressure * 0.12 + meanReversion;
        price *= 1.0 + Math.max(-0.12, Math.min(0.12, adjustment));
        price = Math.max(basePrice * floor, Math.min(basePrice * ceiling, price));
        demand *= 0.72;
        supply *= 0.72;
    }
}
