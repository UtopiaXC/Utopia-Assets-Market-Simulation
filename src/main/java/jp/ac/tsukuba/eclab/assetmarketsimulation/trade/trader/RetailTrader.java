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
        this.trendExtrapolation = Config.VALUATION_TREND_EXTRAPOLATION_RETAIL;
        applySimulationConfig(cfg);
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
        if (!hasSecuredPrincipal) {
            return netEquity < initialCapitalRecorded * Config.AGENT_RETAIL_DESPAIR_THRESHOLD;
        }
        return netEquity <= 1000.0;
    }

    @Override
    public void step(SimState state) {
        StockMarketSim model = (StockMarketSim) state;
        if (!shouldRunDailyEvaluation(model)) return;

        // 有概率请求配资
        if (model.random.nextDouble() < Config.LEVERAGE_REQUEST_PROB && portfolio.borrowedCash <= 0) {
            double maxLev = model.market.policySlot.getMaxLeverageRatio();
            if (maxLev > 1.0 && model.leverageService != null) {
                model.leverageService.requestLeverage(this, maxLev, model.market);
            }
        }

        executeBeliefRebalance(
                model,
                wFundBase, wSocialBase, wTrendBase,
                noiseStdDev, lookbackDays,
                0.95, 1.05, 0.20, 0.75, 2, ORDER_PRICE_BUFFER);
    }

    @Override protected Stock chooseStock(StockMarketSim model) { return null; }
    @Override protected void makeDecision(StockMarketSim model, Stock stock) {}
}