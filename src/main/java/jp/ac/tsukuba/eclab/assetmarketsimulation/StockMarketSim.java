package jp.ac.tsukuba.eclab.assetmarketsimulation;

import jp.ac.tsukuba.eclab.assetmarketsimulation.control.SimulationConfig;
import jp.ac.tsukuba.eclab.assetmarketsimulation.data.SimulationDataLogger;
import jp.ac.tsukuba.eclab.assetmarketsimulation.market.Market;
import jp.ac.tsukuba.eclab.assetmarketsimulation.market.Sector;
import jp.ac.tsukuba.eclab.assetmarketsimulation.market.Stock;
import jp.ac.tsukuba.eclab.assetmarketsimulation.scenario.MarketScenario;
import jp.ac.tsukuba.eclab.assetmarketsimulation.scenario.SimulationEvent;
import jp.ac.tsukuba.eclab.assetmarketsimulation.trade.model.LeverageService;
import jp.ac.tsukuba.eclab.assetmarketsimulation.trade.model.SocialNetwork;
import jp.ac.tsukuba.eclab.assetmarketsimulation.trade.model.ValuationService;
import jp.ac.tsukuba.eclab.assetmarketsimulation.trade.trader.BaseTrader;
import jp.ac.tsukuba.eclab.assetmarketsimulation.trade.trader.InstitutionalTrader;
import jp.ac.tsukuba.eclab.assetmarketsimulation.trade.trader.NoiseTrader;
import jp.ac.tsukuba.eclab.assetmarketsimulation.trade.trader.RetailTrader;
import sim.engine.SimState;
import sim.engine.Steppable;
import sim.util.Bag;

/**
 * Core ABM simulation.
 *
 * Integrates:
 * - Market order book with PolicySlot (Price Limits, Circuit Breakers, T+N Settlement)
 * - ValuationService (3-component belief model: V_fund, V_social, V_trend)
 * - SocialNetwork (cosine similarity, Top-K neighbors, belief contagion)
 * - LeverageService (margin trading, forced liquidation, short squeeze)
 */
public class StockMarketSim extends SimState {

    public int numStocks = Config.MARKET_NUM_STOCKS;
    public int simulationDays = Config.MARKET_SIMULATION_DAYS;

    // Core components
    public Market market;
    public Bag stocks;
    public Bag traders;

    // Services
    public ValuationService valuation;
    public SocialNetwork socialNetwork;
    public LeverageService leverageService;

    // Data logger
    public SimulationDataLogger dbLogger;

    // Economy
    public double socialWealthPool;

    // Configuration
    private String simulationName;
    private int stepsPerDay = Config.MARKET_STEPS_PER_DAY;
    private int socialTopK = Config.SOCIAL_TOP_K_NEIGHBORS;
    private MarketScenario scenario;
    private final java.util.List<SimulationEvent> scenarioEvents = new java.util.ArrayList<>();
    private final java.util.List<SimulationEvent> manualEvents = new java.util.ArrayList<>();

    // Lifecycle config
    private int targetPopulation = Config.ECONOMY_TARGET_POPULATION;
    private double fomoSensitivity = Config.ECONOMY_FOMO_SENSITIVITY;
    private double baseEntryProb = Config.ECONOMY_BASE_ENTRY_PROB;

    private SimulationConfig simulationConfig;

    public StockMarketSim(long seed) {
        super(seed);
    }

    public void setSimulationName(String name) { this.simulationName = name; }
    public void setStepsPerDay(int steps) { this.stepsPerDay = steps; }
    public void setSocialTopK(int topK) { this.socialTopK = topK; }
    public void setScenario(MarketScenario scenario) { this.scenario = scenario; }
    public MarketScenario getScenario() { return this.scenario; }
    public void setSimulationConfig(SimulationConfig config) { this.simulationConfig = config; }
    public SimulationConfig getSimulationConfig() { return this.simulationConfig; }

    public synchronized void registerScenarioEvent(SimulationEvent event) {
        if (event != null) {
            this.scenarioEvents.add(event);
        }
    }

    public synchronized java.util.List<SimulationEvent> getScenarioEvents() {
        return new java.util.ArrayList<>(this.scenarioEvents);
    }

    public synchronized void registerManualEvent(SimulationEvent event) {
        if (event != null && !this.manualEvents.contains(event)) {
            this.manualEvents.add(event);
        }
    }

    public synchronized java.util.List<SimulationEvent> getManualEvents() {
        return new java.util.ArrayList<>(this.manualEvents);
    }

    @Override
    public void start() {
        super.start();
        this.scenarioEvents.clear();

        // 1. Create market
        market = new Market(this.stepsPerDay);

        // 2. Create stocks
        stocks = new Bag();
        for (int i = 0; i < numStocks; i++) {
            stocks.add(new Stock(i, this.random));
        }

        // 3. Create services
        valuation = (simulationConfig != null) ? new ValuationService(simulationConfig) : new ValuationService();
        socialNetwork = (simulationConfig != null) ? new SocialNetwork(simulationConfig) : new SocialNetwork(socialTopK, Config.SOCIAL_NETWORK_REBUILD_INTERVAL);
        socialNetwork.setNetworkSeed(this.seed());
        leverageService = (simulationConfig != null) ? new LeverageService(simulationConfig) : new LeverageService();

        // 4. Create agents
        this.targetPopulation = (simulationConfig != null) ? simulationConfig.getTotalAgents() : Config.ECONOMY_TARGET_POPULATION;
        traders = new Bag();
        createAgents();

        // 5. Initialize market
        market.setup(this);

        // 5.1 Initialize trader NAV baseline and hierarchical social network
        for (int i = 0; i < traders.size(); i++) {
            if (traders.get(i) instanceof BaseTrader bt) {
                bt.setLastDayNav(bt.calculateCurrentNav());
            }
        }
        socialNetwork.rebuild(traders, 0);

        // 6. Social wealth pool
        double totalCapital = (simulationConfig != null) ? simulationConfig.getTotalCapitalPool() : Config.ECONOMY_TOTAL_CAPITAL_POOL;
        double poolRatio = (simulationConfig != null) ? simulationConfig.getSocialPoolRatio() : Config.ECONOMY_SOCIAL_POOL_RATIO;
        socialWealthPool = totalCapital * poolRatio;

        // 7. Initialize logger
        dbLogger = new SimulationDataLogger(this.seed(), simulationName);
        if (simulationConfig != null) {
            dbLogger.setLogTrades(simulationConfig.isLogTrades());
            dbLogger.setLogHoldingsDelta(simulationConfig.isLogHoldingsDelta());
            dbLogger.setLogAgentDaily(simulationConfig.isLogAgentDaily());
            dbLogger.setHoldingsSnapshotInterval(simulationConfig.getHoldingsSnapshotInterval());
        }
        dbLogger.setup(this);

        // 8. Schedule core components
        schedule.scheduleRepeating(0, -1, new ScheduledEventDispatcher());
        schedule.scheduleRepeating(market, 0, 1.0);     // Market runs every step
        schedule.scheduleRepeating(dbLogger, 998, stepsPerDay);  // Logger runs end of each day

        // Schedule all agents
        for (int i = 0; i < traders.size(); i++) {
            Object obj = traders.get(i);
            if (obj instanceof BaseTrader bt) {
                schedule.scheduleRepeating(bt, 1, 1.0);
            }
        }

        // 9. Daily lifecycle manager (end of day)
        schedule.scheduleRepeating(0, 997, new AgentLifecycleManager());

        // 10. Social network rebuild (every N days)
        schedule.scheduleRepeating(0, 996, new SocialNetworkRebuildStep());

        // 11. Leverage daily tasks (interest & margin check)
        schedule.scheduleRepeating(0, 995, new LeverageDailyStep());

        // 12. Daily reputation and dynamic social weight update (end of day close)
        schedule.scheduleRepeating(0, 994, new DailyReputationStep());

        // 13. Apply scenario
        if (scenario != null) {
            scenario.apply(this);
        }

        if (dbLogger != null) {
            dbLogger.syncScheduledEvents();
        }

        System.out.println("=== Simulation Started ===");
        System.out.println("Stocks: " + numStocks);
        System.out.println("Agents: " + traders.size());
        System.out.println("Days: " + simulationDays);
        System.out.println("Steps/Day: " + stepsPerDay);
        System.out.println("Policy: " + market.policySlot);
        System.out.println("==========================");
    }

    private void createAgents() {
        int totalAgents = (simulationConfig != null) ? simulationConfig.getTotalAgents() : Config.ECONOMY_TOTAL_AGENTS;
        double totalCapitalPool = (simulationConfig != null) ? simulationConfig.getTotalCapitalPool() : Config.ECONOMY_TOTAL_CAPITAL_POOL;

        // Population splits
        double instPopRatio = (simulationConfig != null) ? simulationConfig.getInstitutionalRatio() : Config.AGENT_INSTITUTIONAL_POPULATION_RATIO;
        double instCapRatio = (simulationConfig != null) ? simulationConfig.getInstitutionalCapitalRatio() : Config.AGENT_INSTITUTIONAL_CAPITAL_RATIO;
        double retSubRatio = (simulationConfig != null) ? simulationConfig.getRetailSubRatio() : Config.AGENT_RETAIL_SUB_RATIO;
        double retCapSubRatio = (simulationConfig != null) ? simulationConfig.getRetailCapitalSubRatio() : Config.AGENT_RETAIL_CAPITAL_SUB_RATIO;

        double instInvestRatio = (simulationConfig != null) ? simulationConfig.getInstInvestRatio() : Config.AGENT_INSTITUTIONAL_INVEST_RATIO;
        double retailInvestRatio = (simulationConfig != null) ? simulationConfig.getRetailInvestRatio() : Config.AGENT_RETAIL_INVEST_RATIO;
        double noiseInvestRatio = (simulationConfig != null) ? simulationConfig.getNoiseInvestRatio() : Config.AGENT_NOISE_INVEST_RATIO;

        int numInstitutional = (int) (totalAgents * instPopRatio);
        int numRetailNoise = Math.max(1, totalAgents - numInstitutional);
        int numRetail = (int) (numRetailNoise * retSubRatio);
        int numNoise = Math.max(0, numRetailNoise - numRetail);

        // Capital splits (Institutional / Retail / Noise)
        double institutionalCapitalPool = totalCapitalPool * instCapRatio;
        double retailNoiseCapitalPool = totalCapitalPool - institutionalCapitalPool;
        double retailCapitalPool = retailNoiseCapitalPool * retCapSubRatio;
        double noiseCapitalPool = retailNoiseCapitalPool - retailCapitalPool;

        double avgInstitutionalCash = numInstitutional > 0 ? institutionalCapitalPool / numInstitutional : 0;
        double avgRetailCash = numRetail > 0 ? retailCapitalPool / numRetail : (numRetailNoise > 0 ? retailNoiseCapitalPool / numRetailNoise : 0);
        double avgNoiseCash = numNoise > 0 ? noiseCapitalPool / numNoise : avgRetailCash;

        int traderId = 0;

        // Institutional traders
        for (int i = 0; i < numInstitutional; i++) {
            double totalWealth = Config.nextGaussian(random, avgInstitutionalCash,
                    avgInstitutionalCash * Config.AGENT_INSTITUTIONAL_CASH_STDDEV_RATIO,
                    avgInstitutionalCash * 0.1, avgInstitutionalCash * 3.0);
            double activeCash = totalWealth * instInvestRatio;
            double riskTol = 0.2 + random.nextDouble() * 0.4;
            int maxStocks = Config.AGENT_INSTITUTIONAL_MAX_STOCKS_MIN +
                    random.nextInt(Config.AGENT_INSTITUTIONAL_MAX_STOCKS_MAX - Config.AGENT_INSTITUTIONAL_MAX_STOCKS_MIN + 1);
            InstitutionalTrader t = new InstitutionalTrader(traderId++, activeCash, riskTol, maxStocks, simulationConfig);
            t.trendExtrapolation = Config.nextGaussian(random, Config.VALUATION_TREND_EXTRAPOLATION_INST, 0.08, 0.10, 0.45);
            t.assignPersonalLookback(t.getBaseLookbackDays(), random);
            t.privateSavings = Math.max(0.0, totalWealth - activeCash);
            traders.add(t);
        }

        // Retail traders
        for (int i = 0; i < numRetail; i++) {
            double totalWealth = Config.nextGaussian(random, avgRetailCash,
                    avgRetailCash * Config.AGENT_RETAIL_NOISE_CASH_STDDEV_RATIO,
                    avgRetailCash * 0.05, avgRetailCash * 5.0);
            double activeCash = totalWealth * retailInvestRatio;
            double riskTol = 0.3 + random.nextDouble() * 0.5;
            int maxStocks = Config.AGENT_RETAIL_MAX_STOCKS_MIN +
                    random.nextInt(Config.AGENT_RETAIL_MAX_STOCKS_MAX - Config.AGENT_RETAIL_MAX_STOCKS_MIN + 1);
            RetailTrader t = new RetailTrader(traderId++, activeCash, riskTol, maxStocks, simulationConfig);
            t.trendExtrapolation = Config.nextGaussian(random, Config.VALUATION_TREND_EXTRAPOLATION_RETAIL, 0.15, 0.15, 0.80);
            t.assignPersonalLookback(t.getBaseLookbackDays(), random);
            t.privateSavings = Math.max(0.0, totalWealth - activeCash);
            traders.add(t);
        }

        // Noise traders
        for (int i = 0; i < numNoise; i++) {
            double totalWealth = Config.nextGaussian(random, avgNoiseCash,
                    avgNoiseCash * Config.AGENT_RETAIL_NOISE_CASH_STDDEV_RATIO,
                    avgNoiseCash * 0.05, avgNoiseCash * 5.0);
            double activeCash = totalWealth * noiseInvestRatio;
            double riskTol = 0.5 + random.nextDouble() * 0.5;
            int maxStocks = Config.AGENT_NOISE_MAX_STOCKS_MIN +
                    random.nextInt(Config.AGENT_NOISE_MAX_STOCKS_MAX - Config.AGENT_NOISE_MAX_STOCKS_MIN + 1);
            NoiseTrader t = new NoiseTrader(traderId++, activeCash, riskTol, maxStocks, simulationConfig);
            t.trendExtrapolation = Config.nextGaussian(random, Config.VALUATION_TREND_EXTRAPOLATION_NOISE, 0.20, 0.20, 1.00);
            t.assignPersonalLookback(t.getBaseLookbackDays(), random);
            t.privateSavings = Math.max(0.0, totalWealth - activeCash);
            traders.add(t);
        }

        // Initial stock allocation: convert ~40-55% of active cash into initial diversified holdings
        // so Day 1 cash vs stock market value starts near equilibrium rather than extreme excess cash.
        for (int i = 0; i < traders.size(); i++) {
            if (!(traders.get(i) instanceof BaseTrader t)) continue;
            if (!t.isActive()) continue;

            int numToAllocate = Math.max(1, Math.min(stocks.size(), 2 + random.nextInt(Math.max(1, Math.min(4, t.maxStocks)))));
            double targetEquityRatio = 0.35 + random.nextDouble() * 0.20;
            double cashBudgetPerStock = (t.portfolio.cash * targetEquityRatio) / numToAllocate;
            for (int j = 0; j < numToAllocate; j++) {
                int stockIndex = random.nextInt(stocks.size());
                Stock stock = (Stock) stocks.get(stockIndex);
                if (stock.currentPrice <= 0) continue;
                double qty = Math.floor(cashBudgetPerStock / stock.currentPrice / 100.0) * 100.0;
                if (qty >= 100.0) {
                    t.portfolio.initializePosition(stock, qty, stock.currentPrice);
                }
            }
        }
    }

    // =====================================================
    // Scheduled Step Components
    // =====================================================

    /**
     * Agent lifecycle management: bankruptcy, withdrawal, and FOMO entry
     */
    private class AgentLifecycleManager implements Steppable {
        @Override
        public void step(SimState state) {
            long currentStep = schedule.getSteps();
            if (currentStep % stepsPerDay != stepsPerDay - 1) return;

            int day = market.getCurrentDay();

            // 1. Withdrawal (savings) and bankruptcy
            for (int i = 0; i < traders.size(); i++) {
                Object obj = traders.get(i);
                if (!(obj instanceof BaseTrader t)) continue;
                if (!t.isActive()) continue;

                // Check bankruptcy
                if (t.isBankrupt()) {
                    double leftoverCash = t.portfolio.cash + t.portfolio.reservedCash;
                    double leftoverStockValue = t.portfolio.getTotalStockValue();
                    double returnedTotal = leftoverCash + leftoverStockValue + t.privateSavings;
                    double preBorrowed = t.portfolio.borrowedCash;
                    double preAssets = t.portfolio.getTotalAssets();
                    double preEquity = preAssets - preBorrowed;
                    double preMr = preBorrowed > 0 ? preAssets / preBorrowed : 0.0;

                    if (dbLogger != null) {
                        dbLogger.logAgentEvent(
                                day,
                                t,
                                "BANKRUPTCY",
                                preAssets,
                                0.0,
                                preAssets,
                                preEquity,
                                preMr,
                                String.format(java.util.Locale.US, "Bankruptcy exit (Net equity %.2f; debt cleared %.2f; savings+assets %.2f)",
                                        preEquity, preBorrowed, returnedTotal)
                        );
                    }

                    // Return borrowed money
                    if (t.portfolio.borrowedCash > 0) {
                        returnedTotal -= t.portfolio.borrowedCash;
                        t.portfolio.borrowedCash = 0;
                    }

                    socialWealthPool += Math.max(0, returnedTotal);
                    market.cancelTraderOrders(t);
                    t.portfolio.clear();
                    t.privateSavings = 0;
                    t.setActive(false);
                    continue;
                }

                // Check withdrawal
                double withdrawal = t.checkWithdrawal();
                if (withdrawal > 0) {
                    t.transferToSavings(withdrawal);
                    socialWealthPool += withdrawal;
                }
            }

            // 2. Bullish savings inflow & FOMO entry (5-day cumulative return > 2%)
            if (day > Config.ECONOMY_FOMO_LOOKBACK_DAYS) {
                double recentReturn = market.getRecentReturn(Config.ECONOMY_FOMO_LOOKBACK_DAYS);
                if (recentReturn > Config.ECONOMY_FOMO_RETURN_THRESHOLD) {
                    // Existing traders transfer a small fraction of privateSavings into active portfolio cash
                    for (int i = 0; i < traders.size(); i++) {
                        if (traders.get(i) instanceof BaseTrader bt && bt.isActive() && bt.privateSavings > 1000) {
                            if (random.nextDouble() < 0.05) {
                                bt.transferFromSavings(bt.privateSavings * 0.10);
                            }
                        }
                    }

                    double fomoBoost = recentReturn * fomoSensitivity;
                    double entryProbability = baseEntryProb * (1.0 + fomoBoost);

                    double retailInvestRatio = (simulationConfig != null) ? simulationConfig.getRetailInvestRatio() : Config.AGENT_RETAIL_INVEST_RATIO;
                    double noiseInvestRatio = (simulationConfig != null) ? simulationConfig.getNoiseInvestRatio() : Config.AGENT_NOISE_INVEST_RATIO;
                    int maxEntriesPerDay = Math.max(1, targetPopulation / 100);

                    double totalPoolRef = (simulationConfig != null) ? simulationConfig.getTotalCapitalPool() : Config.ECONOMY_TOTAL_CAPITAL_POOL;
                    double avgAgentWealth = totalPoolRef / Math.max(1, targetPopulation);

                    // Uncapped prosperity-driven entry: spawn probabilistically whenever market is bullish and socialWealthPool has funds
                    for (int trial = 0; trial < maxEntriesPerDay; trial++) {
                        if (random.nextDouble() >= entryProbability) continue;

                        double entryCapital = Math.min(socialWealthPool * 0.002, avgAgentWealth * (0.5 + random.nextDouble() * 1.2));
                        if (entryCapital <= 1000) break;

                        socialWealthPool -= entryCapital;
                        int newId = traders.size();
                        double riskTol = random.nextDouble() * 0.6 + 0.3;

                        boolean isRetail = random.nextDouble() < ((simulationConfig != null) ? simulationConfig.getRetailSubRatio() : Config.AGENT_RETAIL_SUB_RATIO);
                        BaseTrader newTrader;
                        if (isRetail) {
                            int maxStocks = Config.AGENT_RETAIL_MAX_STOCKS_MIN +
                                    random.nextInt(Config.AGENT_RETAIL_MAX_STOCKS_MAX - Config.AGENT_RETAIL_MAX_STOCKS_MIN + 1);
                            double activeCash = entryCapital * retailInvestRatio;
                            RetailTrader rt = new RetailTrader(newId, activeCash, riskTol, maxStocks, simulationConfig);
                            rt.trendExtrapolation = Config.nextGaussian(random, Config.VALUATION_TREND_EXTRAPOLATION_RETAIL, 0.15, 0.15, 0.80);
                            rt.assignPersonalLookback(rt.getBaseLookbackDays(), random);
                            rt.privateSavings = Math.max(0.0, entryCapital - activeCash);
                            newTrader = rt;
                        } else {
                            int maxStocks = Config.AGENT_NOISE_MAX_STOCKS_MIN +
                                    random.nextInt(Config.AGENT_NOISE_MAX_STOCKS_MAX - Config.AGENT_NOISE_MAX_STOCKS_MIN + 1);
                            double activeCash = entryCapital * noiseInvestRatio;
                            NoiseTrader nt = new NoiseTrader(newId, activeCash, riskTol, maxStocks, simulationConfig);
                            nt.trendExtrapolation = Config.nextGaussian(random, Config.VALUATION_TREND_EXTRAPOLATION_NOISE, 0.20, 0.20, 1.00);
                            nt.assignPersonalLookback(nt.getBaseLookbackDays(), random);
                            nt.privateSavings = Math.max(0.0, entryCapital - activeCash);
                            newTrader = nt;
                        }

                        traders.add(newTrader);
                        schedule.scheduleRepeating(newTrader, 1, 1.0);

                        if (dbLogger != null) {
                            dbLogger.logNewAgent(newTrader);
                        }
                    }
                }
            }
        }
    }

    /**
     * Social network rebuild step
     */
    private class SocialNetworkRebuildStep implements Steppable {
        @Override
        public void step(SimState state) {
            long currentStep = schedule.getSteps();
            if (currentStep % stepsPerDay != 0) return; // Only at start of day

            int day = market.getCurrentDay();
            if (socialNetwork != null) {
                socialNetwork.checkAndRebuild(day, traders);
            }
        }
    }

    /**
     * Daily leverage tasks: interest charging and margin call checks
     */
    private class LeverageDailyStep implements Steppable {
        @Override
        public void step(SimState state) {
            long currentStep = schedule.getSteps();
            if (currentStep % stepsPerDay != stepsPerDay - 2) return; // Near end of day

            if (leverageService != null) {
                // Charge daily interest
                leverageService.chargeDailyInterest(traders, market);

                // Check margin calls (may trigger forced liquidation → short squeeze)
                leverageService.checkMarginCalls(traders, market);
            }
        }
    }

    /**
     * Daily reputation update step (end of day close)
     * 计算当日市场基准回报率与各机构 NAV 超额收益率，更新动态信誉分数 (R_{k,t})，严格消除前瞻偏差
     */
    private class DailyReputationStep implements Steppable {
        @Override
        public void step(SimState state) {
            long currentStep = schedule.getSteps();
            if (currentStep % stepsPerDay != stepsPerDay - 1) return; // 收盘时刻

            // 获取当日市场基准回报率 r_{m,t}
            double marketReturn = market.getRecentReturn(1);

            // 更新所有活跃交易者的每日 NAV 与机构信誉
            for (int i = 0; i < traders.size(); i++) {
                Object obj = traders.get(i);
                if (obj instanceof BaseTrader bt && bt.isActive()) {
                    bt.updateDailyReputation(marketReturn);
                }
            }

            // 更新社交网络权重 (基于最新信誉，供次日 T+1 交易使用)
            if (socialNetwork != null) {
                socialNetwork.updateDynamicWeights(traders);
            }
        }
    }

    /**
     * 固定挂载的统一事件调度器：在不改动 MASON Schedule 堆结构的前提下按目标交易日触发剧本与手动事件，
     * 保证不同场景在首个事件发生前拥有完全一致的智能体调度顺序与状态轨迹。
     */
    private class ScheduledEventDispatcher implements Steppable {
        @Override
        public void step(SimState state) {
            long currentStep = schedule.getSteps();
            java.util.List<SimulationEvent> toExecute = null;
            synchronized (StockMarketSim.this) {
                for (SimulationEvent ev : scenarioEvents) {
                    if (!ev.isExecuted() && currentStep >= (long) ev.getTargetDay() * stepsPerDay) {
                        if (toExecute == null) toExecute = new java.util.ArrayList<>();
                        toExecute.add(ev);
                    }
                }
                for (SimulationEvent ev : manualEvents) {
                    if (!ev.isExecuted() && currentStep >= (long) ev.getTargetDay() * stepsPerDay) {
                        if (toExecute == null) toExecute = new java.util.ArrayList<>();
                        toExecute.add(ev);
                    }
                }
            }
            if (toExecute != null) {
                for (SimulationEvent ev : toExecute) {
                    ev.step(state);
                }
            }
        }
    }
}