package jp.ac.tsukuba.eclab.assetmarketsimulation.trade.model;

import jp.ac.tsukuba.eclab.assetmarketsimulation.Config;
import jp.ac.tsukuba.eclab.assetmarketsimulation.control.SimulationConfig;
import jp.ac.tsukuba.eclab.assetmarketsimulation.market.Market;
import jp.ac.tsukuba.eclab.assetmarketsimulation.scenario.PolicySlot;
import jp.ac.tsukuba.eclab.assetmarketsimulation.market.Stock;
import jp.ac.tsukuba.eclab.assetmarketsimulation.trade.Position;
import jp.ac.tsukuba.eclab.assetmarketsimulation.trade.trader.BaseTrader;
import sim.util.Bag;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 杠杆/配资服务 (Leverage Service)
 *
 * 散户和噪声交易者可以向市场 (机构资金池) 请求配资
 * 当保证金率低于维持保证金时触发强制平仓 → 产生轧空现象 (Short Squeeze)
 */
public class LeverageService {

    private final double marginCallRatio;      // 维持保证金率 (e.g., 1.30)
    private final double dailyInterestRate;    // 日利率

    // 统计
    private int totalMarginCalls = 0;
    private int totalForcedLiquidations = 0;

    public LeverageService() {
        this(null);
    }

    public LeverageService(SimulationConfig cfg) {
        if (cfg != null) {
            this.marginCallRatio = cfg.getLeverageMarginCallRatio();
            this.dailyInterestRate = cfg.getLeverageInterestRateDaily();
        } else {
            this.marginCallRatio = Config.LEVERAGE_MARGIN_CALL_RATIO;
            this.dailyInterestRate = Config.LEVERAGE_INTEREST_RATE_DAILY;
        }
    }

    /**
     * 请求配资
     * @param borrower 借款人
     * @param maxLeverageRatio 当前政策允许的最大杠杆倍率
     * @return 实际借入的金额 (0 表示未借)
     */
    /**
     * 请求配资
     * @param borrower 借款人
     * @param maxLeverageRatio 当前政策允许的最大杠杆倍率
     * @return 实际借入的金额 (0 表示未借)
     */
    public double requestLeverage(BaseTrader borrower, double maxLeverageRatio) {
        return requestLeverage(borrower, maxLeverageRatio, null);
    }

    public double requestLeverage(BaseTrader borrower, double maxLeverageRatio, Market market) {
        if (maxLeverageRatio <= 1.0) return 0; // 不允许杠杆

        // 流动性紧缩冲击 (Liquidity Squeeze Shock): 暂停所有新增配资
        if (market != null && market.shockManager != null && market.shockManager.isLiquidityFrozen(market.getCurrentDay())) {
            return 0;
        }

        double netEquity = borrower.portfolio.getNetEquity();
        if (netEquity <= 0) return 0;

        // 存款准备金率约束 (RRR 极高时信贷冻结)
        if (market != null && market.policySlot != null) {
            double rrr = market.policySlot.getRequiredReserveRatio();
            if (rrr >= 0.95) return 0;
        }

        // 当前已借额度与保证金健康度检查（允许保证金充足账户按政策上限追加融资）
        double currentBorrowed = borrower.portfolio.borrowedCash;
        if (currentBorrowed > 0 && borrower.portfolio.getMarginRatio() < this.marginCallRatio + 0.35) {
            return 0;
        }

        // 最大可借 = netEquity × (maxLeverageRatio - 1) - 已借
        double maxBorrowable = netEquity * (maxLeverageRatio - 1.0) - currentBorrowed;
        if (maxBorrowable <= 0) return 0;

        // 实际借入: 根据当前政策目标杠杆上限动态申请配资
        double requestAmount = netEquity * Math.max(0.5, (maxLeverageRatio - 1.0) * 0.75);
        double actualBorrow = Math.min(requestAmount, maxBorrowable);

        if (actualBorrow < 1000) return 0; // 太少不借

        borrower.portfolio.cash += actualBorrow;
        borrower.portfolio.borrowedCash += actualBorrow;

        logAgentLeverageEvent(market, borrower, "BORROW", actualBorrow,
                String.format(Locale.US, "Borrowed %.2f margin cash (Max %.2fx, Total debt %.2f)",
                        actualBorrow, maxLeverageRatio, borrower.portfolio.borrowedCash));

        return actualBorrow;
    }

    /**
     * 检查所有有杠杆的交易者的保证金状态
     * 触发强制平仓
     */
    public void checkMarginCalls(Bag traders, Market market) {
        Set<BaseTrader> toForceLiquidate = new LinkedHashSet<>();

        // 流动性紧缩冲击带来的额外维持保证金上调
        double extraMargin = (market != null && market.shockManager != null) ?
                market.shockManager.getExtraMarginRequirement(market.getCurrentDay()) : 0.0;
        double effectiveMarginCallRatio = this.marginCallRatio + extraMargin;

        for (int i = 0; i < traders.size(); i++) {
            Object obj = traders.get(i);
            if (!(obj instanceof BaseTrader t)) continue;
            if (!t.isActive()) continue;
            if (t.portfolio.borrowedCash <= 0) continue;

            double marginRatio = t.portfolio.getMarginRatio();

            // 保证金率低于维持线 → 强制平仓
            if (marginRatio < effectiveMarginCallRatio) {
                toForceLiquidate.add(t);
                totalMarginCalls++;
                logAgentLeverageEvent(market, t, "MARGIN_CALL", t.portfolio.borrowedCash,
                        String.format(Locale.US, "Margin ratio %.1f%% fell below %.1f%% maintenance requirement",
                                marginRatio * 100.0, effectiveMarginCallRatio * 100.0));
            }
        }

        // 批量执行强制平仓
        for (BaseTrader t : toForceLiquidate) {
            forcedLiquidation(t, market);
        }
    }

    /**
     * 强制平仓: 先用可用现金减债，若仍不足则按目标安全缓冲线计算需卖出缺口，
     * 逐级部分平仓并以跌停价提交击穿盘口的冲击卖单（实际成交款将在撮合时自动还款）。
     */
    private void forcedLiquidation(BaseTrader borrower, Market market) {
        totalForcedLiquidations++;

        // 1. 若账户持有可用现金，优先直接偿还部分融资债务
        double directRepay = 0.0;
        if (borrower.portfolio.cash > 0 && borrower.portfolio.borrowedCash > 0) {
            directRepay = Math.min(borrower.portfolio.cash, borrower.portfolio.borrowedCash);
            borrower.portfolio.cash -= directRepay;
            borrower.portfolio.borrowedCash -= directRepay;
            if (directRepay >= 0.01) {
                logAgentLeverageEvent(market, borrower, "REPAY", directRepay,
                        String.format(Locale.US, "Direct cash debt repayment %.2f during margin call (Debt left %.2f)",
                                directRepay, borrower.portfolio.borrowedCash));
            }
        }

        if (borrower.portfolio.borrowedCash <= 0 || borrower.portfolio.getMarginRatio() >= this.marginCallRatio) {
            logAgentLeverageEvent(market, borrower, "FORCED_LIQUIDATION", directRepay,
                    String.format(Locale.US, "Forced liquidation resolved via cash repayment %.2f", directRepay));
            return;
        }

        // 2. 计算恢复至安全缓冲线 (marginCallRatio + 0.15) 所需的平仓回款目标
        double safeRatio = this.marginCallRatio + 0.15;
        double totalAssets = borrower.portfolio.getTotalAssets();
        double borrowed = borrower.portfolio.borrowedCash;
        double denom = Math.max(0.05, safeRatio - 1.0);
        double targetProceeds = Math.max(1000.0, (safeRatio * borrowed - totalAssets) / denom);

        // 3. 按持仓市值从大到小逐级卖出可用持仓，直到满足缺口
        Map<Stock, Position> positions = borrower.portfolio.getPositions();
        List<Map.Entry<Stock, Position>> sortedEntries = new ArrayList<>(positions.entrySet());
        sortedEntries.sort(Comparator.comparingDouble(
                (Map.Entry<Stock, Position> e) -> e.getValue().availableQuantity * e.getKey().currentPrice
        ).reversed().thenComparing(e -> e.getKey().stockId != null ? e.getKey().stockId : ""));

        double remainingProceeds = targetProceeds;
        double submittedSellValue = 0.0;
        int submittedOrders = 0;
        for (Map.Entry<Stock, Position> entry : sortedEntries) {
            if (remainingProceeds <= 0) break;

            Stock stock = entry.getKey();
            double availableQty = Math.floor(entry.getValue().availableQuantity / 100.0) * 100.0;
            if (availableQty < 100.0) continue;

            double impactPrice = Math.max(0.01, stock.limitDown);
            double desiredQty = Math.ceil(remainingProceeds / impactPrice / 100.0) * 100.0;
            double sellQty = Math.min(availableQty, Math.max(100.0, desiredQty));

            if (market.submitSellOrder(borrower, stock, sellQty, impactPrice)) {
                double orderVal = sellQty * impactPrice;
                remainingProceeds -= orderVal;
                submittedSellValue += orderVal;
                submittedOrders++;
            }
        }

        logAgentLeverageEvent(market, borrower, "FORCED_LIQUIDATION",
                submittedSellValue > 0 ? submittedSellValue : directRepay,
                String.format(Locale.US, "Forced liquidation: %d limit-down sell order(s) (est. %.2f), cash repaid %.2f",
                        submittedOrders, submittedSellValue, directRepay));
    }

    /**
     * 每日利息计费 (联动基准利率政策)
     */
    public void chargeDailyInterest(Bag traders) {
        chargeDailyInterest(traders, null);
    }

    public void chargeDailyInterest(Bag traders, Market market) {
        double rate = dailyInterestRate;
        if (market != null && market.policySlot != null) {
            double benchmarkRate = market.policySlot.getBenchmarkInterestRate();
            rate = (benchmarkRate + 0.05) / 250.0;
        }

        for (int i = 0; i < traders.size(); i++) {
            Object obj = traders.get(i);
            if (!(obj instanceof BaseTrader t)) continue;
            if (!t.isActive()) continue;
            if (t.portfolio.borrowedCash <= 0) continue;

            double interest = t.portfolio.borrowedCash * rate;
            t.portfolio.cash -= interest;
            // 利息不增加借款本金，但减少现金
        }
    }

    public int getTotalMarginCalls() {
        return totalMarginCalls;
    }

    public int getTotalForcedLiquidations() {
        return totalForcedLiquidations;
    }

    private void logAgentLeverageEvent(Market market, BaseTrader trader, String eventType,
                                       double amount, String description) {
        if (market == null) return;
        market.logAgentEvent(trader, eventType, amount, description);
    }
}
