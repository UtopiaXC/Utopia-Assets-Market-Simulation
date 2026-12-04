package jp.ac.tsukuba.eclab.assetmarketsimulation.trade.trader;

import jp.ac.tsukuba.eclab.assetmarketsimulation.Config;
import jp.ac.tsukuba.eclab.assetmarketsimulation.StockMarketSim;
import jp.ac.tsukuba.eclab.assetmarketsimulation.market.Stock;
import jp.ac.tsukuba.eclab.assetmarketsimulation.trade.Portfolio;
import jp.ac.tsukuba.eclab.assetmarketsimulation.trade.model.SocialNetwork;
import sim.engine.SimState;
import sim.engine.Steppable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import jp.ac.tsukuba.eclab.assetmarketsimulation.trade.model.ValuationService;
import sim.util.Bag;

public abstract class BaseTrader implements Steppable {

    public final int traderId;
    public final String traderType;
    public Portfolio portfolio;

    public double riskTolerance;
    public int maxStocks;
    protected int personalLookbackDays = -1;

    // 社交网络参数 (Slides Page 4 & 8)
    public double socialSensitivity; // β: Social Sensitivity
    public int topKNeighbors;        // K: Top Neighbors Count
    public double trendExtrapolation = 1.0; // λ_i: 个体趋势外推系数

    private double alphaEmaLambda = Config.SOCIAL_ALPHA_EMA_LAMBDA;
    private double varianceEmaLambda = Config.SOCIAL_VARIANCE_EMA_LAMBDA;
    private int reputationWarmupDays = Config.SOCIAL_REPUTATION_WARMUP_DAYS;
    private double reputationScaleKappa = Config.SOCIAL_REPUTATION_SCALE_KAPPA;

    // 信念向量 φ_A: 每只股票的信念价格
    private Map<Stock, Double> beliefs = new LinkedHashMap<>();

    // 最新一次计算得到的社交影响 JSON 字符串
    private String lastInfluenceJson = null;

    // 个人场外储蓄 (Private Savings)
    public double privateSavings = 0;

    // 初始投入记录 (用于计算保本和盈亏)
    public double initialCapitalRecorded;

    // 活跃状态标记 (false 表示已破产或离场)
    private boolean isActive = true;

    private final double mutationRate;
    private final double mutationStdDev;

    protected int maxStocksLimit;
    protected int minStocksLimit;

    protected final Map<Stock, Integer> nextTradeDayByStock = new LinkedHashMap<>();
    private final int tradeIntervalMinDays;
    private final int tradeIntervalMaxDays;
    protected final double dailyScanRatio;
    protected final double maxSingleStockConcentration;
    private int lastEvaluatedDay = -1;
    private int scheduledDay = -1;
    private int scheduledStepInDay = -1;

    public BaseTrader(int id, String type, double initialCash, double riskTolerance,
                      int maxStocks, int minStocksLimit, int maxStocksLimit,
                      int tradeIntervalMinDays, int tradeIntervalMaxDays) {
        this(id, type, initialCash, riskTolerance, maxStocks, minStocksLimit, maxStocksLimit,
                tradeIntervalMinDays, tradeIntervalMaxDays, 1.0, 1.0);
    }

    public BaseTrader(int id, String type, double initialCash, double riskTolerance,
                      int maxStocks, int minStocksLimit, int maxStocksLimit,
                      int tradeIntervalMinDays, int tradeIntervalMaxDays,
                      double dailyScanRatio, double maxSingleStockConcentration) {

        this.traderId = id;
        this.traderType = type;
        this.portfolio = new Portfolio(initialCash);

        this.initialCapitalRecorded = initialCash;
        this.riskTolerance = riskTolerance;
        this.maxStocks = maxStocks;
        this.minStocksLimit = minStocksLimit;
        this.maxStocksLimit = maxStocksLimit;
        this.tradeIntervalMinDays = tradeIntervalMinDays;
        this.tradeIntervalMaxDays = tradeIntervalMaxDays;
        this.dailyScanRatio = Math.max(0.001, Math.min(1.0, dailyScanRatio));
        this.maxSingleStockConcentration = Math.max(0.01, Math.min(1.0, maxSingleStockConcentration));
        this.mutationRate = Config.AGENT_MUTATION_RATE;
        this.mutationStdDev = Config.AGENT_MUTATION_STDDEV;

        // 默认社交网络参数
        this.socialSensitivity = Config.SOCIAL_SENSITIVITY_BETA;
        this.topKNeighbors = Config.SOCIAL_TOP_K_NEIGHBORS;
    }

    public boolean isActive() {
        return isActive;
    }

    public void setActive(boolean active) {
        this.isActive = active;
    }

    /**
     * 获取对某股票的当前信念价格
     */
    public double getBelief(Stock stock) {
        return beliefs.getOrDefault(stock, stock.currentPrice);
    }

    /**
     * 更新对某股票的信念
     */
    public void setBelief(Stock stock, double belief) {
        beliefs.put(stock, belief);
    }

    public String getLastInfluenceJson() {
        return lastInfluenceJson;
    }

    public void setLastInfluenceJson(String json) {
        this.lastInfluenceJson = json;
    }

    /**
     * 生成格式化的社交影响 JSON 字符串 (兼容旧版前端字段与新版拓展)
     */
    public String buildInfluenceJson(Stock stock, List<SocialNetwork.NeighborEntry> entries) {
        if (entries == null || entries.isEmpty()) return "[]";
        StringBuilder json = new StringBuilder("[");
        for (int j = 0; j < entries.size(); j++) {
            SocialNetwork.NeighborEntry entry = entries.get(j);
            json.append(String.format(
                    Locale.US,
                    "{\"neighborId\":%d,\"type\":\"%s\",\"similarity\":%.4f,\"reputation\":%.4f,\"weight\":%.4f,\"belief\":%.4f}%s",
                    entry.neighbor.traderId,
                    entry.isInstitutional ? "INSTITUTIONAL" : "PEER",
                    entry.similarity,
                    entry.reputation,
                    entry.weight,
                    entry.neighbor.getBelief(stock),
                    (j < entries.size() - 1) ? "," : ""
            ));
        }
        json.append("]");
        return json.toString();
    }

    // 净资产与历史业绩追踪 (用于动态信誉评分)
    private double lastDayNav = -1.0;
    private double meanAlpha = 0.0;
    private double varianceAlpha = 0.0;
    private double reputationScore = 0.0; // R_{k,t} in [-1, 1]
    private int activeDaysCount = 0;

    /**
     * 计算当前时刻的总净资产价值 (NAV)
     * NAV = 净权益 (含股票市值、现金、冻结现金 - 借款) + 场外储蓄
     */
    public double calculateCurrentNav() {
        return this.portfolio.getNetEquity() + this.privateSavings;
    }

    public double getReputationScore() {
        return reputationScore;
    }

    public void setReputationScore(double score) {
        this.reputationScore = score;
    }

    public double getLastDayNav() {
        return lastDayNav;
    }

    public void setLastDayNav(double nav) {
        this.lastDayNav = nav;
    }

    public int getActiveDaysCount() {
        return activeDaysCount;
    }

    public void applySimulationConfig(jp.ac.tsukuba.eclab.assetmarketsimulation.control.SimulationConfig cfg) {
        if (cfg == null) return;
        this.socialSensitivity = cfg.getSocialSensitivityBeta();
        this.topKNeighbors = cfg.getSocialTopK();
        this.alphaEmaLambda = cfg.getSocialAlphaEmaLambda();
        this.varianceEmaLambda = cfg.getSocialVarianceEmaLambda();
        this.reputationWarmupDays = cfg.getSocialReputationWarmupDays();
        this.reputationScaleKappa = cfg.getSocialReputationScaleKappa();
    }

    /**
     * Assigns a heterogeneous personal lookback window around the role baseline
     * to prevent all agents of the same type from locking into identical lag windows.
     */
    public void assignPersonalLookback(int baseLookback, ec.util.MersenneTwisterFast rand) {
        int base = Math.max(2, baseLookback);
        if (rand == null) {
            this.personalLookbackDays = base;
            return;
        }
        int minLb = Math.max(2, (int) Math.round(base * 0.4));
        int maxLb = Math.max(minLb + 1, (int) Math.round(base * 2.2));
        this.personalLookbackDays = minLb + rand.nextInt(maxLb - minLb + 1);
    }

    protected int resolveLookbackDays(int defaultLookback) {
        return (personalLookbackDays > 0) ? personalLookbackDays : defaultLookback;
    }

    /**
     * 收盘后更新每日超额收益与动态信誉 (在 T 日结束时执行，T+1 生效，杜绝前瞻偏差)
     *
     * @param marketReturn 当日市场基准收益率 r_{m,t}
     */
    public void updateDailyReputation(double marketReturn) {
        if (!isActive) return;

        double currentNav = calculateCurrentNav();

        if (lastDayNav <= 0) {
            lastDayNav = currentNav;
            activeDaysCount = 1;
            reputationScore = 0.0;
            return;
        }

        // 1. 机构 NAV 收益率: r_{k,t} = (NAV_t - NAV_{t-1}) / NAV_{t-1}
        double agentReturn = (currentNav - lastDayNav) / lastDayNav;
        lastDayNav = currentNav;
        activeDaysCount++;

        // 2. 相对超额收益率: alpha_{k,t} = r_{k,t} - r_{m,t}
        double alpha = agentReturn - marketReturn;

        // 3. EMA 估计近期的超额收益均值与方差
        double lambdaM = this.alphaEmaLambda;
        double lambdaV = this.varianceEmaLambda;

        if (activeDaysCount <= 2) {
            meanAlpha = alpha;
            varianceAlpha = 0.0001;
        } else {
            double prevMean = meanAlpha;
            meanAlpha = lambdaM * meanAlpha + (1.0 - lambdaM) * alpha;
            varianceAlpha = lambdaV * varianceAlpha + (1.0 - lambdaV) * (alpha - prevMean) * (alpha - prevMean);
        }

        // 4. 计算样本置信度 c_{k,t} in [0, 1] (避免新成立机构产生极端波动)
        double confidence = Math.min(1.0, (double) activeDaysCount / Math.max(1, this.reputationWarmupDays));

        // 5. 风险调整后的有界信誉得分: R_{k,t} = c_{k,t} * tanh(kappa * meanAlpha / (sqrt(varianceAlpha) + epsilon))
        double epsilon = 1e-4;
        double kappa = this.reputationScaleKappa;
        double stdDev = Math.sqrt(Math.max(0, varianceAlpha));
        double informationRatio = meanAlpha / (stdDev + epsilon);

        this.reputationScore = confidence * Math.tanh(kappa * informationRatio);
    }

    /**
     * 获取所有信念
     */
    public Map<Stock, Double> getBeliefs() {
        return beliefs;
    }

    @Override
    public void step(SimState state) {
        StockMarketSim model = (StockMarketSim) state;
        if (!shouldRunDailyEvaluation(model)) return;

        Stock stockToEvaluate = chooseStock(model);
        if (stockToEvaluate == null) {
            return;
        }
        makeDecision(model, stockToEvaluate);
    }

    /**
     * 银证转账：从场内 (Portfolio) 转出到场外 (Savings)
     */
    public void transferToSavings(double amount) {
        if (amount <= 0) return;
        if (this.portfolio.cash >= amount) {
            this.portfolio.cash -= amount;
            this.privateSavings += amount;
        }
    }

    /**
     * 银证转账：从场外 (Savings) 转入到场内 (Portfolio)
     */
    public void transferFromSavings(double amount) {
        if (amount <= 0) return;
        if (this.privateSavings >= amount) {
            this.privateSavings -= amount;
            this.portfolio.cash += amount;
        }
    }

    /**
     * 检查是否需要进行资金撤出 (止盈/保本)
     */
    public double checkWithdrawal() {
        return 0;
    }

    /**
     * 检查是否破产/绝望离场
     */
    public boolean isBankrupt() {
        return false;
    }

    /**
     * 判断当前日内 step 是否应该执行每日一次的评估与下单
     * 每天在有效交易时段内随机抽取一个执行 step，避免单日重复 22 次全市场扫描
     */
    protected boolean shouldRunDailyEvaluation(StockMarketSim model) {
        if (!isActive || !model.market.isTradingHours()) return false;

        int currentDay = model.market.getCurrentDay();
        if (currentDay == lastEvaluatedDay) return false;

        int stepsPerDay = model.market.STEPS_PER_DAY;
        int morningCount = Math.max(0, model.market.LUNCH_BREAK_START);
        int afternoonCount = Math.max(0, stepsPerDay - model.market.LUNCH_BREAK_END);
        int totalActiveSteps = morningCount + afternoonCount;
        if (totalActiveSteps <= 0) return false;

        if (scheduledDay != currentDay) {
            scheduledDay = currentDay;
            int schedulableActiveSteps = (totalActiveSteps > 1) ? (totalActiveSteps - 1) : totalActiveSteps;
            int idx = model.random.nextInt(schedulableActiveSteps);
            scheduledStepInDay = (idx < morningCount) ? idx : (model.market.LUNCH_BREAK_END + (idx - morningCount));
        }

        int stepInDay = (int) (model.schedule.getSteps() % stepsPerDay);
        if (stepInDay >= scheduledStepInDay) {
            lastEvaluatedDay = currentDay;
            return true;
        }
        return false;
    }

    /**
     * 检查单只股票是否已过冷却期
     */
    public boolean canTradeStock(Stock stock, int currentDay) {
        Integer nextDay = nextTradeDayByStock.get(stock);
        return nextDay == null || currentDay >= nextDay;
    }

    /**
     * 记录某只股票已提交订单，更新该股独立的冷却截止交易日
     */
    public void recordStockTrade(Stock stock, int currentDay, StockMarketSim model) {
        int span = Math.max(0, tradeIntervalMaxDays - tradeIntervalMinDays);
        int daysToWait = tradeIntervalMinDays + (span > 0 ? model.random.nextInt(span + 1) : 0);
        nextTradeDayByStock.put(stock, currentDay + daysToWait);
    }

    /**
     * 按每日扫描比例随机抽取候选股票（使用确定性随机数洗牌），并保留全部已持仓股票以便卖出评估
     */
    protected List<Stock> selectCandidateStocks(StockMarketSim model) {
        Bag allBag = model.stocks;
        List<Stock> shuffled = new ArrayList<>(allBag.size());
        for (int i = 0; i < allBag.size(); i++) {
            Stock s = (Stock) allBag.get(i);
            if (s.currentPrice > 0) {
                shuffled.add(s);
            }
        }
        for (int i = shuffled.size() - 1; i > 0; i--) {
            int j = model.random.nextInt(i + 1);
            Stock tmp = shuffled.get(i);
            shuffled.set(i, shuffled.get(j));
            shuffled.set(j, tmp);
        }

        int scanCount = Math.max(1, (int) Math.round(shuffled.size() * dailyScanRatio));
        scanCount = Math.min(scanCount, shuffled.size());

        Set<Stock> selected = new LinkedHashSet<>(shuffled.subList(0, scanCount));
        if (shouldIncludeAllHeldInScan()) {
            for (Stock held : portfolio.getPositions().keySet()) {
                if (held.currentPrice > 0) {
                    selected.add(held);
                }
            }
        }
        return new ArrayList<>(selected);
    }

    protected boolean shouldIncludeAllHeldInScan() {
        return true;
    }

    /**
     * 计算单只股票在不突破资金集中度上限前提下还能追加投资的最大金额
     */
    protected double getMaxAdditionalInvestment(Stock stock) {
        double totalAssets = portfolio.getTotalAssets();
        if (totalAssets <= 0) return 0.0;
        double currentStockValue = portfolio.getStockQuantity(stock) * stock.currentPrice;
        double maxAllowedValue = totalAssets * maxSingleStockConcentration;
        return Math.max(0.0, maxAllowedValue - currentStockValue);
    }

    /**
     * 生成方差接近 1 的重尾混合高斯随机扰动 (95% 常态平稳核心 + 5% 极端私有信号)
     */
    protected double sampleHeavyTailNoise(StockMarketSim model) {
        double scale = (model.random.nextDouble() < 0.05) ? 3.2 : 0.55;
        double sample = model.random.nextGaussian() * scale;
        return Math.max(-6.0, Math.min(6.0, sample));
    }

    /**
     * 统一的三因子估值再平衡逻辑：包含随机扫描子集、单股冷却判断、单股集中度控制与未受理买单资金释放
     */
    protected void executeBeliefRebalance(
            StockMarketSim model,
            double wFundBase,
            double wSocialBase,
            double wTrendBase,
            double noiseStdDev,
            int lookbackDays,
            double sellScoreThreshold,
            double buyScoreThreshold,
            double investFraction,
            double sellFraction,
            int maxBuyCount,
            double orderPriceBuffer) {

        List<Stock> candidateStocks = selectCandidateStocks(model);
        if (candidateStocks.isEmpty()) return;

        int currentDay = model.market.getCurrentDay();
        ValuationService valuation = model.valuation;
        SocialNetwork socialNet = model.socialNetwork;

        List<SocialNetwork.NeighborEntry> entries = (socialNet != null) ? socialNet.getNeighborEntries(this) : Collections.emptyList();
        List<BaseTrader> neighbors = (socialNet != null) ? socialNet.getNeighbors(this) : Collections.emptyList();
        double[] similarities = (socialNet != null) ? socialNet.getSimilarities(this) : new double[0];

        List<StockScoreEntry> scoredStocks = new ArrayList<>(candidateStocks.size());
        Map<Stock, Double> scoreByStock = new LinkedHashMap<>(candidateStocks.size());
        double traderDailyMood = sampleHeavyTailNoise(model);

        for (Stock stock : candidateStocks) {
            double noise = 0.5 * traderDailyMood + 0.5 * sampleHeavyTailNoise(model);
            ValuationService.BeliefResult result = valuation.calculateBelief(
                    this, stock, model.market,
                    neighbors, similarities,
                    wFundBase, wSocialBase, wTrendBase,
                    noiseStdDev, lookbackDays, noise);

            setBelief(stock, result.belief);
            setLastInfluenceJson(buildInfluenceJson(stock, entries));

            double score = result.belief / stock.currentPrice;
            scoredStocks.add(new StockScoreEntry(stock, score));
            scoreByStock.put(stock, score);
        }

        scoredStocks.sort(Comparator.comparingDouble((StockScoreEntry o) -> o.score).reversed());

        // 下跌非对称流动性收缩与恐慌抛售响应（仅在急跌冲击后激活，避免普通回撤拉宽常态分布尾部）
        double recentMarketReturn1d = model.market.getRecentReturn(1);
        double recentMarketReturn2d = model.market.getRecentReturn(2);
        boolean isMarketDownStress = (recentMarketReturn1d < -0.022) || (recentMarketReturn2d < -0.038);
        boolean isInstitutional = (this instanceof InstitutionalTrader);

        double effectiveSellThreshold = sellScoreThreshold;
        double effectiveBuyThreshold = buyScoreThreshold;
        double effectiveInvestFraction = investFraction;
        double effectiveSellFraction = sellFraction;
        double effectiveSellBufferFloor = orderPriceBuffer;
        double buyPriceSpreadDiscount = 0.0;

        if (isMarketDownStress) {
            if (!isInstitutional) {
                effectiveSellThreshold = Math.max(sellScoreThreshold, 0.980);
                effectiveSellFraction = Math.min(1.0, sellFraction * 1.50);
                effectiveBuyThreshold = buyScoreThreshold + 0.030;
                effectiveInvestFraction = investFraction * 0.60;
                effectiveSellBufferFloor = Math.max(orderPriceBuffer, 0.020);
            } else {
                effectiveBuyThreshold = buyScoreThreshold + 0.060;
                effectiveInvestFraction = investFraction * 0.25;
                buyPriceSpreadDiscount = 0.020;
            }
        }

        // 卖出逻辑：受单股冷却期限制，仅在提交卖单成功后重置该股冷却
        Set<Stock> heldStocks = new LinkedHashSet<>(portfolio.getPositions().keySet());
        for (Stock heldStock : heldStocks) {
            if (!canTradeStock(heldStock, currentDay)) continue;

            double availableQty = portfolio.getAvailableQuantity(heldStock);
            if (availableQty <= 0) continue;

            Double myScore = scoreByStock.get(heldStock);
            if (myScore == null) continue;

            if (myScore < effectiveSellThreshold) {
                double qtyToSell = (effectiveSellFraction >= 0.999)
                        ? availableQty
                        : Math.min(availableQty, Math.max(100.0, Math.floor((availableQty * effectiveSellFraction) / 100.0) * 100.0));
                if (qtyToSell <= 0) continue;
                double sellBuffer = Math.min(0.08, Math.max(effectiveSellBufferFloor, Math.abs(1.0 - myScore) * 0.5));
                double sellPrice = heldStock.currentPrice * (1.0 - sellBuffer);
                model.market.submitSellOrder(this, heldStock, qtyToSell, sellPrice);
            }
        }

        // 买入逻辑：受单股冷却期与单股集中度上限限制，仅在提交买单成功后重置该股冷却
        int buyCount = 0;
        for (StockScoreEntry candidate : scoredStocks) {
            if (buyCount >= maxBuyCount) break;
            if (candidate.score < effectiveBuyThreshold) break;

            Stock targetStock = candidate.stock;
            if (!canTradeStock(targetStock, currentDay)) continue;

            boolean alreadyHeld = portfolio.getPositions().containsKey(targetStock);
            if (!alreadyHeld && !canBuyNewStock()) continue;

            double maxAdditional = getMaxAdditionalInvestment(targetStock);
            double investAmount = Math.min(portfolio.cash * effectiveInvestFraction, maxAdditional);
            if (investAmount < targetStock.currentPrice * 100) continue;

            double qtyToBuy = Math.floor(investAmount / targetStock.currentPrice / 100) * 100;
            if (qtyToBuy <= 0) continue;

            double buyBuffer = Math.min(0.08, Math.max(orderPriceBuffer, Math.abs(candidate.score - 1.0) * 0.5));
            double limitPrice = targetStock.currentPrice * (1.0 + buyBuffer - buyPriceSpreadDiscount);
            double reservedAmount = qtyToBuy * limitPrice;
            if (portfolio.reserveCash(reservedAmount)) {
                if (model.market.submitBuyOrder(this, targetStock, qtyToBuy, limitPrice)) {
                    buyCount++;
                } else {
                    portfolio.releaseReservedCash(reservedAmount);
                }
            }
        }
    }

    private static class StockScoreEntry {
        final Stock stock;
        final double score;

        StockScoreEntry(Stock stock, double score) {
            this.stock = stock;
            this.score = score;
        }
    }

    protected abstract Stock chooseStock(StockMarketSim model);
    protected abstract void makeDecision(StockMarketSim model, Stock stock);

    public void mutateTraits(SimState state) {
        if (!isActive) return;
        if (state.random.nextDouble() < mutationRate) {
            this.riskTolerance += state.random.nextGaussian() * mutationStdDev;
            if (this.riskTolerance > 1.0) this.riskTolerance = 1.0;
            if (this.riskTolerance < 0.0) this.riskTolerance = 0.0;
        }
        if (state.random.nextDouble() < mutationRate) {
            this.maxStocks += state.random.nextBoolean() ? 1 : -1;
            if (this.maxStocks > this.maxStocksLimit) this.maxStocks = this.maxStocksLimit;
            if (this.maxStocks < this.minStocksLimit) this.maxStocks = this.minStocksLimit;
        }
    }

    protected boolean canBuyNewStock() {
        return portfolio.getPositions().size() < this.maxStocks;
    }

    @Override
    public int hashCode() {
        return Integer.hashCode(traderId);
    }
}