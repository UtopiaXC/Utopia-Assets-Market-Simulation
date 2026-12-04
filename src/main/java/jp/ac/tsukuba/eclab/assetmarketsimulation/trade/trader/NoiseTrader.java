package jp.ac.tsukuba.eclab.assetmarketsimulation.trade.trader;

import jp.ac.tsukuba.eclab.assetmarketsimulation.Config;
import jp.ac.tsukuba.eclab.assetmarketsimulation.StockMarketSim;
import jp.ac.tsukuba.eclab.assetmarketsimulation.control.SimulationConfig;
import jp.ac.tsukuba.eclab.assetmarketsimulation.market.Stock;
import sim.engine.SimState;

/**
 * 噪声交易者
 * - 趋势 + 社交主导 (10/30/60)
 * - 可以使用杠杆 (配资)
 * - 行为更随机
 */
public class NoiseTrader extends BaseTrader {

    private static final double ORDER_PRICE_BUFFER = 0.015; // 噪声更大

    private final double wFundBase;
    private final double wSocialBase;
    private final double wTrendBase;
    private final double noiseStdDev;
    private final int lookbackDays;
    private final double leverageRequestProb;

    private boolean hasSecuredPrincipal = false;

    public NoiseTrader(int id, double initialCash, double riskTolerance, int maxStocks) {
        this(id, initialCash, riskTolerance, maxStocks, null);
    }

    public NoiseTrader(int id, double initialCash, double riskTolerance, int maxStocks, SimulationConfig cfg) {
        super(id, "NOISE", initialCash, riskTolerance, maxStocks,
                Config.AGENT_NOISE_MAX_STOCKS_MIN,
                Config.AGENT_NOISE_MAX_STOCKS_MAX,
                (cfg != null) ? cfg.getValTradeIntervalMinNoise() : Config.AGENT_NOISE_TRADE_INTERVAL_MIN_DAYS,
                (cfg != null) ? cfg.getValTradeIntervalMaxNoise() : Config.AGENT_NOISE_TRADE_INTERVAL_MAX_DAYS,
                (cfg != null) ? cfg.getValDailyScanRatioNoise() : Config.AGENT_NOISE_DAILY_SCAN_RATIO,
                (cfg != null) ? cfg.getValMaxConcentrationNoise() : Config.AGENT_NOISE_MAX_CONCENTRATION);

        this.wFundBase = (cfg != null) ? cfg.getValFundWeightNoise() : Config.VALUATION_FUND_WEIGHT_NOISE;
        this.wSocialBase = (cfg != null) ? cfg.getValSocialWeightNoise() : Config.VALUATION_SOCIAL_WEIGHT_NOISE;
        this.wTrendBase = (cfg != null) ? cfg.getValTrendWeightNoise() : Config.VALUATION_TREND_WEIGHT_NOISE;
        this.noiseStdDev = (cfg != null) ? cfg.getValNoiseStdDevNoise() : Config.VALUATION_NOISE_STDDEV_NOISE;
        this.lookbackDays = (cfg != null) ? cfg.getValLookbackDaysNoise() : Config.VALUATION_LOOKBACK_DAYS_NOISE;
        this.leverageRequestProb = (cfg != null) ? cfg.getLeverageRequestProb() : Config.LEVERAGE_REQUEST_PROB;
        this.trendExtrapolation = Config.VALUATION_TREND_EXTRAPOLATION_NOISE;
        applySimulationConfig(cfg);

        // 噪声交易者社交敏感度更高
        double baseBeta = (cfg != null) ? cfg.getSocialSensitivityBeta() : Config.SOCIAL_SENSITIVITY_BETA;
        this.socialSensitivity = baseBeta * 1.5;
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
        return (portfolio.borrowedCash > 0 && netEquity < 0.0) || totalWealth <= 1000.0;
    }

    @Override
    public void step(SimState state) {
        StockMarketSim model = (StockMarketSim) state;
        if (!shouldRunDailyEvaluation(model)) return;

        // 噪声交易者更容易在保证金充足时申请或追加配资
        if (model.random.nextDouble() < leverageRequestProb * 2.0) {
            double maxLev = model.market.policySlot.getMaxLeverageRatio();
            if (maxLev > 1.0 && model.leverageService != null) {
                model.leverageService.requestLeverage(this, maxLev, model.market);
            }
        }

        // 有时直接随机交易, 有时使用估值模型
        if (model.random.nextDouble() < 0.3) {
            doRandomTrade(model);
        } else {
            executeBeliefRebalance(
                    model,
                    wFundBase, wSocialBase, wTrendBase,
                    noiseStdDev, resolveLookbackDays(lookbackDays),
                    0.93, 1.03, 0.22, 1.00, 2, ORDER_PRICE_BUFFER);
        }
    }

    /**
     * 纯随机交易 (30% 概率)
     */
    private void doRandomTrade(StockMarketSim model) {
        if (model.stocks.isEmpty()) return;

        int currentDay = model.market.getCurrentDay();
        Stock stock = null;
        int totalStocks = model.stocks.size();
        for (int attempt = 0; attempt < totalStocks; attempt++) {
            Stock candidate = (Stock) model.stocks.get(model.random.nextInt(totalStocks));
            if (candidate.currentPrice > 0 && canTradeStock(candidate, currentDay)) {
                stock = candidate;
                break;
            }
        }
        if (stock == null) return;

        double noise = 1.0 + (model.random.nextGaussian() * noiseStdDev);
        double limitPrice = stock.currentPrice * noise;
        if (limitPrice <= 0) return;

        if (model.random.nextBoolean()) {
            boolean alreadyHeld = portfolio.getPositions().containsKey(stock);
            if (!alreadyHeld && !canBuyNewStock()) return;

            double investAmount = Math.min(portfolio.cash * 0.20, getMaxAdditionalInvestment(stock));
            double orderQuantity = Math.floor(investAmount / limitPrice / 100) * 100;
            if (orderQuantity < 100) return;

            double cost = limitPrice * orderQuantity;
            if (portfolio.reserveCash(cost)) {
                if (!model.market.submitBuyOrder(this, stock, orderQuantity, limitPrice)) {
                    portfolio.releaseReservedCash(cost);
                }
            }
        } else {
            double avail = portfolio.getAvailableQuantity(stock);
            double orderQuantity = Math.floor(avail / 100) * 100;
            if (orderQuantity >= 100) {
                model.market.submitSellOrder(this, stock, orderQuantity, limitPrice);
            }
        }
    }

    @Override protected Stock chooseStock(StockMarketSim model) { return null; }
    @Override protected void makeDecision(StockMarketSim model, Stock stock) {}
}