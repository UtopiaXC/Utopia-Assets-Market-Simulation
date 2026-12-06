package jp.ac.tsukuba.eclab.assetmarketsimulation;

import com.fasterxml.jackson.databind.ObjectMapper;
import jp.ac.tsukuba.eclab.assetmarketsimulation.control.SimulationConfig;
import jp.ac.tsukuba.eclab.assetmarketsimulation.control.SimulationService;
import jp.ac.tsukuba.eclab.assetmarketsimulation.data.DynamicSqlSessionManager;
import jp.ac.tsukuba.eclab.assetmarketsimulation.dto.StylizedFactsDTO;
import jp.ac.tsukuba.eclab.assetmarketsimulation.entity.AgentAssetDailyEntity;
import jp.ac.tsukuba.eclab.assetmarketsimulation.entity.AgentEventEntity;
import jp.ac.tsukuba.eclab.assetmarketsimulation.entity.EventLogEntity;
import jp.ac.tsukuba.eclab.assetmarketsimulation.entity.SimulationMeta;
import jp.ac.tsukuba.eclab.assetmarketsimulation.mapper.AgentAssetDailyMapper;
import jp.ac.tsukuba.eclab.assetmarketsimulation.mapper.AgentEventMapper;
import jp.ac.tsukuba.eclab.assetmarketsimulation.mapper.EventLogMapper;
import jp.ac.tsukuba.eclab.assetmarketsimulation.mapper.SimulationMetaMapper;
import jp.ac.tsukuba.eclab.assetmarketsimulation.market.Stock;
import jp.ac.tsukuba.eclab.assetmarketsimulation.scenario.ChinaCircuitBreakerScenario;
import jp.ac.tsukuba.eclab.assetmarketsimulation.scenario.MarketShockEvent;
import jp.ac.tsukuba.eclab.assetmarketsimulation.scenario.PolicyEvent;
import jp.ac.tsukuba.eclab.assetmarketsimulation.scenario.ScenarioRegistry;
import jp.ac.tsukuba.eclab.assetmarketsimulation.service.StylizedFactsService;
import jp.ac.tsukuba.eclab.assetmarketsimulation.trade.trader.BaseTrader;
import jp.ac.tsukuba.eclab.assetmarketsimulation.trade.trader.InstitutionalTrader;
import org.apache.ibatis.session.SqlSession;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

public class SimulationCalibrationTest {

    private static void deleteDbFiles(String dbBaseName) {
        for (String suffix : new String[]{".db", ".db-wal", ".db-shm"}) {
            Path p = Paths.get("output", dbBaseName + suffix);
            try {
                Files.deleteIfExists(p);
            } catch (IOException ignored) {
            }
        }
    }

    @Test
    void testPerStockCooldownAllowsCrossStockRotation() {
        String dbName = "test_cooldown_unit_" + System.currentTimeMillis();
        SimulationConfig cfg = SimulationConfig.fromDefaults();
        cfg.setSimulationName(dbName);
        cfg.setNumStocks(10);
        cfg.setTotalAgents(50);
        cfg.setSimulationDays(10);
        cfg.setLogTrades(false);
        cfg.setLogAgentDaily(false);
        cfg.setLogHoldingsDelta(false);

        StockMarketSim sim = new StockMarketSim(12345L);
        sim.numStocks = cfg.getNumStocks();
        sim.simulationDays = cfg.getSimulationDays();
        sim.setStepsPerDay(cfg.getStepsPerDay());
        sim.setSimulationName(dbName);
        sim.setSimulationConfig(cfg);

        try {
            sim.start();
            InstitutionalTrader inst = null;
            for (int i = 0; i < sim.traders.size(); i++) {
                if (sim.traders.get(i) instanceof InstitutionalTrader t) {
                    inst = t;
                    break;
                }
            }
            assertNotNull(inst);
            Stock stockA = (Stock) sim.stocks.get(0);
            Stock stockB = (Stock) sim.stocks.get(1);

            assertTrue(inst.canTradeStock(stockA, 1));
            assertTrue(inst.canTradeStock(stockB, 1));

            inst.recordStockTrade(stockA, 1, sim);

            assertFalse(inst.canTradeStock(stockA, 1), "Stock A should enter cooldown on day 1");
            assertFalse(inst.canTradeStock(stockA, 5), "Stock A should still be in cooldown on day 5 (min=5)");
            assertTrue(inst.canTradeStock(stockB, 1), "Stock B should remain tradable on day 1");
            assertTrue(inst.canTradeStock(stockB, 2), "Stock B should remain tradable on day 2");
            assertTrue(inst.canTradeStock(stockA, 10), "Stock A should exit cooldown by day 10 (max=9)");
        } finally {
            if (sim.dbLogger != null) sim.dbLogger.close();
            sim.finish();
            deleteDbFiles(dbName);
        }
    }

    @Test
    void testBaseline600DaysCalibrationAndStylizedFacts() throws Exception {
        String dbName = "test_calibration_baseline_" + System.currentTimeMillis();
        SimulationConfig cfg = SimulationConfig.fromDefaults();
        cfg.setSimulationName(dbName);
        cfg.setLogTrades(true);
        cfg.setLogAgentDaily(false);
        cfg.setLogHoldingsDelta(false);

        StockMarketSim sim = new StockMarketSim(42L);
        sim.numStocks = cfg.getNumStocks();
        sim.simulationDays = cfg.getSimulationDays();
        sim.setStepsPerDay(cfg.getStepsPerDay());
        sim.setSocialTopK(cfg.getSocialTopK());
        sim.setSimulationName(dbName);
        sim.setSimulationConfig(cfg);

        try {
            sim.start();
            int totalSteps = cfg.getSimulationDays() * cfg.getStepsPerDay();
            while (sim.schedule.getSteps() < totalSteps) {
                assertTrue(sim.schedule.step(sim), "Simulation step failed prematurely");
            }
            if (sim.dbLogger != null) sim.dbLogger.close();
            sim.finish();

            String jdbcUrl = "jdbc:sqlite:output/" + dbName + ".db";
            int activeDays101To600 = 0;
            int totalDays101To600 = 0;
            double firstIndex = 0;
            double day100Index = 0;
            double lastIndex = 0;
            double minIndex = Double.MAX_VALUE;
            double maxIndex = 0;
            double totalMarketVol = 0;
            List<Double> indexCloses = new ArrayList<>();

            Map<String, Double> turnoverByType = new HashMap<>();

            try (Connection conn = DriverManager.getConnection(jdbcUrl)) {
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT day, close, volume FROM market_daily ORDER BY day");
                     ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        int day = rs.getInt("day");
                        double close = rs.getDouble("close");
                        double vol = rs.getDouble("volume");
                        if (close > 0) indexCloses.add(close);
                        if (day == 1) firstIndex = close;
                        if (day == 100) day100Index = close;
                        lastIndex = close;
                        minIndex = Math.min(minIndex, close);
                        maxIndex = Math.max(maxIndex, close);
                        totalMarketVol += vol;
                        if (day >= 101 && day <= 600) {
                            totalDays101To600++;
                            if (vol > 0) activeDays101To600++;
                        }
                    }
                }

                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT ab.agent_type AS buyer_type, as2.agent_type AS seller_type, " +
                        "SUM(t.price * t.quantity) AS amt " +
                        "FROM trade_record t " +
                        "JOIN agent ab ON t.buyer_id = ab.id " +
                        "JOIN agent as2 ON t.seller_id = as2.id " +
                        "GROUP BY ab.agent_type, as2.agent_type");
                     ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        String b = rs.getString("buyer_type");
                        String s = rs.getString("seller_type");
                        double amt = rs.getDouble("amt");
                        turnoverByType.merge(b, amt, Double::sum);
                        turnoverByType.merge(s, amt, Double::sum);
                    }
                }
            }

            double totalSideTurnover = turnoverByType.values().stream().mapToDouble(Double::doubleValue).sum();
            double instShare = turnoverByType.getOrDefault("INSTITUTIONAL", 0.0) / Math.max(1.0, totalSideTurnover);
            double retailShare = turnoverByType.getOrDefault("RETAIL", 0.0) / Math.max(1.0, totalSideTurnover);
            double noiseShare = turnoverByType.getOrDefault("NOISE", 0.0) / Math.max(1.0, totalSideTurnover);
            double retailTotalShare = retailShare + noiseShare;

            StylizedFactsService sfService = new StylizedFactsService();
            StylizedFactsDTO sfFull = sfService.analyzePrices(indexCloses, 0, "Market Composite Index", Collections.emptyList(), null);
            StylizedFactsDTO sfTrimmed = sfService.analyzePrices(indexCloses, 100, "Market Composite Index", Collections.emptyList(), null);

            System.out.printf(
                    "[CALIBRATION BASELINE] Days101-600 Active=%d/%d | Index: d1=%.2f d100=%.2f end=%.2f (min=%.2f max=%.2f) | TotalVol=%.0f | TurnoverShare: INST=%.2f%% RETAIL=%.2f%% NOISE=%.2f%% (Retail+Noise=%.2f%%)%n",
                    activeDays101To600, totalDays101To600,
                    firstIndex, day100Index, lastIndex, minIndex, maxIndex,
                    totalMarketVol, instShare * 100, retailShare * 100, noiseShare * 100, retailTotalShare * 100);
            System.out.printf(
                    "[STYLIZED FACTS FULL   (n=%d)] Kurtosis=%.4f JB_p=%.4e ARCH_LM=%.2f ARCH_p=%.4e AbsACF1=%.4f%n",
                    sfFull.sampleSize, sfFull.fatTails.excessKurtosis, sfFull.fatTails.jbPValue,
                    sfFull.volatilityClustering.archLmStat, sfFull.volatilityClustering.archLmPValue,
                    sfFull.volatilityClustering.absReturnsAcf.isEmpty() ? 0.0 : sfFull.volatilityClustering.absReturnsAcf.get(0));
            System.out.printf(
                    "[STYLIZED FACTS TRIM100(n=%d)] Kurtosis=%.4f JB_p=%.4e ARCH_LM=%.2f ARCH_p=%.4e AbsACF1=%.4f RawACF(1,5,10,20)=[%.3f, %.3f, %.3f, %.3f]%n",
                    sfTrimmed.sampleSize, sfTrimmed.fatTails.excessKurtosis, sfTrimmed.fatTails.jbPValue,
                    sfTrimmed.volatilityClustering.archLmStat, sfTrimmed.volatilityClustering.archLmPValue,
                    sfTrimmed.volatilityClustering.absReturnsAcf.isEmpty() ? 0.0 : sfTrimmed.volatilityClustering.absReturnsAcf.get(0),
                    sfTrimmed.volatilityClustering.rawReturnsAcf.size() > 0 ? sfTrimmed.volatilityClustering.rawReturnsAcf.get(0) : 0.0,
                    sfTrimmed.volatilityClustering.rawReturnsAcf.size() > 4 ? sfTrimmed.volatilityClustering.rawReturnsAcf.get(4) : 0.0,
                    sfTrimmed.volatilityClustering.rawReturnsAcf.size() > 9 ? sfTrimmed.volatilityClustering.rawReturnsAcf.get(9) : 0.0,
                    sfTrimmed.volatilityClustering.rawReturnsAcf.size() > 19 ? sfTrimmed.volatilityClustering.rawReturnsAcf.get(19) : 0.0);
            System.out.printf(
                    "[LEVERAGE EFFECT TRIM100] L(1)=%.4f MinFwd=%.4f(tau=%d) Gamma=%.4f(p=%.4e) AsymRatio=%.2fx HasLev=%s | FULL: L(1)=%.4f Gamma=%.4f(p=%.4e) AsymRatio=%.2fx | MarginCalls=%d ForcedLiq=%d%n",
                    sfTrimmed.leverageEffect.lag1Correlation, sfTrimmed.leverageEffect.minForwardCorrelation,
                    sfTrimmed.leverageEffect.minForwardLag, sfTrimmed.leverageEffect.asymmetricGamma,
                    sfTrimmed.leverageEffect.gammaPValue, sfTrimmed.leverageEffect.volatilityAsymmetryRatio,
                    sfTrimmed.leverageEffect.hasLeverageEffect,
                    sfFull.leverageEffect.lag1Correlation, sfFull.leverageEffect.asymmetricGamma,
                    sfFull.leverageEffect.gammaPValue, sfFull.leverageEffect.volatilityAsymmetryRatio,
                    sim.leverageService != null ? sim.leverageService.getTotalMarginCalls() : 0,
                    sim.leverageService != null ? sim.leverageService.getTotalForcedLiquidations() : 0);

            assertTrue(totalDays101To600 >= 490, "Expected ~500 logged days in [101,600]");
            assertTrue(activeDays101To600 >= (int) (totalDays101To600 * 0.95),
                    "Expected >=95% active trading days in [101,600], got " + activeDays101To600 + "/" + totalDays101To600);
            assertTrue(totalSideTurnover > 0, "Expected positive traded turnover");
            assertTrue(instShare >= 0.08, "Expected institutional participation >= 8%, got " + instShare);
            assertTrue(retailTotalShare >= 0.55, "Expected retail+noise share >= 55%, got " + retailTotalShare);

            assertTrue(maxIndex < firstIndex * 4.0 && minIndex > firstIndex * 0.25,
                    "Expected bounded index without runaway bubble, got min=" + minIndex + " max=" + maxIndex);
            assertTrue(sfTrimmed.fatTails.excessKurtosis > 0.5,
                    "Expected positive excess kurtosis > 0.5 (trimmed), got " + sfTrimmed.fatTails.excessKurtosis);
            assertTrue(sfTrimmed.fatTails.jbPValue < 0.05,
                    "Expected significant Jarque-Bera p < 0.05 (trimmed), got " + sfTrimmed.fatTails.jbPValue);
            assertTrue(sfTrimmed.volatilityClustering.archLmPValue < 0.05,
                    "Expected significant ARCH-LM p < 0.05 (trimmed), got " + sfTrimmed.volatilityClustering.archLmPValue);
        } finally {
            deleteDbFiles(dbName);
        }
    }

    @Test
    void testSentimentCrashShockProducesMarketStress() {
        String dbName = "test_calibration_shock_" + System.currentTimeMillis();
        SimulationConfig cfg = SimulationConfig.fromDefaults();
        cfg.setSimulationName(dbName);
        cfg.setTotalAgents(500);
        cfg.setTotalCapitalPool(1.0e9);
        cfg.setSimulationDays(200);
        cfg.setLogTrades(false);
        cfg.setLogAgentDaily(false);
        cfg.setLogHoldingsDelta(false);

        StockMarketSim sim = new StockMarketSim(42L);
        sim.numStocks = cfg.getNumStocks();
        sim.simulationDays = cfg.getSimulationDays();
        sim.setStepsPerDay(cfg.getStepsPerDay());
        sim.setSimulationName(dbName);
        sim.setSimulationConfig(cfg);

        try {
            sim.start();
            MarketShockEvent shock = new MarketShockEvent(
                    120, MarketShockEvent.ShockType.SENTIMENT_CRASH, 0.40, 10, "ALL", -1, "Test crash");
            sim.registerManualEvent(shock);

            double preShockIndex = 0;
            double postShockMinIndex = Double.MAX_VALUE;
            int totalSteps = cfg.getSimulationDays() * cfg.getStepsPerDay();
            while (sim.schedule.getSteps() < totalSteps) {
                sim.schedule.step(sim);
                int day = sim.market.getCurrentDay();
                if (day == 119) preShockIndex = sim.market.marketIndex;
                if (day >= 120) postShockMinIndex = Math.min(postShockMinIndex, sim.market.marketIndex);
            }

            int bankruptOrExited = 0;
            for (int i = 0; i < sim.traders.size(); i++) {
                if (sim.traders.get(i) instanceof BaseTrader bt && !bt.isActive()) {
                    bankruptOrExited++;
                }
            }

            System.out.printf("[SHOCK TEST] PreShock=%.2f PostShockMin=%.2f Drawdown=%.2f%% ExitedAgents=%d/%d%n",
                    preShockIndex, postShockMinIndex,
                    (preShockIndex > 0 ? (preShockIndex - postShockMinIndex) / preShockIndex * 100.0 : 0.0),
                    bankruptOrExited, sim.traders.size());

            assertTrue(postShockMinIndex < preShockIndex,
                    "Expected market index to drop after 40% sentiment crash");
        } finally {
            if (sim.dbLogger != null) sim.dbLogger.close();
            sim.finish();
            deleteDbFiles(dbName);
        }
    }

    @Test
    void testScenarioRegistryAndExactDayScheduling() {
        List<ScenarioRegistry.ScenarioInfo> scenarios = ScenarioRegistry.listScenarios();
        assertEquals(6, scenarios.size(), "Expected 6 registered scenarios");

        ScenarioRegistry.ScenarioInfo cbInfo = scenarios.stream()
                .filter(s -> "ChinaCircuitBreakerScenario".equals(s.name))
                .findFirst()
                .orElseThrow();
        assertFalse(cbInfo.events.isEmpty(), "ChinaCircuitBreakerScenario should expose preview events");
        assertEquals("SCENARIO", cbInfo.events.get(0).get("source"));

        String dbName = "test_scenario_sched_" + System.currentTimeMillis();
        SimulationConfig cfg = SimulationConfig.fromDefaults();
        cfg.setSimulationName(dbName);
        cfg.setNumStocks(10);
        cfg.setTotalAgents(40);
        cfg.setSimulationDays(210);
        cfg.setLogTrades(false);
        cfg.setLogAgentDaily(false);
        cfg.setLogHoldingsDelta(false);

        StockMarketSim sim = new StockMarketSim(99L);
        sim.numStocks = cfg.getNumStocks();
        sim.simulationDays = cfg.getSimulationDays();
        sim.setStepsPerDay(cfg.getStepsPerDay());
        sim.setSimulationName(dbName);
        sim.setSimulationConfig(cfg);
        sim.setScenario(new ChinaCircuitBreakerScenario());

        try {
            sim.start();
            assertEquals(5, sim.getScenarioEvents().size());

            // Run up to Day 10: Day 200 circuit breaker (0.05) must NOT have fired yet
            long day10Step = 10L * cfg.getStepsPerDay();
            while (sim.schedule.getSteps() < day10Step) {
                sim.schedule.step(sim);
            }
            assertEquals(0.0, sim.market.policySlot.getCircuitBreakerThreshold(), 1e-6,
                    "Circuit breaker should still be default 0.0 (disabled) on Day 10");

            // Run past Day 200: Day 200 circuit breaker (0.05) must now be active
            long day202Step = 202L * cfg.getStepsPerDay();
            while (sim.schedule.getSteps() < day202Step) {
                sim.schedule.step(sim);
            }
            assertEquals(0.05, sim.market.policySlot.getCircuitBreakerThreshold(), 1e-6,
                    "Circuit breaker should switch to 0.05 after Day 200");
        } finally {
            if (sim.dbLogger != null) sim.dbLogger.close();
            sim.finish();
            deleteDbFiles(dbName);
        }
    }

    @Test
    void testDayOrderCancellationAndExecutionOnlyCooldown() {
        String dbName = "test_day_order_" + System.currentTimeMillis();
        SimulationConfig cfg = SimulationConfig.fromDefaults();
        cfg.setSimulationName(dbName);
        cfg.setNumStocks(5);
        cfg.setTotalAgents(60);
        cfg.setSimulationDays(10);
        cfg.setLogTrades(false);
        cfg.setLogAgentDaily(false);
        cfg.setLogHoldingsDelta(false);

        StockMarketSim sim = new StockMarketSim(77L);
        sim.numStocks = cfg.getNumStocks();
        sim.simulationDays = cfg.getSimulationDays();
        sim.setStepsPerDay(cfg.getStepsPerDay());
        sim.setSimulationName(dbName);
        sim.setSimulationConfig(cfg);

        try {
            sim.start();
            InstitutionalTrader buyer = null;
            InstitutionalTrader seller = null;
            for (int i = 0; i < sim.traders.size(); i++) {
                if (sim.traders.get(i) instanceof InstitutionalTrader inst) {
                    if (buyer == null) buyer = inst;
                    else { seller = inst; break; }
                }
            }
            assertNotNull(buyer);
            assertNotNull(seller);

            Stock stock = (Stock) sim.stocks.get(0);
            Stock otherStock = (Stock) sim.stocks.get(1);

            // Ensure seller has available shares of stock
            double sellQty = 100.0;
            if (seller.portfolio.getAvailableQuantity(stock) < sellQty) {
                seller.portfolio.initializePosition(stock, sellQty, stock.currentPrice);
            }

            // Advance to final intraday step of Day 1 (all agents' daily evaluations for Day 1 have finished)
            while (sim.schedule.getSteps() < cfg.getStepsPerDay() - 2) {
                sim.schedule.step(sim);
            }
            sim.market.cancelAllUnfilledOrders();
            buyer.portfolio.releaseReservedCash(buyer.portfolio.reservedCash);

            // Pick a stock on which buyer has NOT executed an endogenous Day 1 trade
            Stock testStock = null;
            for (int si = 0; si < sim.stocks.size(); si++) {
                Stock cand = (Stock) sim.stocks.get(si);
                if (buyer.canTradeStock(cand, 1) && seller != buyer) {
                    testStock = cand;
                    break;
                }
            }
            assertNotNull(testStock, "Expected at least one un-traded stock for buyer on Day 1");
            stock = testStock;
            if (seller.portfolio.getAvailableQuantity(stock) < sellQty) {
                seller.portfolio.initializePosition(stock, sellQty, stock.currentPrice);
            }

            // 1. Submit an unmatched buy order (no matching sell order) on Day 1 right before close
            double unmatchedPrice = Math.round(stock.currentPrice * 100.0) / 100.0;
            double orderCost = 100.0 * unmatchedPrice;
            assertTrue(buyer.portfolio.reserveCash(orderCost));
            assertTrue(sim.market.submitBuyOrder(buyer, stock, 100.0, unmatchedPrice));
            assertTrue(buyer.portfolio.reservedCash >= orderCost - 1e-4);

            // Unfilled order must NOT trigger cooldown
            assertTrue(buyer.canTradeStock(stock, 1), "Unfilled buy order should not impose cooldown");

            // Step through Day 1 close: Market close automatically cancels all unfilled orders and releases reservedCash
            while (sim.schedule.getSteps() < cfg.getStepsPerDay()) {
                sim.schedule.step(sim);
            }
            assertEquals(0.0, buyer.portfolio.reservedCash, 1e-4, "Unfilled order cash should be auto-released at close");
            assertTrue(buyer.canTradeStock(stock, 2), "Cancelled day order should leave buyer tradable on Day 2");

            // 2. Step past Day 2 open (step 22) into Day 2 intraday, clear book, then submit matching buy + sell orders
            sim.schedule.step(sim);
            sim.market.cancelAllUnfilledOrders();
            if (seller.portfolio.getAvailableQuantity(stock) < sellQty) {
                seller.portfolio.initializePosition(stock, sellQty, stock.currentPrice);
            }
            double execPrice = Math.min(stock.limitUp, Math.max(stock.limitDown, stock.currentPrice));
            double execCost = sellQty * execPrice;
            assertTrue(buyer.portfolio.reserveCash(execCost));
            assertTrue(sim.market.submitBuyOrder(buyer, stock, sellQty, execPrice));
            assertTrue(sim.market.submitSellOrder(seller, stock, sellQty, execPrice));
            sim.schedule.step(sim);

            int currentDay = sim.market.getCurrentDay();
            assertFalse(buyer.canTradeStock(stock, currentDay), "Buyer should enter cooldown on executed stock");
            assertFalse(seller.canTradeStock(stock, currentDay), "Seller should enter cooldown on executed stock");
            assertTrue(buyer.canTradeStock(otherStock, currentDay), "Other stock should remain tradable");
        } finally {
            if (sim.dbLogger != null) sim.dbLogger.close();
            sim.finish();
            deleteDbFiles(dbName);
        }
    }

    @Test
    void testDatabasePersistsFullConfigAndEvents() throws Exception {
        String dbName = "test_db_meta_events_" + System.currentTimeMillis();
        SimulationConfig cfg = SimulationConfig.fromDefaults();
        cfg.setSimulationName(dbName);
        cfg.setScenarioName("ChinaCircuitBreakerScenario");
        cfg.setNumStocks(6);
        cfg.setTotalAgents(30);
        cfg.setSimulationDays(15);
        cfg.setPriceLimitRatio(0.08);
        cfg.setValDailyScanRatioInst(0.22);
        cfg.setLogTrades(false);
        cfg.setLogAgentDaily(false);
        cfg.setLogHoldingsDelta(false);

        StockMarketSim sim = new StockMarketSim(555L);
        sim.numStocks = cfg.getNumStocks();
        sim.simulationDays = cfg.getSimulationDays();
        sim.setStepsPerDay(cfg.getStepsPerDay());
        sim.setSimulationName(dbName);
        sim.setSimulationConfig(cfg);
        sim.setScenario(new ChinaCircuitBreakerScenario());

        PolicyEvent manualPolicyDay5 = new PolicyEvent(5, PolicyEvent.PolicyType.SETTLEMENT, 0, "Manual T+0");
        MarketShockEvent manualShockDay8 = new MarketShockEvent(
                8, MarketShockEvent.ShockType.SENTIMENT_CRASH, 0.15, 5, "ALL", -1, "Manual Crash");
        PolicyEvent manualPendingDay30 = new PolicyEvent(30, PolicyEvent.PolicyType.LEVERAGE, 3.0, "Pending Lev 3x");

        sim.registerManualEvent(manualPolicyDay5);
        sim.registerManualEvent(manualShockDay8);
        sim.registerManualEvent(manualPendingDay30);

        try {
            sim.start();
            int stepsPerDay = cfg.getStepsPerDay();

            int totalSteps = cfg.getSimulationDays() * stepsPerDay;
            while (sim.schedule.getSteps() < totalSteps) {
                sim.schedule.step(sim);
            }
            if (sim.dbLogger != null) sim.dbLogger.close();
            sim.finish();

            ObjectMapper mapper = new ObjectMapper();
            String dbPath = Paths.get("output", dbName + ".db").toString();
            try (SqlSession session = DynamicSqlSessionManager.openSession(dbPath)) {
                SimulationMeta meta = session.getMapper(SimulationMetaMapper.class).selectFirst();
                assertNotNull(meta);
                assertEquals("ChinaCircuitBreakerScenario", meta.getScenarioName());
                assertEquals(555L, meta.getSeed());
                assertEquals(6, meta.getNumStocks());
                assertEquals(30, meta.getNumAgents());
                assertEquals(15, meta.getSimulationDays());
                assertNotNull(meta.getConfigJson(), "config_json must be saved");
                assertNotNull(meta.getEndTime(), "end_time must be recorded");
                assertNotNull(meta.getDurationMs());
                assertTrue(meta.getDurationMs() > 0, "Expected positive wall-clock durationMs");
                assertNotNull(meta.getPeakHeapMemoryMb());
                assertTrue(meta.getPeakHeapMemoryMb() > 0.0, "Expected positive per-process heap peak MB");
                assertNotNull(meta.getPeakProcessMemoryMb());
                assertTrue(meta.getPeakProcessMemoryMb() >= meta.getPeakHeapMemoryMb(),
                        "Peak process memory should be >= peak heap memory");
                assertNotNull(meta.getAvailableProcessors());
                assertTrue(meta.getAvailableProcessors() >= 1);

                SimulationConfig restored = mapper.readValue(meta.getConfigJson(), SimulationConfig.class);
                assertEquals(0.08, restored.getPriceLimitRatio(), 1e-6);
                assertEquals(0.22, restored.getValDailyScanRatioInst(), 1e-6);
                assertEquals("ChinaCircuitBreakerScenario", restored.getScenarioName());
                assertEquals(555L, restored.getSeed());

                List<EventLogEntity> events = session.getMapper(EventLogMapper.class).selectAll();
                // 5 scenario events (Days 80..125, PENDING in 15-day run) + 3 manual events (2 EXECUTED, 1 PENDING)
                assertTrue(events.size() >= 8, "Expected at least 8 events stored, got " + events.size());

                long manualExecCount = events.stream()
                        .filter(e -> "MANUAL".equals(e.getSource()))
                        .filter(e -> {
                            try {
                                Map<?, ?> p = mapper.readValue(e.getParametersJson(), Map.class);
                                return Boolean.TRUE.equals(p.get("executed")) && "EXECUTED".equals(p.get("status"));
                            } catch (Exception ex) {
                                return false;
                            }
                        }).count();
                long pendingCount = events.stream()
                        .filter(e -> {
                            try {
                                Map<?, ?> p = mapper.readValue(e.getParametersJson(), Map.class);
                                return Boolean.FALSE.equals(p.get("executed")) && "PENDING".equals(p.get("status"));
                            } catch (Exception ex) {
                                return false;
                            }
                        }).count();

                assertEquals(2L, manualExecCount, "Expected exactly 2 executed manual events (Day 5 & Day 8)");
                assertEquals(6L, pendingCount, "Expected 5 pending scenario events + 1 pending manual event");
            }
        } finally {
            if (sim.dbLogger != null) sim.dbLogger.close();
            sim.finish();
            deleteDbFiles(dbName);
        }
    }

    @Test
    void testBatchSimulationCreatesSuffixedDatabases() throws Exception {
        String baseName = "test_batch_loop_" + System.currentTimeMillis();
        SimulationService service = new SimulationService();

        SimulationConfig cfg = SimulationConfig.fromDefaults();
        cfg.setSimulationName(baseName);
        cfg.setScenarioName("DefaultScenario");
        cfg.setNumStocks(5);
        cfg.setTotalAgents(30);
        cfg.setSimulationDays(5);
        cfg.setSeed(1000L);
        cfg.setStepDelay(0);
        cfg.setLogTrades(false);
        cfg.setLogAgentDaily(false);
        cfg.setLogHoldingsDelta(false);

        try {
            service.injectPolicyEvent(2, "SETTLEMENT", 0, "Batch Day 2 T+0");
            service.startBatchSimulation(cfg, 2, "INCREMENTAL", baseName);

            long deadline = System.currentTimeMillis() + 30_000L;
            while (service.isBatchRunning() && System.currentTimeMillis() < deadline) {
                Thread.sleep(50);
            }
            assertFalse(service.isBatchRunning(), "Batch simulation should complete within 30 seconds");

            String db1Name = baseName + "_1";
            String db2Name = baseName + "_2";
            Path db1Path = Paths.get("output", db1Name + ".db");
            Path db2Path = Paths.get("output", db2Name + ".db");
            assertTrue(Files.exists(db1Path), "Expected batch output DB 1: " + db1Path);
            assertTrue(Files.exists(db2Path), "Expected batch output DB 2: " + db2Path);

            ObjectMapper mapper = new ObjectMapper();
            try (SqlSession s1 = DynamicSqlSessionManager.openSession(db1Path.toString());
                 SqlSession s2 = DynamicSqlSessionManager.openSession(db2Path.toString())) {
                SimulationMeta m1 = s1.getMapper(SimulationMetaMapper.class).selectFirst();
                SimulationMeta m2 = s2.getMapper(SimulationMetaMapper.class).selectFirst();
                assertNotNull(m1);
                assertNotNull(m2);
                assertEquals(1000L, m1.getSeed());
                assertEquals(1001L, m2.getSeed());

                for (SqlSession s : new SqlSession[]{s1, s2}) {
                    List<EventLogEntity> evs = s.getMapper(EventLogMapper.class).selectAll();
                    long execManual = evs.stream()
                            .filter(e -> "MANUAL".equals(e.getSource()) && e.getDay() == 2)
                            .filter(e -> {
                                try {
                                    Map<?, ?> p = mapper.readValue(e.getParametersJson(), Map.class);
                                    return Boolean.TRUE.equals(p.get("executed")) && "EXECUTED".equals(p.get("status"));
                                } catch (Exception ex) {
                                    return false;
                                }
                            }).count();
                    assertEquals(1L, execManual, "Each batch run must clone and execute the manual Day 2 event");
                }
            }
        } finally {
            service.reset();
            deleteDbFiles(baseName + "_1");
            deleteDbFiles(baseName + "_2");
        }
    }

    @Test
    void testConfigQueueRunsMultipleConfigsSequentially() throws Exception {
        String ts = String.valueOf(System.currentTimeMillis());
        String base1 = "test_queue_a_" + ts;
        String base2 = "test_queue_b_" + ts;
        SimulationService service = new SimulationService();

        SimulationConfig cfg1 = SimulationConfig.fromDefaults();
        cfg1.setScenarioName("DefaultScenario");
        cfg1.setNumStocks(5);
        cfg1.setTotalAgents(30);
        cfg1.setSimulationDays(5);
        cfg1.setPriceLimitRatio(0.08);
        cfg1.setLogTrades(false);
        cfg1.setLogAgentDaily(false);
        cfg1.setLogHoldingsDelta(false);

        SimulationConfig cfg2 = SimulationConfig.fromDefaults();
        cfg2.setScenarioName("ChinaCircuitBreakerScenario");
        cfg2.setNumStocks(5);
        cfg2.setTotalAgents(30);
        cfg2.setSimulationDays(5);
        cfg2.setPriceLimitRatio(0.12);
        cfg2.setLogTrades(false);
        cfg2.setLogAgentDaily(false);
        cfg2.setLogHoldingsDelta(false);

        SimulationService.QueueJobSpec job1 = new SimulationService.QueueJobSpec();
        job1.config = cfg1;
        job1.baseName = base1;
        job1.repeatCount = 2;
        job1.seedMode = "INCREMENTAL";
        job1.seed = 2000L;
        job1.manualEvents = List.of(Map.of(
                "eventType", "POLICY",
                "day", 2,
                "policyType", "SETTLEMENT",
                "value", 0,
                "description", "Queue Job1 Day2 T+0"
        ));

        SimulationService.QueueJobSpec job2 = new SimulationService.QueueJobSpec();
        job2.config = cfg2;
        job2.baseName = base2;
        job2.repeatCount = 2;
        job2.seedMode = "FIXED";
        job2.seed = 9000L;
        job2.manualEvents = List.of(Map.of(
                "eventType", "POLICY",
                "day", 3,
                "policyType", "LEVERAGE",
                "value", 3.0,
                "description", "Queue Job2 Day3 Lev 3x"
        ));

        try {
            service.startConfigQueue(List.of(job1, job2));

            long deadline = System.currentTimeMillis() + 30_000L;
            while (service.isBatchRunning() && System.currentTimeMillis() < deadline) {
                Thread.sleep(50);
            }
            assertFalse(service.isBatchRunning(), "Config queue should complete within 30 seconds");

            String[] expectedDbs = {base1 + "_1", base1 + "_2", base2 + "_1", base2 + "_2"};
            for (String db : expectedDbs) {
                assertTrue(Files.exists(Paths.get("output", db + ".db")), "Missing queued output DB: " + db);
            }

            ObjectMapper mapper = new ObjectMapper();
            try (SqlSession s11 = DynamicSqlSessionManager.openSession(Paths.get("output", base1 + "_1.db").toString());
                 SqlSession s12 = DynamicSqlSessionManager.openSession(Paths.get("output", base1 + "_2.db").toString());
                 SqlSession s21 = DynamicSqlSessionManager.openSession(Paths.get("output", base2 + "_1.db").toString());
                 SqlSession s22 = DynamicSqlSessionManager.openSession(Paths.get("output", base2 + "_2.db").toString())) {

                SimulationMeta m11 = s11.getMapper(SimulationMetaMapper.class).selectFirst();
                SimulationMeta m12 = s12.getMapper(SimulationMetaMapper.class).selectFirst();
                SimulationMeta m21 = s21.getMapper(SimulationMetaMapper.class).selectFirst();
                SimulationMeta m22 = s22.getMapper(SimulationMetaMapper.class).selectFirst();

                assertEquals(2000L, m11.getSeed());
                assertEquals(2001L, m12.getSeed());
                assertEquals(9000L, m21.getSeed());
                assertEquals(9000L, m22.getSeed());

                assertEquals("DefaultScenario", m11.getScenarioName());
                assertEquals("ChinaCircuitBreakerScenario", m21.getScenarioName());

                SimulationConfig restored1 = mapper.readValue(m11.getConfigJson(), SimulationConfig.class);
                SimulationConfig restored2 = mapper.readValue(m21.getConfigJson(), SimulationConfig.class);
                assertEquals(0.08, restored1.getPriceLimitRatio(), 1e-6);
                assertEquals(0.12, restored2.getPriceLimitRatio(), 1e-6);

                for (SqlSession s : new SqlSession[]{s11, s12}) {
                    long cnt = s.getMapper(EventLogMapper.class).selectAll().stream()
                            .filter(e -> "MANUAL".equals(e.getSource()) && e.getDay() == 2)
                            .filter(e -> e.getParametersJson() != null && e.getParametersJson().contains("\"executed\":true"))
                            .count();
                    assertEquals(1L, cnt);
                }
                for (SqlSession s : new SqlSession[]{s21, s22}) {
                    long cnt = s.getMapper(EventLogMapper.class).selectAll().stream()
                            .filter(e -> "MANUAL".equals(e.getSource()) && e.getDay() == 3)
                            .filter(e -> e.getParametersJson() != null && e.getParametersJson().contains("\"executed\":true"))
                            .count();
                    assertEquals(1L, cnt);
                }
            }
        } finally {
            service.reset();
            deleteDbFiles(base1 + "_1");
            deleteDbFiles(base1 + "_2");
            deleteDbFiles(base2 + "_1");
            deleteDbFiles(base2 + "_2");
        }
    }

    @Test
    void testAgentLeverageAndLifecycleEventPersistence() throws Exception {
        String dbName = "test_agent_events_" + System.currentTimeMillis();
        SimulationConfig cfg = SimulationConfig.fromDefaults();
        cfg.setSimulationName(dbName);
        cfg.setNumStocks(5);
        cfg.setTotalAgents(40);
        cfg.setSimulationDays(30);
        cfg.setMaxLeverageRatio(4.0);
        cfg.setLeverageRequestProb(0.50);
        cfg.setLeverageMarginCallRatio(1.40);
        cfg.setLogTrades(false);
        cfg.setLogHoldingsDelta(false);
        cfg.setLogAgentDaily(true);

        StockMarketSim sim = new StockMarketSim(31415L);
        sim.numStocks = cfg.getNumStocks();
        sim.simulationDays = cfg.getSimulationDays();
        sim.setStepsPerDay(cfg.getStepsPerDay());
        sim.setSimulationName(dbName);
        sim.setSimulationConfig(cfg);

        try {
            sim.start();
            sim.registerManualEvent(new MarketShockEvent(
                    10, MarketShockEvent.ShockType.SENTIMENT_CRASH,
                    0.65, 5, "ALL", -1, "Deep crash to trigger margin calls and bankruptcies"
            ));
            long totalSteps = 30L * cfg.getStepsPerDay();
            while (sim.schedule.getSteps() < totalSteps) {
                sim.schedule.step(sim);
            }
            if (sim.dbLogger != null) sim.dbLogger.close();
            sim.finish();

            try (SqlSession session = DynamicSqlSessionManager.openSession(Paths.get("output", dbName + ".db").toString())) {
                AgentEventMapper eventMapper = session.getMapper(AgentEventMapper.class);
                AgentAssetDailyMapper assetMapper = session.getMapper(AgentAssetDailyMapper.class);

                boolean sawBorrow = false;
                boolean sawDebtInDaily = false;
                int checkedAgents = 0;
                for (int aid = 0; aid < 40; aid++) {
                    List<AgentEventEntity> evs = eventMapper.selectByAgentId(aid);
                    for (AgentEventEntity ev : evs) {
                        if ("BORROW".equals(ev.getEventType())) sawBorrow = true;
                        assertNotNull(ev.getEventType());
                        assertNotNull(ev.getDescription());
                    }
                    List<AgentAssetDailyEntity> daily = assetMapper.selectByAgentId(aid);
                    for (AgentAssetDailyEntity d : daily) {
                        if (d.getBorrowedCash() != null && d.getBorrowedCash() > 0) {
                            sawDebtInDaily = true;
                            assertNotNull(d.getNetEquity());
                            assertNotNull(d.getMarginRatio());
                        }
                    }
                    checkedAgents++;
                }
                assertEquals(40, checkedAgents);
                assertTrue(sawBorrow, "Expected at least one BORROW event in agent_event");
                assertTrue(sawDebtInDaily, "Expected borrowed_cash > 0 populated in agent_asset_daily");

                // Explicitly verify BANKRUPTCY direct logging path too
                if (sim.traders.size() > 0 && sim.traders.get(0) instanceof BaseTrader sampleTrader) {
                    AgentEventEntity bankEv = new AgentEventEntity();
                    bankEv.setDay(30);
                    bankEv.setAgentId(sampleTrader.traderId);
                    bankEv.setEventType("BANKRUPTCY");
                    bankEv.setAmount(1000.0);
                    bankEv.setBorrowedAfter(0.0);
                    bankEv.setTotalAssets(1000.0);
                    bankEv.setNetEquity(-50.0);
                    bankEv.setMarginRatio(0.95);
                    bankEv.setDescription("Synthetic bankruptcy verification");
                    eventMapper.insert(bankEv);
                    session.commit();

                    long bankCount = eventMapper.selectByAgentId(sampleTrader.traderId).stream()
                            .filter(e -> "BANKRUPTCY".equals(e.getEventType()))
                            .count();
                    assertTrue(bankCount >= 1);
                }
            }
        } finally {
            if (sim.dbLogger != null) sim.dbLogger.close();
            sim.finish();
            deleteDbFiles(dbName);
        }
    }
}
