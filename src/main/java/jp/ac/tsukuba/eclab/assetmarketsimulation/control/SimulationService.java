package jp.ac.tsukuba.eclab.assetmarketsimulation.control;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import jp.ac.tsukuba.eclab.assetmarketsimulation.StockMarketSim;
import jp.ac.tsukuba.eclab.assetmarketsimulation.scenario.PolicySlot;
import jp.ac.tsukuba.eclab.assetmarketsimulation.scenario.PolicyEvent;
import jp.ac.tsukuba.eclab.assetmarketsimulation.scenario.SimulationEvent;
import jp.ac.tsukuba.eclab.assetmarketsimulation.scenario.MarketShockEvent;
import jp.ac.tsukuba.eclab.assetmarketsimulation.scenario.MarketScenario;
import jp.ac.tsukuba.eclab.assetmarketsimulation.scenario.ScenarioRegistry;
import jp.ac.tsukuba.eclab.assetmarketsimulation.trade.trader.BaseTrader;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;

/**
 * Core simulation control service
 * Manages simulation lifecycle, speed, and policy slot modifications
 */
@Service
public class SimulationService {

    private SimulationSession currentSession;
    private final Object sessionLock = new Object();

    // Status listeners (for WebSocket)
    private final List<StatusListener> statusListeners = new CopyOnWriteArrayList<>();

    // Scheduled simulation events (Policy and Market Shock)
    private final List<SimulationEvent> scheduledEvents = new CopyOnWriteArrayList<>();

    // Batch & queue execution state
    private volatile boolean batchRunning = false;
    private volatile boolean batchCancelRequested = false;
    private volatile int batchCurrentRun = 0;
    private volatile int batchTotalRuns = 0;
    private volatile String batchBaseName = null;
    private volatile int queueCurrentIndex = 0;
    private volatile int queueTotalJobs = 0;
    private volatile String queueCurrentName = null;
    private Thread batchThread = null;
    private final ObjectMapper configMapper = new ObjectMapper();

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class QueueJobSpec {
        public SimulationConfig config;
        public int repeatCount = 1;
        public String seedMode = "RANDOM_EACH";
        public Long seed;
        public String baseName;
        public List<Map<String, Object>> manualEvents;
    }

    private static class ResolvedQueueJob {
        final SimulationConfig templateConfig;
        final int repeatCount;
        final String seedMode;
        final long baseSeed;
        final String baseName;
        final List<SimulationEvent> manualTemplate;

        ResolvedQueueJob(SimulationConfig templateConfig, int repeatCount, String seedMode,
                         long baseSeed, String baseName, List<SimulationEvent> manualTemplate) {
            this.templateConfig = templateConfig;
            this.repeatCount = repeatCount;
            this.seedMode = seedMode;
            this.baseSeed = baseSeed;
            this.baseName = baseName;
            this.manualTemplate = manualTemplate;
        }
    }

    public interface StatusListener {
        void onStatusUpdate(SimulationSession.SessionStatus status);
    }

    // =====================================================
    // Session Management
    // =====================================================

    public SimulationSession getCurrentSession() {
        return currentSession;
    }

    public SimulationSession.SessionStatus getStatus() {
        if (currentSession == null) {
            return new SimulationSession.SessionStatus(
                    null, null, "NO_SESSION", 0, 0, 0, 0, 0, 1.0, null, 0, 0, 0L,
                    0, 1.0, 3000.0, 0,
                    batchRunning, batchCurrentRun, batchTotalRuns, batchBaseName,
                    queueCurrentIndex, queueTotalJobs, queueCurrentName);
        }
        return currentSession.toStatus(
                batchRunning, batchCurrentRun, batchTotalRuns, batchBaseName,
                queueCurrentIndex, queueTotalJobs, queueCurrentName);
    }

    public boolean isBatchRunning() {
        return batchRunning;
    }

    /**
     * Create and start a new single simulation
     */
    public SimulationSession.SessionStatus startSimulation(SimulationConfig config) {
        synchronized (sessionLock) {
            if (batchRunning || (currentSession != null && currentSession.isRunning())) {
                throw new IllegalStateException("A simulation is already running. Stop it first.");
            }
            batchCurrentRun = 0;
            batchTotalRuns = 0;
            batchBaseName = null;
            queueCurrentIndex = 0;
            queueTotalJobs = 0;
            queueCurrentName = null;

            SimulationSession session = initializeSession(config, config != null ? config.getSeed() : null, scheduledEvents);
            currentSession = session;

            Thread simThread = new Thread(() -> executeSession(session), "SimulationThread-" + session.getSessionId());
            session.setSimulationThread(simThread);
            session.transitionTo(SimulationSession.State.RUNNING);
            simThread.start();

            return getStatus();
        }
    }

    /**
     * Run multiple simulations sequentially for one configuration with automatic _1.._N DB naming
     */
    public SimulationSession.SessionStatus startBatchSimulation(
            SimulationConfig baseConfig, int repeatCount, String seedMode, String baseName) {
        if (repeatCount < 1 || repeatCount > 100) {
            throw new IllegalArgumentException("repeatCount must be between 1 and 100");
        }
        QueueJobSpec singleJob = new QueueJobSpec();
        singleJob.config = baseConfig;
        singleJob.repeatCount = repeatCount;
        singleJob.seedMode = seedMode;
        singleJob.baseName = baseName;

        synchronized (sessionLock) {
            List<SimulationEvent> currentManual = new ArrayList<>();
            for (SimulationEvent ev : scheduledEvents) {
                currentManual.add(ev.cloneFresh());
            }
            return executeJobQueue(Collections.singletonList(singleJob), currentManual);
        }
    }

    /**
     * Run a queue of multiple distinct configurations sequentially, each repeating its own count
     */
    public SimulationSession.SessionStatus startConfigQueue(List<QueueJobSpec> jobs) {
        return executeJobQueue(jobs, null);
    }

    private SimulationSession.SessionStatus executeJobQueue(
            List<QueueJobSpec> rawJobs, List<SimulationEvent> fallbackManualEvents) {
        if (rawJobs == null || rawJobs.isEmpty()) {
            throw new IllegalArgumentException("At least one configuration is required");
        }
        if (rawJobs.size() > 50) {
            throw new IllegalArgumentException("Queue supports up to 50 configurations");
        }

        List<ResolvedQueueJob> resolvedJobs = new ArrayList<>(rawJobs.size());
        String timestampFallback = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"));

        for (int idx = 0; idx < rawJobs.size(); idx++) {
            QueueJobSpec spec = rawJobs.get(idx);
            if (spec == null) {
                throw new IllegalArgumentException("Queue job #" + (idx + 1) + " is null");
            }
            if (spec.repeatCount < 1 || spec.repeatCount > 100) {
                throw new IllegalArgumentException("Repeat count for job #" + (idx + 1) + " must be between 1 and 100");
            }

            SimulationConfig templateConfig;
            try {
                SimulationConfig src = (spec.config != null) ? spec.config : SimulationConfig.fromDefaults();
                templateConfig = configMapper.readValue(configMapper.writeValueAsString(src), SimulationConfig.class);
            } catch (Exception e) {
                throw new RuntimeException("Failed to clone config for job #" + (idx + 1) + ": " + e.getMessage(), e);
            }

            String rawName = (spec.baseName != null && !spec.baseName.isBlank())
                    ? spec.baseName.trim()
                    : templateConfig.getSimulationName();
            if (rawName == null || rawName.isBlank()) {
                rawName = (rawJobs.size() > 1 ? "Queue_" + (idx + 1) + "_" : "BatchSim_") + timestampFallback;
            }
            if (rawName.endsWith(".db")) {
                rawName = rawName.substring(0, rawName.length() - 3);
            }

            String resolvedSeedMode = (spec.seedMode != null && !spec.seedMode.isBlank())
                    ? spec.seedMode.trim().toUpperCase()
                    : "RANDOM_EACH";

            Long explicitSeed = (spec.seed != null && spec.seed != 0L) ? spec.seed : templateConfig.getSeed();
            long baseSeed = (explicitSeed != null && explicitSeed != 0L)
                    ? explicitSeed
                    : ThreadLocalRandom.current().nextLong(1_000_000_000L, 9_999_999_999L);

            List<SimulationEvent> jobManualEvents;
            if (spec.manualEvents != null) {
                jobManualEvents = parseManualEvents(spec.manualEvents);
            } else if (fallbackManualEvents != null) {
                jobManualEvents = new ArrayList<>();
                for (SimulationEvent ev : fallbackManualEvents) {
                    jobManualEvents.add(ev.cloneFresh());
                }
            } else {
                jobManualEvents = Collections.emptyList();
            }

            resolvedJobs.add(new ResolvedQueueJob(
                    templateConfig, spec.repeatCount, resolvedSeedMode, baseSeed, rawName, jobManualEvents));
        }

        synchronized (sessionLock) {
            if (batchRunning || (currentSession != null && currentSession.isRunning())) {
                throw new IllegalStateException("A simulation is already running. Stop it first.");
            }

            ResolvedQueueJob firstJob = resolvedJobs.get(0);
            batchRunning = true;
            batchCancelRequested = false;
            batchCurrentRun = 1;
            batchTotalRuns = firstJob.repeatCount;
            batchBaseName = firstJob.baseName;
            queueCurrentIndex = 1;
            queueTotalJobs = resolvedJobs.size();
            queueCurrentName = firstJob.baseName;

            Thread thread = new Thread(() -> {
                try {
                    for (int j = 0; j < resolvedJobs.size(); j++) {
                        if (batchCancelRequested || Thread.currentThread().isInterrupted()) {
                            break;
                        }
                        ResolvedQueueJob job = resolvedJobs.get(j);
                        final int jobNumber = j + 1;

                        for (int i = 1; i <= job.repeatCount; i++) {
                            if (batchCancelRequested || Thread.currentThread().isInterrupted()) {
                                break;
                            }

                            final int runIdx = i;
                            SimulationSession runSession;
                            synchronized (sessionLock) {
                                if (batchCancelRequested) {
                                    break;
                                }
                                queueCurrentIndex = jobNumber;
                                queueTotalJobs = resolvedJobs.size();
                                queueCurrentName = job.baseName;
                                batchCurrentRun = runIdx;
                                batchTotalRuns = job.repeatCount;
                                batchBaseName = job.baseName;

                                SimulationConfig runConfig = configMapper.readValue(
                                        configMapper.writeValueAsString(job.templateConfig), SimulationConfig.class);
                                runConfig.setSimulationName(job.baseName + "_" + runIdx);

                                long runSeed;
                                if ("FIXED".equals(job.seedMode)) {
                                    runSeed = job.baseSeed;
                                } else if ("INCREMENTAL".equals(job.seedMode)) {
                                    runSeed = job.baseSeed + (runIdx - 1);
                                } else {
                                    runSeed = ThreadLocalRandom.current().nextLong(1_000_000_000L, 9_999_999_999L);
                                }
                                runConfig.setSeed(runSeed);

                                scheduledEvents.clear();
                                PolicyEvent.resetIdGenerator();
                                MarketShockEvent.resetIdGenerator();
                                List<SimulationEvent> runManualEvents = new ArrayList<>();
                                for (SimulationEvent ev : job.manualTemplate) {
                                    SimulationEvent fresh = ev.cloneFresh();
                                    runManualEvents.add(fresh);
                                    scheduledEvents.add(fresh);
                                }

                                runSession = initializeSession(runConfig, runSeed, runManualEvents);
                                currentSession = runSession;
                                runSession.setSimulationThread(Thread.currentThread());
                                runSession.transitionTo(SimulationSession.State.RUNNING);
                                notifyStatusUpdate();
                            }

                            executeSession(runSession);

                            if (batchCancelRequested || runSession.getState() == SimulationSession.State.ERROR) {
                                break;
                            }
                        }

                        if (batchCancelRequested || (currentSession != null && currentSession.getState() == SimulationSession.State.ERROR)) {
                            break;
                        }
                    }
                } catch (Exception e) {
                    e.printStackTrace();
                } finally {
                    batchRunning = false;
                    batchCancelRequested = false;
                    batchThread = null;
                    notifyStatusUpdate();
                }
            }, "SimulationQueueThread-" + firstJob.baseName);

            batchThread = thread;
            thread.start();
            return getStatus();
        }
    }

    private List<SimulationEvent> parseManualEvents(List<Map<String, Object>> rawEvents) {
        List<SimulationEvent> parsed = new ArrayList<>();
        if (rawEvents == null) return parsed;
        for (Map<String, Object> m : rawEvents) {
            if (m == null) continue;
            Object src = m.get("source");
            if (src != null && "SCENARIO".equalsIgnoreCase(String.valueOf(src))) {
                continue;
            }
            int day = m.get("day") instanceof Number n ? n.intValue() : 1;
            String description = m.get("description") != null ? String.valueOf(m.get("description")) : null;
            String cat = m.get("eventCategory") != null ? String.valueOf(m.get("eventCategory"))
                    : (m.get("eventType") != null ? String.valueOf(m.get("eventType")) : "");
            boolean isShock = "SHOCK".equalsIgnoreCase(cat)
                    || "MARKET_SHOCK".equalsIgnoreCase(cat)
                    || m.get("shockType") != null;

            if (isShock) {
                String shockName = m.get("shockType") != null ? String.valueOf(m.get("shockType"))
                        : String.valueOf(m.getOrDefault("subtype", "SENTIMENT_CRASH"));
                MarketShockEvent.ShockType shockType = MarketShockEvent.ShockType.valueOf(shockName);
                double magnitude = m.get("magnitude") instanceof Number n ? n.doubleValue()
                        : (m.get("value") instanceof Number nv ? nv.doubleValue() : 0.25);
                int halfLifeDays = m.get("halfLifeDays") instanceof Number nh ? nh.intValue() : 5;
                String targetSector = m.get("targetSector") != null ? String.valueOf(m.get("targetSector")) : "ALL";
                int targetTraderId = m.get("targetTraderId") instanceof Number nt ? nt.intValue() : -1;
                parsed.add(new MarketShockEvent(day, shockType, magnitude, halfLifeDays, targetSector, targetTraderId, description));
            } else {
                String policyName = m.get("policyType") != null ? String.valueOf(m.get("policyType"))
                        : String.valueOf(m.getOrDefault("subtype", "SETTLEMENT"));
                PolicyEvent.PolicyType policyType = PolicyEvent.PolicyType.valueOf(policyName);
                double value = m.get("value") instanceof Number n ? n.doubleValue()
                        : (m.get("magnitude") instanceof Number nm ? nm.doubleValue() : 0.0);
                parsed.add(new PolicyEvent(day, policyType, value, description));
            }
        }
        return parsed;
    }

    public void clearManualEvents() {
        synchronized (sessionLock) {
            if (batchRunning || (currentSession != null && currentSession.isRunning())) {
                throw new IllegalStateException("Cannot clear events while a simulation is running.");
            }
            scheduledEvents.clear();
            PolicyEvent.resetIdGenerator();
            MarketShockEvent.resetIdGenerator();
        }
    }

    private SimulationSession initializeSession(SimulationConfig config, Long overrideSeed, List<SimulationEvent> manualEventsToBind) {
        long seedVal = (overrideSeed != null && overrideSeed != 0L)
                ? overrideSeed
                : ((config.getSeed() != null && config.getSeed() != 0L) ? config.getSeed() : System.currentTimeMillis());
        SimulationSession session = new SimulationSession(config, seedVal);

        StockMarketSim sim = new StockMarketSim(session.getSeed());
        sim.numStocks = config.getNumStocks();
        sim.simulationDays = config.getSimulationDays();
        sim.setSimulationName(config.getSimulationName());
        sim.setStepsPerDay(config.getStepsPerDay());
        sim.setSocialTopK(config.getSocialTopK());

        MarketScenario scenario = ScenarioRegistry.getScenario(config.getScenarioName());
        sim.setScenario(scenario);
        sim.setSimulationConfig(config);

        if (manualEventsToBind != null) {
            for (SimulationEvent event : manualEventsToBind) {
                sim.registerManualEvent(event);
            }
        }

        session.setSimulation(sim);
        session.setBaseStepDelayMs((int) config.getStepDelay());
        return session;
    }

    private void executeSession(SimulationSession session) {
        StockMarketSim sim = session.getSimulation();
        SimulationConfig config = session.getConfig();

        try {
            sim.start();

            if (sim.dbLogger != null) {
                sim.dbLogger.syncScheduledEvents();
            }

            // Apply initial policy slot from config
            PolicySlot slot = sim.market.policySlot;
            slot.setPriceLimitRatio(config.getPriceLimitRatio());
            slot.setCircuitBreakerThreshold(config.getCircuitBreakerThreshold());
            slot.setMaxLeverageRatio(config.getMaxLeverageRatio());
            slot.setSettlementDays(config.getSettlementDays());

            int totalSteps = config.getSimulationDays() * config.getStepsPerDay();
            long lastNotifyTime = 0;

            while (sim.schedule.getSteps() < totalSteps) {
                // Check pause state
                while (session.isPaused()) {
                    Thread.sleep(100);
                }

                // Check if should stop
                if ((!session.isRunning() && !session.isPaused()) || Thread.currentThread().isInterrupted()) {
                    break;
                }

                // Execute one step
                if (!sim.schedule.step(sim)) {
                    break;
                }

                // Update progress
                int day = sim.market != null ? sim.market.getCurrentDay() : 0;
                int activeAgents = countActiveAgents(sim);
                double index = sim.market != null ? sim.market.marketIndex : 0;

                session.updateProgress(day, sim.schedule.getSteps(), activeAgents, sim.traders.size(), index);

                // Notify listeners (Rate limited to avoid flooding frontend)
                long now = System.currentTimeMillis();
                if (now - lastNotifyTime > 50 || sim.schedule.getSteps() >= totalSteps) {
                    notifyStatusUpdate();
                    lastNotifyTime = now;
                }

                // Speed control delay
                int delay = session.getEffectiveDelay();
                if (delay > 0) {
                    Thread.sleep(delay);
                }
            }

            // Simulation complete
            if (sim.dbLogger != null) {
                sim.dbLogger.close();
            }
            sim.finish();

            session.transitionTo(SimulationSession.State.COMPLETED);

        } catch (InterruptedException e) {
            if (sim.dbLogger != null) {
                sim.dbLogger.close();
            }
            sim.finish();
            session.setError("Simulation interrupted");
        } catch (Exception e) {
            if (sim.dbLogger != null) {
                sim.dbLogger.close();
            }
            sim.finish();
            session.setError(e.getMessage());
            e.printStackTrace();
        } finally {
            notifyStatusUpdate();
        }
    }

    private int countActiveAgents(StockMarketSim sim) {
        int count = 0;
        for (int i = 0; i < sim.traders.size(); i++) {
            Object obj = sim.traders.get(i);
            if (obj instanceof BaseTrader && ((BaseTrader) obj).isActive()) {
                count++;
            }
        }
        return count;
    }

    /**
     * Pause the simulation
     */
    public SimulationSession.SessionStatus pause() {
        if (currentSession != null && currentSession.isRunning()) {
            currentSession.transitionTo(SimulationSession.State.PAUSED);
        }
        return getStatus();
    }

    /**
     * Resume a paused simulation
     */
    public SimulationSession.SessionStatus resume() {
        if (currentSession != null && currentSession.isPaused()) {
            currentSession.transitionTo(SimulationSession.State.RUNNING);
        }
        return getStatus();
    }

    /**
     * Stop the simulation (and any active batch loop)
     */
    public SimulationSession.SessionStatus stop() {
        batchCancelRequested = true;
        if (batchThread != null && batchThread.isAlive()) {
            batchThread.interrupt();
        }
        if (currentSession != null) {
            currentSession.interrupt();
            currentSession.transitionTo(SimulationSession.State.COMPLETED);

            StockMarketSim sim = currentSession.getSimulation();
            if (sim != null && sim.dbLogger != null) {
                sim.dbLogger.close();
            }
        }
        return getStatus();
    }

    /**
     * Reset the simulation session
     */
    public SimulationSession.SessionStatus reset() {
        batchCancelRequested = true;
        if (batchThread != null && batchThread.isAlive()) {
            batchThread.interrupt();
        }
        synchronized (sessionLock) {
            if (currentSession != null) {
                if (currentSession.isRunning()) {
                    currentSession.interrupt();
                }
                StockMarketSim sim = currentSession.getSimulation();
                if (sim != null && sim.dbLogger != null) {
                    try {
                        sim.dbLogger.close();
                    } catch (Exception ignored) {}
                }
                currentSession = null;
            }
            batchRunning = false;
            batchCurrentRun = 0;
            batchTotalRuns = 0;
            batchBaseName = null;
            queueCurrentIndex = 0;
            queueTotalJobs = 0;
            queueCurrentName = null;
            scheduledEvents.clear();
            PolicyEvent.resetIdGenerator();
            MarketShockEvent.resetIdGenerator();
            return getStatus();
        }
    }

    /**
     * Set speed multiplier
     */
    public SimulationSession.SessionStatus setSpeed(double multiplier) {
        if (currentSession != null) {
            currentSession.setSpeedMultiplier(multiplier);
        }
        return getStatus();
    }

    // =====================================================
    // Policy Slot Modification API
    // =====================================================

    /**
     * Get current policy slot values
     */
    public Map<String, Object> getCurrentPolicy() {
        Map<String, Object> policy = new LinkedHashMap<>();
        if (currentSession != null && currentSession.getSimulation() != null
                && currentSession.getSimulation().market != null) {
            PolicySlot slot = currentSession.getSimulation().market.policySlot;
            policy.put("priceLimitRatio", slot.getPriceLimitRatio());
            policy.put("circuitBreakerThreshold", slot.getCircuitBreakerThreshold());
            policy.put("maxLeverageRatio", slot.getMaxLeverageRatio());
            policy.put("settlementDays", slot.getSettlementDays());
            policy.put("benchmarkInterestRate", slot.getBenchmarkInterestRate());
            policy.put("requiredReserveRatio", slot.getRequiredReserveRatio());
            policy.put("stampDutyRate", slot.getStampDutyRate());
            policy.put("capitalGainsTaxRate", slot.getCapitalGainsTaxRate());
            policy.put("dividendTaxRate", slot.getDividendTaxRate());
            policy.put("earningsDisclosurePeriodDays", slot.getEarningsDisclosurePeriodDays());
            policy.put("opinionCensorshipDamping", slot.getOpinionCensorshipDamping());
        } else {
            // Defaults
            policy.put("priceLimitRatio", jp.ac.tsukuba.eclab.assetmarketsimulation.Config.POLICY_PRICE_LIMIT_RATIO);
            policy.put("circuitBreakerThreshold", jp.ac.tsukuba.eclab.assetmarketsimulation.Config.POLICY_CIRCUIT_BREAKER_THRESHOLD);
            policy.put("maxLeverageRatio", jp.ac.tsukuba.eclab.assetmarketsimulation.Config.POLICY_MAX_LEVERAGE_RATIO);
            policy.put("settlementDays", jp.ac.tsukuba.eclab.assetmarketsimulation.Config.POLICY_SETTLEMENT_DAYS);
            policy.put("benchmarkInterestRate", jp.ac.tsukuba.eclab.assetmarketsimulation.Config.POLICY_BENCHMARK_INTEREST_RATE);
            policy.put("requiredReserveRatio", jp.ac.tsukuba.eclab.assetmarketsimulation.Config.POLICY_REQUIRED_RESERVE_RATIO);
            policy.put("stampDutyRate", jp.ac.tsukuba.eclab.assetmarketsimulation.Config.POLICY_STAMP_DUTY_RATE);
            policy.put("capitalGainsTaxRate", jp.ac.tsukuba.eclab.assetmarketsimulation.Config.POLICY_CAPITAL_GAINS_TAX_RATE);
            policy.put("dividendTaxRate", jp.ac.tsukuba.eclab.assetmarketsimulation.Config.POLICY_DIVIDEND_TAX_RATE);
            policy.put("earningsDisclosurePeriodDays", jp.ac.tsukuba.eclab.assetmarketsimulation.Config.POLICY_EARNINGS_DISCLOSURE_DAYS);
            policy.put("opinionCensorshipDamping", jp.ac.tsukuba.eclab.assetmarketsimulation.Config.POLICY_OPINION_CENSORSHIP_DAMPING);
        }
        return policy;
    }


    // =====================================================
    // Metrics API
    // =====================================================

    public Map<String, Double> getCurrentMetrics() {
        Map<String, Double> metrics = new HashMap<>();
        if (currentSession != null && currentSession.getSimulation() != null) {
            StockMarketSim sim = currentSession.getSimulation();
            if (sim.market != null) {
                metrics.put("marketIndex", sim.market.marketIndex);
                metrics.put("totalMarketCap", sim.market.marketTotalMarketCap);
                metrics.put("turnoverRate", sim.market.marketTurnoverRate);
                metrics.put("circuitBreakerTriggered", sim.market.isCircuitBreakerTriggered() ? 1.0 : 0.0);

                double dayReturn = sim.market.indexOpen > 0 ? (sim.market.marketIndex - sim.market.indexOpen) / sim.market.indexOpen : 0.0;
                double cbThreshold = sim.market.policySlot != null ? sim.market.policySlot.getCircuitBreakerThreshold() : 0.0;
                metrics.put("dayReturn", dayReturn);
                metrics.put("circuitBreakerThreshold", cbThreshold);
            }
            metrics.put("activeAgents", (double) currentSession.getActiveAgents());
            metrics.put("totalAgents", (double) sim.traders.size());
            metrics.put("socialWealthPool", sim.socialWealthPool);
            metrics.put("day", (double) currentSession.getCurrentDay());
            if (sim.leverageService != null) {
                metrics.put("totalMarginCalls", (double) sim.leverageService.getTotalMarginCalls());
                metrics.put("totalForcedLiquidations", (double) sim.leverageService.getTotalForcedLiquidations());
            }
        }
        return metrics;
    }

    // =====================================================
    // Status Listeners
    // =====================================================

    public void addStatusListener(StatusListener listener) {
        statusListeners.add(listener);
    }

    public void removeStatusListener(StatusListener listener) {
        statusListeners.remove(listener);
    }

    private void notifyStatusUpdate() {
        if (currentSession != null) {
            SimulationSession.SessionStatus status = currentSession.toStatus(
                    batchRunning, batchCurrentRun, batchTotalRuns, batchBaseName,
                    queueCurrentIndex, queueTotalJobs, queueCurrentName);
            for (StatusListener listener : statusListeners) {
                try {
                    listener.onStatusUpdate(status);
                } catch (Exception e) {
                    e.printStackTrace();
                }
            }
        }
    }

    // =====================================================
    // Policy Event Injection (Scheduled Events)
    // =====================================================

    /**
     * Inject a policy change event scheduled for a specific day.
     * Uses MASON's schedule to fire the event at the correct simulation step.
     */
    public PolicyEvent injectPolicyEvent(int targetDay, String policyType, double value, String description) {
        PolicyEvent.PolicyType type =
                PolicyEvent.PolicyType.valueOf(policyType);

        PolicyEvent event =
                new PolicyEvent(targetDay, type, value, description);
        scheduledEvents.add(event);

        if (currentSession != null && currentSession.getSimulation() != null) {
            StockMarketSim sim = currentSession.getSimulation();
            sim.registerManualEvent(event);
            if (sim.dbLogger != null) {
                sim.dbLogger.upsertScheduledEvent(event, "MANUAL");
            }
            System.out.println("[INJECT] Policy event scheduled: " + policyType + " -> " + value + " on day " + targetDay);
        } else {
            System.out.println("[INJECT] Policy event pre-scheduled: " + policyType + " -> " + value + " on day " + targetDay);
        }
        return event;
    }

    /**
     * Inject a market shock event scheduled for a specific day.
     */
    public MarketShockEvent injectMarketShock(int targetDay, String shockType, double magnitude,
                                              int halfLifeDays, String targetSector, int targetTraderId, String description) {
        MarketShockEvent.ShockType type =
                MarketShockEvent.ShockType.valueOf(shockType);

        MarketShockEvent event =
                new MarketShockEvent(targetDay, type, magnitude, halfLifeDays, targetSector, targetTraderId, description);
        scheduledEvents.add(event);

        if (currentSession != null && currentSession.getSimulation() != null) {
            StockMarketSim sim = currentSession.getSimulation();
            sim.registerManualEvent(event);
            if (sim.dbLogger != null) {
                sim.dbLogger.upsertScheduledEvent(event, "MANUAL");
            }
            System.out.println("[INJECT] Market shock scheduled: " + shockType + " -> " + magnitude + " on day " + targetDay);
        } else {
            System.out.println("[INJECT] Market shock pre-scheduled: " + shockType + " -> " + magnitude + " on day " + targetDay);
        }
        return event;
    }

    /**
     * Get all scheduled policy and shock events (both scenario built-ins and manual injections) and their execution state
     */
    public List<Map<String, Object>> getScheduledEvents() {
        List<Map<String, Object>> list = new ArrayList<>();
        int currentDay = currentSession != null ? currentSession.getCurrentDay() : 0;
        boolean sessionRunningOrDone = currentSession != null && (currentSession.isRunning() || currentSession.isPaused() || "COMPLETED".equals(currentSession.toStatus().state()));

        if (currentSession != null) {
            StockMarketSim sim = currentSession.getSimulation();
            List<SimulationEvent> activeScenarioEvents = (sim != null) ? sim.getScenarioEvents() : Collections.emptyList();
            if (activeScenarioEvents.isEmpty() && currentSession.getConfig() != null) {
                MarketScenario scenario = ScenarioRegistry.getScenario(currentSession.getConfig().getScenarioName());
                if (scenario != null) {
                    activeScenarioEvents = scenario.createEvents();
                }
            }
            for (SimulationEvent e : activeScenarioEvents) {
                Map<String, Object> map = new LinkedHashMap<>(e.toMap());
                boolean isExec = e.isExecuted() || (sessionRunningOrDone && currentDay > e.getTargetDay());
                map.put("source", "SCENARIO");
                map.put("executed", isExec);
                map.put("status", isExec ? "EXECUTED" : "PENDING");
                list.add(map);
            }
        }

        for (SimulationEvent e : scheduledEvents) {
            Map<String, Object> map = new LinkedHashMap<>(e.toMap());
            boolean isExec = e.isExecuted() || (sessionRunningOrDone && currentDay > e.getTargetDay());
            map.put("source", "MANUAL");
            map.put("executed", isExec);
            map.put("status", isExec ? "EXECUTED" : "PENDING");
            list.add(map);
        }

        list.sort(Comparator.comparingInt(m -> ((Number) m.getOrDefault("day", 0)).intValue()));
        return list;
    }
}

