package jp.ac.tsukuba.eclab.assetmarketsimulation.data;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jp.ac.tsukuba.eclab.assetmarketsimulation.StockMarketSim;
import jp.ac.tsukuba.eclab.assetmarketsimulation.control.SimulationConfig;
import jp.ac.tsukuba.eclab.assetmarketsimulation.entity.*;
import jp.ac.tsukuba.eclab.assetmarketsimulation.mapper.*;
import jp.ac.tsukuba.eclab.assetmarketsimulation.market.Market;
import jp.ac.tsukuba.eclab.assetmarketsimulation.market.Sector;
import jp.ac.tsukuba.eclab.assetmarketsimulation.market.Stock;
import jp.ac.tsukuba.eclab.assetmarketsimulation.scenario.SimulationEvent;
import jp.ac.tsukuba.eclab.assetmarketsimulation.trade.Position;
import jp.ac.tsukuba.eclab.assetmarketsimulation.trade.model.ValuationService;
import jp.ac.tsukuba.eclab.assetmarketsimulation.trade.trader.BaseTrader;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactory;
import sim.engine.SimState;
import sim.engine.Steppable;
import sim.util.Bag;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * Simulation data logger using MyBatis DAO layer.
 *
 * Features:
 * - 3NF normalized schema (static info logged once, daily data separately)
 * - Trade records for all market matches
 * - Delta + periodic snapshot strategy for holdings
 * - Social influence logging for network visualization
 * - Leverage/margin tracking
 * - Extensible event logging with JSON parameters
 */
public class SimulationDataLogger implements Steppable {

    private SqlSessionFactory sessionFactory;
    private SqlSession batchSession; // Long-lived session for batch writes

    private final ObjectMapper jsonMapper = new ObjectMapper();

    private Bag traders;
    private Bag stocks;
    private Market market;
    private StockMarketSim sim;

    // Configuration
    private int holdingsSnapshotInterval = 50; // Full snapshot every N days
    private boolean logTrades = true;          // Log granular trades
    private boolean logHoldingsDelta = true;   // Log holdings delta
    private boolean logAgentDaily = true;      // Log per-agent asset daily

    // State tracking for delta compression
    private Map<Integer, Map<String, Double>> previousHoldings = new HashMap<>();

    // Trade record buffer (filled by Market during matching)
    private final List<TradeRecordEntity> tradeBuffer = Collections.synchronizedList(new ArrayList<>());

    // Event buffer
    private final List<EventLogEntity> eventBuffer = Collections.synchronizedList(new ArrayList<>());

    // Per-agent leverage & lifecycle event buffer
    private final List<AgentEventEntity> agentEventBuffer = Collections.synchronizedList(new ArrayList<>());

    // Per-process execution telemetry tracker (duration, process CPU load, process memory)
    private final ProcessResourceTracker resourceTracker = new ProcessResourceTracker();
    private Integer metaId = 1;

    private String dbPath;

    public SimulationDataLogger(long seed) {
        this(seed, null);
    }

    public SimulationDataLogger(long seed, String customDbName) {
        long timestamp = System.currentTimeMillis();
        String dbName = customDbName;
        if (dbName == null || dbName.trim().isEmpty()) {
            dbName = String.format("SimulationResult-%d.db", timestamp);
        }
        if (!dbName.endsWith(".db")) {
            dbName = dbName + ".db";
        }

        String outputDir = "output";
        try {
            Files.createDirectories(Paths.get(outputDir));
        } catch (IOException e) {
            e.printStackTrace();
        }
        this.dbPath = outputDir + File.separator + dbName;

        try {
            sessionFactory = DynamicSqlSessionManager.createNew(dbPath);
            DynamicSqlSessionManager.initializeSchema(sessionFactory);
            batchSession = sessionFactory.openSession(org.apache.ibatis.session.ExecutorType.BATCH, false); // batch mode + manual commit
            System.out.println("SimulationDataLogger initialized: " + dbPath);
        } catch (Exception e) {
            System.err.println("SimulationDataLogger initialization failed: " + e.getMessage());
            e.printStackTrace();
        }
    }

    public void setLogTrades(boolean logTrades) { this.logTrades = logTrades; }
    public void setLogHoldingsDelta(boolean logHoldingsDelta) { this.logHoldingsDelta = logHoldingsDelta; }
    public void setLogAgentDaily(boolean logAgentDaily) { this.logAgentDaily = logAgentDaily; }
    public void setHoldingsSnapshotInterval(int interval) { this.holdingsSnapshotInterval = interval; }

    public void setup(StockMarketSim sim) {
        this.sim = sim;
        this.traders = sim.traders;
        this.stocks = sim.stocks;
        this.market = sim.market;

        this.resourceTracker.start();

        try {
            logStaticData();
        } catch (Exception e) {
            System.err.println("Failed to log static data: " + e.getMessage());
            e.printStackTrace();
        }
    }

    /**
     * Log all static/immutable data at simulation start.
     * - Simulation metadata
     * - Sectors
     * - Stocks (static attributes only)
     * - Agents (static attributes only)
     */
    private void logStaticData() {
        // 1. Simulation metadata & full run configuration
        SimulationConfig effectiveConfig = (sim.getSimulationConfig() != null)
                ? sim.getSimulationConfig()
                : SimulationConfig.fromDefaults();
        String scenarioName = (sim.getScenario() != null && sim.getScenario().getName() != null)
                ? sim.getScenario().getName()
                : (effectiveConfig.getScenarioName() != null ? effectiveConfig.getScenarioName() : "DefaultScenario");
        String configJson = null;
        try {
            Map<String, Object> configMap = jsonMapper.convertValue(
                    effectiveConfig, new TypeReference<LinkedHashMap<String, Object>>() {});
            configMap.put("seed", sim.seed());
            configMap.put("scenarioName", scenarioName);
            configMap.put("numStocks", stocks.size());
            configMap.put("totalAgents", traders.size());
            configMap.put("simulationDays", sim.simulationDays);
            configMap.put("stepsPerDay", market.STEPS_PER_DAY);
            configJson = jsonMapper.writeValueAsString(configMap);
        } catch (Exception e) {
            System.err.println("Failed to serialize configJson: " + e.getMessage());
        }

        SimulationMetaMapper metaMapper = batchSession.getMapper(SimulationMetaMapper.class);
        SimulationMeta meta = new SimulationMeta();
        meta.setSeed(sim.seed());
        meta.setStartTime(LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME));
        meta.setScenarioName(scenarioName);
        meta.setNumStocks(stocks.size());
        meta.setNumAgents(traders.size());
        meta.setSimulationDays(sim.simulationDays);
        meta.setStepsPerDay(market.STEPS_PER_DAY);
        meta.setConfigJson(configJson);
        metaMapper.insert(meta);
        batchSession.flushStatements();
        if (meta.getId() != null) {
            this.metaId = meta.getId();
        }

        // 2. Sectors
        SectorMapper sectorMapper = batchSession.getMapper(SectorMapper.class);
        for (Sector s : Sector.values()) {
            SectorEntity entity = new SectorEntity(s.ordinal(), s.name(), s.name());
            sectorMapper.insert(entity);
        }

        // 3. Stocks
        StockMapper stockMapper = batchSession.getMapper(StockMapper.class);
        for (int i = 0; i < stocks.size(); i++) {
            Stock s = (Stock) stocks.get(i);
            StockEntity entity = new StockEntity();
            entity.setId(i);
            entity.setStockCode(s.stockId);
            entity.setSectorId(s.sector.ordinal());
            entity.setIpoPrice(s.ipoPrice);
            entity.setTotalShares(s.totalShares);
            entity.setLiquidShares(s.liquidShares);
            entity.setInitialNetAssets(s.netAssetsPerShare);
            entity.setInitialEps(s.eps);
            entity.setEarningsGrowth(s.earningsGrowth);
            entity.setBeta(s.beta);
            stockMapper.insert(entity);
        }

        // 4. Agents
        AgentMapper agentMapper = batchSession.getMapper(AgentMapper.class);
        for (int i = 0; i < traders.size(); i++) {
            Object obj = traders.get(i);
            if (obj instanceof BaseTrader t) {
                AgentEntity entity = new AgentEntity();
                entity.setId(t.traderId);
                entity.setAgentType(t.traderType);
                entity.setInitialCash(t.portfolio.cash + t.portfolio.reservedCash);
                entity.setMaxStocks(t.maxStocks);
                entity.setInitialRiskTolerance(t.riskTolerance);
                agentMapper.insert(entity);
            }
        }

        batchSession.commit();
        System.out.println("Static data logged: " + stocks.size() + " stocks, " + traders.size() + " agents");
    }

    /**
     * Called by Market when a trade is matched.
     * Buffered for batch insert at end of day.
     * @param influenceJson optional JSON string with social influence data for this trade
     */
    public void logTrade(int day, int stockIndex, int buyerId, int sellerId,
                         double price, double quantity, String influenceJson) {
        if (!logTrades) return;
        TradeRecordEntity record = new TradeRecordEntity();
        record.setDay(day);
        record.setStockId(stockIndex);
        record.setBuyerId(buyerId);
        record.setSellerId(sellerId);
        record.setPrice(price);
        record.setQuantity(quantity);
        record.setInfluenceJson(influenceJson);
        tradeBuffer.add(record);
    }

    /**
     * Convenience overload without influence data.
     */
    public void logTrade(int day, int stockIndex, int buyerId, int sellerId,
                         double price, double quantity) {
        logTrade(day, stockIndex, buyerId, sellerId, price, quantity, null);
    }



    /**
     * Log an event (circuit breaker, margin call, etc.)
     */
    public void logEvent(String eventType, int day, String description) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("eventCategory", "CIRCUIT_BREAKER".equals(eventType) ? "CIRCUIT_BREAKER" : eventType);
        params.put("executed", true);
        params.put("status", "EXECUTED");
        String eventId = "SYS_" + eventType + "_D" + day + "_" + UUID.randomUUID().toString().substring(0, 8);
        logEvent(eventId, eventType, day, "SYSTEM", params, description);
    }

    /**
     * Log a per-agent leverage or lifecycle event (BORROW, REPAY, MARGIN_CALL, FORCED_LIQUIDATION, BANKRUPTCY).
     */
    public void logAgentEvent(int day, BaseTrader trader, String eventType,
                              double amount, double borrowedAfter,
                              double totalAssets, double netEquity, double marginRatio,
                              String description) {
        if (trader == null || batchSession == null) return;
        AgentEventEntity entity = new AgentEventEntity();
        entity.setDay(day);
        entity.setAgentId(trader.traderId);
        entity.setEventType(eventType);
        entity.setAmount(amount);
        entity.setBorrowedAfter(borrowedAfter);
        entity.setTotalAssets(totalAssets);
        entity.setNetEquity(netEquity);
        entity.setMarginRatio(Double.isFinite(marginRatio) ? marginRatio : 0.0);
        entity.setDescription(description);
        agentEventBuffer.add(entity);
    }

    /**
     * Log a structured event with deterministic ID, source, and JSON parameters.
     */
    public void logEvent(String eventId, String eventType, int day, String source,
                         Map<String, Object> parameters, String description) {
        EventLogEntity entity = new EventLogEntity();
        entity.setEventId((eventId != null && !eventId.isBlank())
                ? eventId
                : UUID.randomUUID().toString().substring(0, 8));
        entity.setEventType(eventType);
        entity.setDay(day);
        entity.setSource((source != null && !source.isBlank()) ? source : "SYSTEM");
        entity.setDescription(description);
        if (parameters != null && !parameters.isEmpty()) {
            try {
                entity.setParametersJson(jsonMapper.writeValueAsString(parameters));
            } catch (Exception e) {
                System.err.println("Failed to serialize event parameters: " + e.getMessage());
            }
        }
        eventBuffer.add(entity);
    }

    private EventLogEntity buildScheduledEventEntity(SimulationEvent event, String source) {
        EventLogEntity entity = new EventLogEntity();
        String normalizedSource = (source != null && !source.isBlank()) ? source : "MANUAL";
        String eventCategory = event.getEventType();
        String dbEventType = "POLICY".equals(eventCategory)
                ? "POLICY_CHANGE"
                : ("SHOCK".equals(eventCategory) ? "MARKET_SHOCK" : eventCategory);
        entity.setEventId("SCHED_" + normalizedSource + "_" + eventCategory + "_" + event.getId() + "_D" + event.getTargetDay());
        entity.setDay(event.getTargetDay());
        entity.setEventType(dbEventType);
        entity.setSource(normalizedSource);
        entity.setDescription(event.getDescription());

        Map<String, Object> params = new LinkedHashMap<>(event.toMap());
        params.put("eventCategory", eventCategory);
        params.put("source", normalizedSource);
        try {
            entity.setParametersJson(jsonMapper.writeValueAsString(params));
        } catch (Exception e) {
            System.err.println("Failed to serialize scheduled event parameters: " + e.getMessage());
        }
        return entity;
    }

    public void upsertScheduledEvent(SimulationEvent event, String source) {
        if (event == null) return;
        eventBuffer.add(buildScheduledEventEntity(event, source));
    }

    public void syncScheduledEvents() {
        if (batchSession == null || sim == null) return;
        try {
            EventLogMapper mapper = batchSession.getMapper(EventLogMapper.class);
            for (SimulationEvent e : sim.getScenarioEvents()) {
                mapper.insert(buildScheduledEventEntity(e, "SCENARIO"));
            }
            for (SimulationEvent e : sim.getManualEvents()) {
                mapper.insert(buildScheduledEventEntity(e, "MANUAL"));
            }
            batchSession.commit();
        } catch (Exception e) {
            System.err.println("Failed to sync scheduled events: " + e.getMessage());
        }
    }

    /**
     * Log a new agent added during simulation (dynamic agent creation).
     */
    public void logNewAgent(BaseTrader t) {
        if (batchSession == null) return;
        try {
            AgentMapper mapper = batchSession.getMapper(AgentMapper.class);
            AgentEntity entity = new AgentEntity();
            entity.setId(t.traderId);
            entity.setAgentType(t.traderType);
            entity.setInitialCash(t.portfolio.cash);
            entity.setMaxStocks(t.maxStocks);
            entity.setInitialRiskTolerance(t.riskTolerance);
            mapper.insert(entity);
            // Don't commit here - will be committed with daily batch
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    @Override
    public void step(SimState state) {
        if (batchSession == null || traders == null || stocks == null) return;

        int day = market.getCurrentDay();
        if (day == 0) return;

        try {
            logDailyData(day);
        } catch (Exception e) {
            System.err.println("CRITICAL LOGGER ERROR during step(): " + e.getMessage());
            e.printStackTrace();
            try {
                batchSession.rollback();
            } catch (Exception ex) {
                ex.printStackTrace();
            }
        }
    }

    private void logDailyData(int day) {
        // 1. Market daily (macro indices + wealth aggregates)
        logMarketDaily(day);

        // 2. Sector daily (pre-aggregated)
        logSectorDaily(day);

        // 3. Agent type daily (pre-aggregated)
        logAgentTypeDaily(day);

        // 4. Stock daily
        logStockDaily(day);

        // 5. Agent asset daily (with leverage data)
        if (logAgentDaily) {
            logAgentAssetDaily(day);
        }

        // 6. Flush trade buffer
        if (logTrades) {
            flushTradeBuffer();
        } else {
            tradeBuffer.clear();
        }

        // 7. Flush event buffer & per-agent event buffer
        flushEventBuffer();
        flushAgentEventBuffer();

        // 8. Holdings (delta + periodic snapshot)
        if (logHoldingsDelta) {
            boolean isSnapshotDay = (day % holdingsSnapshotInterval == 0);
            if (isSnapshotDay) {
                logHoldingsSnapshot(day);
            } else {
                logHoldingsDelta(day);
            }
        }

        // Sample process CPU/memory telemetry
        resourceTracker.sampleIfDue();

        // Commit batch
        batchSession.commit();

        if (day % 100 == 0) {
            System.out.println("DBLogger: Day " + day + " logged");
        }
    }

    private void logMarketDaily(int day) {
        MarketDailyMapper mapper = batchSession.getMapper(MarketDailyMapper.class);
        MarketDailyEntity entity = new MarketDailyEntity();
        entity.setDay(day);
        entity.setOpen(market.indexOpen);
        entity.setHigh(market.indexHigh);
        entity.setLow(market.indexLow);
        entity.setClose(market.marketIndex);
        entity.setVolume(market.totalVolumeThisDay);
        entity.setTurnover(market.totalTurnoverThisDay);
        entity.setTotalMarketCap(market.marketTotalMarketCap);
        entity.setAmplitude(market.marketAmplitude);
        entity.setTurnoverRate(market.marketTurnoverRate);
        entity.setSocialWealthPool(sim.socialWealthPool);

        int activeAgents = 0;
        double totalPrivateSavings = 0;
        double totalAgentAssets = 0;
        for (int i = 0; i < traders.size(); i++) {
            if (traders.get(i) instanceof BaseTrader bt) {
                if (bt.isActive()) {
                    activeAgents++;
                }
                totalPrivateSavings += bt.privateSavings;
                double stockValue = bt.portfolio.getTotalStockValue();
                totalAgentAssets += (bt.portfolio.cash + bt.portfolio.reservedCash + stockValue + bt.privateSavings);
            }
        }
        entity.setActiveAgents(activeAgents);
        entity.setTotalPrivateSavings(totalPrivateSavings);
        entity.setTotalAgentAssets(totalAgentAssets);
        mapper.insert(entity);
    }

    private void logSectorDaily(int day) {
        SectorDailyMapper mapper = batchSession.getMapper(SectorDailyMapper.class);
        Sector[] allSectors = Sector.values();
        double[] totalMarketCaps = new double[allSectors.length];
        double[] peSums = new double[allSectors.length];
        double[] volumes = new double[allSectors.length];
        double[] turnovers = new double[allSectors.length];
        int[] counts = new int[allSectors.length];

        for (int i = 0; i < stocks.size(); i++) {
            Stock s = (Stock) stocks.get(i);
            int secIdx = s.sector.ordinal();
            totalMarketCaps[secIdx] += s.totalMarketCap;
            peSums[secIdx] += s.peRatioTTM;
            volumes[secIdx] += s.volumeThisDay;
            turnovers[secIdx] += s.turnoverThisDay;
            counts[secIdx]++;
        }

        for (int i = 0; i < allSectors.length; i++) {
            SectorDailyEntity entity = new SectorDailyEntity();
            entity.setDay(day);
            entity.setSectorId(i);
            entity.setSectorName(allSectors[i].name());
            entity.setTotalMarketCap(totalMarketCaps[i]);
            entity.setAvgPe(counts[i] > 0 ? peSums[i] / counts[i] : 0.0);
            entity.setTotalVolume(volumes[i]);
            entity.setTotalTurnover(turnovers[i]);
            entity.setStockCount(counts[i]);
            mapper.insert(entity);
        }
    }

    private void logAgentTypeDaily(int day) {
        AgentTypeDailyMapper mapper = batchSession.getMapper(AgentTypeDailyMapper.class);
        Map<String, double[]> stats = new LinkedHashMap<>(); // [totalAssets, sumRisk, cash, stockVal, savings]
        Map<String, int[]> counts = new LinkedHashMap<>();   // [activeCount, totalCount]

        for (int i = 0; i < traders.size(); i++) {
            Object obj = traders.get(i);
            if (!(obj instanceof BaseTrader t)) continue;

            String type = t.traderType != null ? t.traderType : "UNKNOWN";
            double[] arr = stats.computeIfAbsent(type, k -> new double[5]);
            int[] cnt = counts.computeIfAbsent(type, k -> new int[2]);

            double stockVal = t.portfolio.getTotalStockValue();
            double totalAssets = t.portfolio.cash + t.portfolio.reservedCash + stockVal + t.privateSavings;

            arr[0] += totalAssets;
            arr[1] += t.riskTolerance;
            arr[2] += (t.portfolio.cash + t.portfolio.reservedCash);
            arr[3] += stockVal;
            arr[4] += t.privateSavings;

            if (t.isActive()) {
                cnt[0]++;
            }
            cnt[1]++;
        }

        for (Map.Entry<String, double[]> entry : stats.entrySet()) {
            String type = entry.getKey();
            double[] arr = entry.getValue();
            int[] cnt = counts.get(type);

            AgentTypeDailyEntity entity = new AgentTypeDailyEntity();
            entity.setDay(day);
            entity.setAgentType(type);
            entity.setTotalAssets(arr[0]);
            entity.setAvgRiskTolerance(cnt[0] > 0 ? arr[1] / cnt[0] : 0.0);
            entity.setActiveCount(cnt[0]);
            entity.setTotalCount(cnt[1]);
            entity.setCash(arr[2]);
            entity.setStockValue(arr[3]);
            entity.setPrivateSavings(arr[4]);
            mapper.insert(entity);
        }
    }

    private void logStockDaily(int day) {
        StockDailyMapper mapper = batchSession.getMapper(StockDailyMapper.class);
        for (int i = 0; i < stocks.size(); i++) {
            Stock s = (Stock) stocks.get(i);
            StockDailyEntity entity = new StockDailyEntity();
            entity.setDay(day);
            entity.setStockId(i);
            entity.setOpen(s.open);
            entity.setHigh(s.high);
            entity.setLow(s.low);
            entity.setClose(s.currentPrice);
            entity.setVolume(s.volumeThisDay);
            entity.setTurnover(s.turnoverThisDay);
            entity.setPbRatio(s.pbRatio);
            entity.setPeTtm(s.peRatioTTM);
            entity.setPeDynamic(s.peDynamic);
            entity.setPeStatic(s.peStatic);
            entity.setEps(s.eps);
            entity.setNetAssets(s.netAssetsPerShare);
            entity.setTotalMarketCap(s.totalMarketCap);
            entity.setLiquidMarketCap(s.liquidMarketCap);
            entity.setTurnoverRate(s.turnoverRate);
            entity.setAmplitude(s.amplitude);
            entity.setHigh52w(s.high52w);
            entity.setLow52w(s.low52w);
            mapper.insert(entity);
        }
    }

    private void logAgentAssetDaily(int day) {
        AgentAssetDailyMapper mapper = batchSession.getMapper(AgentAssetDailyMapper.class);
        for (int i = 0; i < traders.size(); i++) {
            Object obj = traders.get(i);
            if (!(obj instanceof BaseTrader t)) continue;

            AgentAssetDailyEntity entity = new AgentAssetDailyEntity();
            entity.setDay(day);
            entity.setAgentId(t.traderId);
            entity.setCash(t.portfolio.cash);
            entity.setReservedCash(t.portfolio.reservedCash);
            entity.setPrivateSavings(t.privateSavings);
            double stockValue = t.portfolio.getTotalStockValue();
            entity.setStockValue(stockValue);
            entity.setTotalAssets(t.portfolio.cash + t.portfolio.reservedCash + stockValue + t.privateSavings);
            entity.setRiskTolerance(t.riskTolerance);
            entity.setBorrowedCash(t.portfolio.borrowedCash);
            entity.setNetEquity(t.portfolio.getNetEquity());
            double mr = (t.portfolio.borrowedCash > 0) ? t.portfolio.getMarginRatio() : 0.0;
            entity.setMarginRatio(Double.isFinite(mr) ? mr : 0.0);
            entity.setIsActive(t.isActive());
            mapper.insert(entity);
        }
    }

    private void flushTradeBuffer() {
        if (tradeBuffer.isEmpty()) return;
        TradeRecordMapper mapper = batchSession.getMapper(TradeRecordMapper.class);
        List<TradeRecordEntity> records;
        synchronized (tradeBuffer) {
            records = new ArrayList<>(tradeBuffer);
            tradeBuffer.clear();
        }
        for (TradeRecordEntity record : records) {
            mapper.insert(record);
        }
    }



    private void flushEventBuffer() {
        if (eventBuffer.isEmpty() || batchSession == null) return;
        EventLogMapper mapper = batchSession.getMapper(EventLogMapper.class);
        List<EventLogEntity> events;
        synchronized (eventBuffer) {
            events = new ArrayList<>(eventBuffer);
            eventBuffer.clear();
        }
        for (EventLogEntity entity : events) {
            mapper.insert(entity);
        }
    }

    private void flushAgentEventBuffer() {
        if (agentEventBuffer.isEmpty() || batchSession == null) return;
        AgentEventMapper mapper = batchSession.getMapper(AgentEventMapper.class);
        List<AgentEventEntity> events;
        synchronized (agentEventBuffer) {
            events = new ArrayList<>(agentEventBuffer);
            agentEventBuffer.clear();
        }
        for (AgentEventEntity entity : events) {
            mapper.insert(entity);
        }
    }

    private void logHoldingsSnapshot(int day) {
        HoldingsMapper mapper = batchSession.getMapper(HoldingsMapper.class);
        for (int i = 0; i < traders.size(); i++) {
            Object obj = traders.get(i);
            if (!(obj instanceof BaseTrader t)) continue;
            if (!t.isActive()) continue;

            Map<String, Double> holdings = new LinkedHashMap<>();
            for (Map.Entry<Stock, Position> entry : t.portfolio.getPositions().entrySet()) {
                if (entry.getValue().totalQuantity > 0) {
                    // Use stock index as key
                    int stockIdx = findStockIndex(entry.getKey());
                    holdings.put(String.valueOf(stockIdx), entry.getValue().totalQuantity);
                }
            }

            if (!holdings.isEmpty()) {
                try {
                    HoldingsSnapshotEntity snapshot = new HoldingsSnapshotEntity();
                    snapshot.setSnapshotDay(day);
                    snapshot.setAgentId(t.traderId);
                    snapshot.setHoldingsJson(jsonMapper.writeValueAsString(holdings));
                    mapper.insertSnapshot(snapshot);
                } catch (Exception e) {
                    e.printStackTrace();
                }
            }
            previousHoldings.put(t.traderId, holdings);
        }
    }

    private void logHoldingsDelta(int day) {
        HoldingsMapper mapper = batchSession.getMapper(HoldingsMapper.class);
        for (int i = 0; i < traders.size(); i++) {
            Object obj = traders.get(i);
            if (!(obj instanceof BaseTrader t)) continue;
            if (!t.isActive()) continue;

            Map<String, Double> currentHoldings = new LinkedHashMap<>();
            for (Map.Entry<Stock, Position> entry : t.portfolio.getPositions().entrySet()) {
                int stockIdx = findStockIndex(entry.getKey());
                currentHoldings.put(String.valueOf(stockIdx), entry.getValue().totalQuantity);
            }

            Map<String, Double> prevHoldings = previousHoldings.getOrDefault(t.traderId, Collections.emptyMap());

            Set<String> allStockKeys = new LinkedHashSet<>(currentHoldings.keySet());
            allStockKeys.addAll(prevHoldings.keySet());

            for (String stockKey : allStockKeys) {
                double current = currentHoldings.getOrDefault(stockKey, 0.0);
                double prev = prevHoldings.getOrDefault(stockKey, 0.0);
                double delta = current - prev;

                if (Math.abs(delta) > 0.001) {
                    HoldingsDeltaEntity deltaEntity = new HoldingsDeltaEntity();
                    deltaEntity.setDay(day);
                    deltaEntity.setAgentId(t.traderId);
                    deltaEntity.setStockId(Integer.parseInt(stockKey));
                    deltaEntity.setQuantityChange(delta);
                    mapper.insertDelta(deltaEntity);
                }
            }
            previousHoldings.put(t.traderId, currentHoldings);
        }
    }

    private int findStockIndex(Stock stock) {
        for (int i = 0; i < stocks.size(); i++) {
            if (stocks.get(i) == stock) return i;
        }
        return -1;
    }

    public void close() {
        ProcessResourceTracker.Snapshot telemetry = resourceTracker.stopAndSnapshot();
        try {
            if (batchSession != null) {
                try {
                    flushEventBuffer();
                    flushAgentEventBuffer();
                    syncScheduledEvents();
                } catch (Exception ignored) {}

                try {
                    SimulationMetaMapper metaMapper = batchSession.getMapper(SimulationMetaMapper.class);
                    SimulationMeta telemetryMeta = new SimulationMeta();
                    telemetryMeta.setId(this.metaId != null ? this.metaId : 1);
                    telemetryMeta.setEndTime(telemetry.endTime);
                    telemetryMeta.setDurationMs(telemetry.durationMs);
                    telemetryMeta.setProcessCpuTimeMs(telemetry.processCpuTimeMs);
                    telemetryMeta.setPeakCpuLoad(telemetry.peakCpuLoad);
                    telemetryMeta.setAvgCpuLoad(telemetry.avgCpuLoad);
                    telemetryMeta.setPeakHeapMemoryMb(telemetry.peakHeapMemoryMb);
                    telemetryMeta.setPeakProcessMemoryMb(telemetry.peakProcessMemoryMb);
                    telemetryMeta.setAvailableProcessors(telemetry.availableProcessors);
                    metaMapper.updateTelemetry(telemetryMeta);
                } catch (Exception e) {
                    System.err.println("Failed to persist simulation telemetry: " + e.getMessage());
                }

                batchSession.commit();
                batchSession.close();
                batchSession = null;

                // Compact SQLite WAL into main .db file for clean standalone storage
                if (sessionFactory != null) {
                    try (SqlSession walSession = sessionFactory.openSession(true);
                         java.sql.Statement stmt = walSession.getConnection().createStatement()) {
                        stmt.execute("PRAGMA wal_checkpoint(TRUNCATE)");
                    } catch (Exception ignored) {}
                }

                System.out.println("SimulationDataLogger closed: " + dbPath +
                        String.format(Locale.US, " [duration=%dms, peakCPU=%.1f%%, peakHeap=%.1fMB, peakProcMem=%.1fMB]",
                                telemetry.durationMs, telemetry.peakCpuLoad,
                                telemetry.peakHeapMemoryMb, telemetry.peakProcessMemoryMb));
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }
}
