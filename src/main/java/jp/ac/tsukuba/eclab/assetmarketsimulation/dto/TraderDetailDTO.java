package jp.ac.tsukuba.eclab.assetmarketsimulation.dto;

import java.util.List;

/**
 * Trader analysis data
 */
public class TraderDetailDTO {

    // Basic info
    public int traderId;
    public String traderType;
    public boolean isActive;

    // Current metrics
    public TraderMetrics currentMetrics;

    // Historical data for charts
    public List<TraderDayData> history;

    // Current holdings
    public List<Holding> holdings;

    // Leverage & lifecycle events (BORROW, REPAY, MARGIN_CALL, FORCED_LIQUIDATION, BANKRUPTCY)
    public List<AgentEvent> events;

    // Aggregated leverage & lifecycle summary
    public LifecycleSummary lifecycleSummary;

    /**
     * Trader daily data
     */
    public static class TraderDayData {
        public int day;
        public double totalAssets;
        public double privateSavings;
        public double cash;
        public double reservedCash;
        public double stockValue;
        public double riskTolerance;
        public double borrowedCash;
        public double netEquity;
        public double marginRatio;
        public boolean isActive;

        public TraderDayData() {
        }
    }

    /**
     * Current trader metrics summary
     */
    public static class TraderMetrics {
        public double totalAssets;
        public double dailyPnl;
        public double privateSavings;
        public double cash;
        public double reservedCash;
        public double stockValue;
        public double riskTolerance;
        public double borrowedCash;
        public double netEquity;
        public double marginRatio;

        public TraderMetrics() {
        }

        public TraderMetrics(double totalAssets, double dailyPnl, double privateSavings,
                double cash, double reservedCash, double stockValue, double riskTolerance,
                double borrowedCash, double netEquity, double marginRatio) {
            this.totalAssets = totalAssets;
            this.dailyPnl = dailyPnl;
            this.privateSavings = privateSavings;
            this.cash = cash;
            this.reservedCash = reservedCash;
            this.stockValue = stockValue;
            this.riskTolerance = riskTolerance;
            this.borrowedCash = borrowedCash;
            this.netEquity = netEquity;
            this.marginRatio = marginRatio;
        }
    }

    /**
     * Single leverage or lifecycle event for this trader
     */
    public static class AgentEvent {
        public long id;
        public int day;
        public String eventType;
        public double amount;
        public double borrowedAfter;
        public double totalAssets;
        public double netEquity;
        public double marginRatio;
        public String description;

        public AgentEvent() {
        }
    }

    /**
     * Lifecycle & leverage event summary
     */
    public static class LifecycleSummary {
        public int borrowCount;
        public double totalBorrowedAmount;
        public Integer firstBorrowDay;
        public int repayCount;
        public double totalRepaidAmount;
        public Integer firstRepayDay;
        public int marginCallCount;
        public Integer firstMarginCallDay;
        public int forcedLiquidationCount;
        public Integer firstForcedLiquidationDay;
        public boolean bankrupted;
        public Integer bankruptcyDay;
        public double currentBorrowedCash;
        public double currentNetEquity;
        public double currentMarginRatio;
    }

    /**
     * Stock holding info
     */
    public static class Holding {
        public String stockId;
        public double quantity;
        public double price;
        public double marketValue;

        public Holding() {
        }

        public Holding(String stockId, double quantity, double price, double marketValue) {
            this.stockId = stockId;
            this.quantity = quantity;
            this.price = price;
            this.marketValue = marketValue;
        }
    }
}
