package jp.ac.tsukuba.eclab.assetmarketsimulation.trade.trader;

import jp.ac.tsukuba.eclab.assetmarketsimulation.Config;
import jp.ac.tsukuba.eclab.assetmarketsimulation.StockMarketSim;
import jp.ac.tsukuba.eclab.assetmarketsimulation.control.SimulationConfig;
import jp.ac.tsukuba.eclab.assetmarketsimulation.market.Stock;
import sim.engine.SimState;

/**
 * 机构交易者
 * - 基本面权重高 (80%)
 * - 不使用杠杆 (作为配资提供方)
 * - 提供流动性
 */
public class InstitutionalTrader extends BaseTrader {

    private static final double ORDER_PRICE_BUFFER = 0.01;

    // 估值参数
    private final double wFundBase;
    private final double wSocialBase;
    private final double wTrendBase;
    private final double noiseStdDev;
    private final int lookbackDays;

    public InstitutionalTrader(int id, double initialCash, double riskTolerance, int maxStocks) {
        this(id, initialCash, riskTolerance, maxStocks, null);
    }

    public InstitutionalTrader(int id, double initialCash, double riskTolerance, int maxStocks, SimulationConfig cfg) {
        super(id, "INSTITUTIONAL", initialCash, riskTolerance, maxStocks,
                Config.AGENT_INSTITUTIONAL_MAX_STOCKS_MIN,
                Config.AGENT_INSTITUTIONAL_MAX_STOCKS_MAX,
                (cfg != null) ? cfg.getValTradeIntervalMinInst() : Config.AGENT_INSTITUTIONAL_TRADE_INTERVAL_MIN_DAYS,
                (cfg != null) ? cfg.getValTradeIntervalMaxInst() : Config.AGENT_INSTITUTIONAL_TRADE_INTERVAL_MAX_DAYS,
                (cfg != null) ? cfg.getValDailyScanRatioInst() : Config.AGENT_INSTITUTIONAL_DAILY_SCAN_RATIO,
                (cfg != null) ? cfg.getValMaxConcentrationInst() : Config.AGENT_INSTITUTIONAL_MAX_CONCENTRATION);

        this.wFundBase = (cfg != null) ? cfg.getValFundWeightInst() : Config.VALUATION_FUND_WEIGHT_INST;
        this.wSocialBase = (cfg != null) ? cfg.getValSocialWeightInst() : Config.VALUATION_SOCIAL_WEIGHT_INST;
        this.wTrendBase = (cfg != null) ? cfg.getValTrendWeightInst() : Config.VALUATION_TREND_WEIGHT_INST;
        this.noiseStdDev = (cfg != null) ? cfg.getValNoiseStdDevInst() : Config.VALUATION_NOISE_STDDEV_INST;
        this.lookbackDays = (cfg != null) ? cfg.getValLookbackDaysInst() : Config.VALUATION_LOOKBACK_DAYS_INST;
        this.trendExtrapolation = Config.VALUATION_TREND_EXTRAPOLATION_INST;
        applySimulationConfig(cfg);
    }

    public int getBaseLookbackDays() {
        return lookbackDays;
    }

    @Override
    public boolean isBankrupt() {
        if (!this.isActive() || initialCapitalRecorded <= 0) return false;
        double netEquity = portfolio.getNetEquity();
        return netEquity < 0.0 || calculateCurrentNav() < initialCapitalRecorded * Config.AGENT_INSTITUTIONAL_BANKRUPTCY_THRESHOLD;
    }

    @Override
    public void step(SimState state) {
        StockMarketSim model = (StockMarketSim) state;
        if (!shouldRunDailyEvaluation(model)) return;
        executeBeliefRebalance(
                model,
                wFundBase, wSocialBase, wTrendBase,
                noiseStdDev, resolveLookbackDays(lookbackDays),
                0.92, 1.08, 0.05, 0.25, 4, ORDER_PRICE_BUFFER);
    }

    @Override
    protected boolean shouldIncludeAllHeldInScan() {
        return true;
    }

    @Override protected Stock chooseStock(StockMarketSim model) { return null; }
    @Override protected void makeDecision(StockMarketSim model, Stock stock) {}
}