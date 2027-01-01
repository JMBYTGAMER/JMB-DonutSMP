package com.jmb.donut;

import java.util.Locale;

/**
 * A deterministic, fully offline trader policy. Each trader has a different
 * strategy; the market engine supplies the current market and inventory data.
 */
public final class OfflineTraderAI {
    public enum Style { BALANCED, SPECIALIST, VOLUME, MOMENTUM, HIGH_RISK }

    public final String name;
    public final Style style;
    private final String specialty;

    public OfflineTraderAI(String name, Style style, String specialty) {
        this.name = name;
        this.style = style;
        this.specialty = specialty;
    }

    public int targetStock(String itemId, double basePrice) {
        int target = basePrice <= 20 ? 72 : basePrice <= 200 ? 42 : basePrice <= 1000 ? 20 : 9;
        if (style == Style.VOLUME) target = (int)(target * 1.45);
        if (style == Style.SPECIALIST && isSpecialty(itemId)) target = (int)(target * 1.8);
        if (style == Style.HIGH_RISK && basePrice >= 500) target = (int)(target * 1.35);
        return Math.max(4, Math.min(128, target));
    }

    /** Higher scores mean the trader should pay more attention to this item. */
    public double score(MarketItem item, int stock) {
        int target = targetStock(item.id, item.basePrice);
        double stockPressure = (target - stock) / (double)Math.max(1, target);
        double demandPressure = (item.demand - item.supply) / Math.max(12.0, item.demand + item.supply);
        double valueDeviation = Math.log(Math.max(0.05, item.price / item.basePrice));
        double trend = item.trend();
        double styleSignal = switch (style) {
            case BALANCED -> demandPressure * 0.25;
            case SPECIALIST -> isSpecialty(item.id) ? 0.65 : -0.12;
            case VOLUME -> demandPressure * 0.55;
            case MOMENTUM -> trend * 1.7 + valueDeviation * 0.25;
            case HIGH_RISK -> Math.abs(valueDeviation) * 0.55 + trend * 0.8;
        };
        return stockPressure * 1.15 + demandPressure * 0.5 + styleSignal;
    }

    public int quantity(int stock, int target, double basePrice) {
        int gap = Math.abs(stock - target);
        int maximum = style == Style.VOLUME ? 16 : basePrice >= 1000 ? 3 : 10;
        return Math.max(1, Math.min(maximum, Math.max(1, gap / 2)));
    }

    public double askPrice(MarketItem item) {
        double margin = switch (style) {
            case BALANCED -> 0.055;
            case SPECIALIST -> isSpecialty(item.id) ? 0.13 : 0.075;
            case VOLUME -> 0.018;
            case MOMENTUM -> item.trend() > 0 ? 0.095 : 0.035;
            case HIGH_RISK -> 0.12 + Math.min(0.08, Math.abs(item.trend()));
        };
        return clamp(item.price * (1.0 + margin), item.basePrice * 0.35, item.basePrice * 4.0);
    }

    public double bidPrice(MarketItem item) {
        double discount = switch (style) {
            case BALANCED -> 0.055;
            case SPECIALIST -> isSpecialty(item.id) ? 0.012 : 0.075;
            case VOLUME -> 0.025;
            case MOMENTUM -> item.trend() > 0 ? 0.015 : 0.09;
            case HIGH_RISK -> item.trend() > 0 ? 0.0 : 0.11;
        };
        double urgency = Math.max(0.0, item.demand - item.supply) / Math.max(80.0, item.demand + item.supply) * 0.035;
        return clamp(item.price * (1.0 - discount + urgency), item.basePrice * 0.30, item.basePrice * 3.8);
    }

    public String description() {
        return switch (style) {
            case BALANCED -> "Balanced trader · steady bids and asks";
            case SPECIALIST -> "Gem specialist · prioritises diamonds and emeralds";
            case VOLUME -> "Bulk broker · high volume, thin margins";
            case MOMENTUM -> "Trend follower · reacts to recent price movement";
            case HIGH_RISK -> "Risk trader · targets volatility and scarce goods";
        };
    }

    private boolean isSpecialty(String itemId) {
        String id = itemId.toLowerCase(Locale.ROOT);
        return id.endsWith(":diamond") || id.endsWith(":emerald") || id.endsWith(":diamond_block");
    }

    private static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }
}
