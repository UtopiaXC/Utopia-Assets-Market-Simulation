package jp.ac.tsukuba.eclab.assetmarketsimulation.trade.trader;

import jp.ac.tsukuba.eclab.assetmarketsimulation.Config;
import jp.ac.tsukuba.eclab.assetmarketsimulation.StockMarketSim;
import jp.ac.tsukuba.eclab.assetmarketsimulation.control.SimulationConfig;
import jp.ac.tsukuba.eclab.assetmarketsimulation.market.Stock;
import sim.engine.SimState;

/**
 * 普通散户交易者
 * - 基本面与趋势各半 (50/25/25)
 * - 可以使用杠杆 (配资)
 * - 有保本/止盈/破产逻辑
 */
public class RetailTrader extends BaseTrader {

    private static final double ORDER_PRICE_BUFFER = 0.01;

    private final double wFundBase;
    private final double wSocialBase;
    private final double wTrendBase;
    private final double noiseStdDev;
    private final int lookbackDays;
    private final double leverageRequestProb;

    // 是否已经完成保本操作
    private boolean hasSecuredPrincipal = false;

    public RetailTrader(int id, double initialCash, double riskTolerance, int maxStocks) {
        this(id, initialCash, riskTolerance, maxStocks, null);
    }

    public RetailTrader(int id, double initialCash, double riskTolerance, int maxStocks, SimulationConfig cfg) {
        super(id, "RETAIL", initialCash, riskTolerance, maxStocks,
                Config.AGENT_RETAIL_MAX_STOCKS_MIN,
                Config.AGENT_RETAIL_MAX_STOCKS_MAX,
                (cfg != null) ? cfg.getValTradeIntervalMinRetail() : Config.AGENT_RETAIL_TRADE_INTERVAL_MIN_DAYS,
                (cfg != null) ? cfg.getValTradeIntervalMaxRetail() : Config.AGENT_RETAIL_TRADE_INTERVAL_MAX_DAYS,
                (cfg != null) ? cfg.getValDailyScanRatioRetail() : Config.AGENT_RETAIL_DAILY_SCAN_RATIO,
                (cfg != null) ? cfg.getValMaxConcentrationRetail() : Config.AGENT_RETAIL_MAX_CONCENTRATION);

        this.wFundBase = (cfg != null) ? cfg.getValFundWeightRetail() : Config.VALUATION_FUND_WEIGHT_RETAIL;
        this.wSocialBase = (cfg != null) ? cfg.getValSocialWeightRetail() : Config.VALUATION_SOCIAL_WEIGHT_RETAIL;
        this.wTrendBase = (cfg != null) ? cfg.getValTrendWeightRetail() : Config.VALUATION_TREND_WEIGHT_RETAIL;
        this.noiseStdDev = (cfg != null) ? cfg.getValNoiseStdDevRetail() : Config.VALUATION_NOISE_STDDEV_RETAIL;
        this.lookbackDays = (cfg != null) ? cfg.getValLookbackDaysRetail() : Config.VALUATION_LOOKBACK_DAYS_RETAIL;
        this.leverageRequestProb = (cfg != null) ? cfg.getLeverageRequestProb() : Config.LEVERAGE_REQUEST_PROB;
        this.trendExtrapolation = Config.VALUATION_TREND_EXTRAPOLATION_RETAIL;
        applySimulationConfig(cfg);
    }

    public int getBaseLookbackDays() {
        return lookbackDays;
    }

    @Override
    public double checkWithdrawal() {
        if (!this.isActive()) return 0;
        double unencumberedCash = portfolio.cash - portfolio.borrowedCash;
        if (unencumberedCash <= 0) return 0;

        double withdrawAmount = 0;

        if (!hasSecuredPrincipal) {
            if (unencumberedCash > initialCapitalRecorded * Config.AGENT_RETAIL_PRINCIPAL_SECURE_BUFFER) {
                withdrawAmount = Math.min(initialCapitalRecorded, unencumberedCash);
                hasSecuredPrincipal = true;
            }
        } else {
            double totalStockValue = portfolio.getTotalStockValue();
            double totalAssets = portfolio.cash + totalStockValue;
            if (unencumberedCash > totalAssets * Config.AGENT_RETAIL_PROFIT_SKIM_TRIGGER && unencumberedCash > 10000) {
                withdrawAmount = unencumberedCash * Config.AGENT_RETAIL_PROFIT_SKIM_RATIO;
            }
        }
        return withdrawAmount;
    }

    @Override
    public boolean isBankrupt() {
        if (!this.isActive() || initialCapitalRecorded <= 0) return false;
        double netEquity = portfolio.getNetEquity();
        double totalWealth = netEquity + privateSavings;
        if (!hasSecuredPrincipal) {
            return (portfolio.borrowedCash > 0 && netEquity < 0.0)
                    || totalWealth < initialCapitalRecorded * Config.AGENT_RETAIL_DESPAIR_THRESHOLD;
        }
        // 已将本金撤出至私密储蓄后，仅当杠杆穿仓或含储蓄总净值彻底耗尽才算破产，避免因账户留存零钱少而误判破产
        return (portfolio.borrowedCash > 0 && netEquity < 0.0) || totalWealth <= 1000.0;
    }

    @Override
    public void step(SimState state) {
        StockMarketSim model = (StockMarketSim) state;
        if (!shouldRunDailyEvaluation(model)) return;

        // 在保证金安全余量充足时请求或追加配资
        if (model.random.nextDouble() < leverageRequestProb) {
            double maxLev = model.market.policySlot.getMaxLeverageRatio();
            if (maxLev > 1.0 && model.leverageService != null) {
                model.leverageService.requestLeverage(this, maxLev, model.market);
            }
        }

        executeBeliefRebalance(
                model,
                wFundBase, wSocialBase, wTrendBase,
                noiseStdDev, resolveLookbackDays(lookbackDays),
                0.95, 1.05, 0.20, 0.75, 2, ORDER_PRICE_BUFFER);
    }

    @Override protected Stock chooseStock(StockMarketSim model) { return null; }
    @Override protected void makeDecision(StockMarketSim model, Stock stock) {}
}