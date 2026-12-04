package jp.ac.tsukuba.eclab.assetmarketsimulation.api;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jp.ac.tsukuba.eclab.assetmarketsimulation.control.SimulationConfig;
import jp.ac.tsukuba.eclab.assetmarketsimulation.control.SimulationService;
import jp.ac.tsukuba.eclab.assetmarketsimulation.control.SimulationSession;
import jp.ac.tsukuba.eclab.assetmarketsimulation.market.Sector;
import jp.ac.tsukuba.eclab.assetmarketsimulation.scenario.PolicyEvent;
import jp.ac.tsukuba.eclab.assetmarketsimulation.scenario.MarketShockEvent;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * REST API for simulation control and policy management
 */
@RestController
@RequestMapping("/api/control")
public class SimulationControlController {

    @Autowired
    private SimulationService simulationService;

    private final ObjectMapper objectMapper = new ObjectMapper();

    // =====================================================
    // Simulation Lifecycle
    // =====================================================

    /**
     * Get current simulation status
     * GET /api/control/status
     */
    @GetMapping("/status")
    public ResponseEntity<SimulationSession.SessionStatus> getStatus() {
        return ResponseEntity.ok(simulationService.getStatus());
    }

    /**
     * Start a new simulation
     * POST /api/control/start
     */
    @PostMapping("/start")
    public ResponseEntity<?> startSimulation(@RequestBody(required = false) SimulationConfig config) {
        try {
            if (config == null) {
                config = SimulationConfig.fromDefaults();
            }
            SimulationSession.SessionStatus status = simulationService.startSimulation(config);
            return ResponseEntity.ok(status);
        } catch (IllegalStateException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        } catch (Exception e) {
            return ResponseEntity.internalServerError().body(Map.of("error", e.getMessage()));
        }
    }

    /**
     * Start a batch / loop simulation run (repeats N times with _1.._N DB naming)
     * POST /api/control/start/batch
     */
    @PostMapping("/start/batch")
    public ResponseEntity<?> startBatchSimulation(@RequestBody Map<String, Object> body) {
        try {
            SimulationConfig config = body.containsKey("config") && body.get("config") != null
                    ? objectMapper.convertValue(body.get("config"), SimulationConfig.class)
                    : SimulationConfig.fromDefaults();
            int repeatCount = body.containsKey("repeatCount") && body.get("repeatCount") != null
                    ? ((Number) body.get("repeatCount")).intValue()
                    : 5;
            String seedMode = body.containsKey("seedMode") && body.get("seedMode") != null
                    ? String.valueOf(body.get("seedMode"))
                    : "RANDOM_EACH";
            String baseName = body.containsKey("baseName") && body.get("baseName") != null
                    ? String.valueOf(body.get("baseName"))
                    : config.getSimulationName();

            SimulationSession.SessionStatus status = simulationService.startBatchSimulation(
                    config, repeatCount, seedMode, baseName);
            return ResponseEntity.ok(status);
        } catch (IllegalArgumentException | IllegalStateException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        } catch (Exception e) {
            return ResponseEntity.internalServerError().body(Map.of("error", e.getMessage()));
        }
    }

    /**
     * Start a sequential queue of distinct simulation configs
     * POST /api/control/start/queue
     */
    @PostMapping("/start/queue")
    public ResponseEntity<?> startConfigQueue(@RequestBody Map<String, Object> body) {
        try {
            Object jobsObj = body.get("jobs");
            List<SimulationService.QueueJobSpec> jobs = objectMapper.convertValue(
                    jobsObj, new TypeReference<List<SimulationService.QueueJobSpec>>() {});
            SimulationSession.SessionStatus status = simulationService.startConfigQueue(jobs);
            return ResponseEntity.ok(status);
        } catch (IllegalArgumentException | IllegalStateException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        } catch (Exception e) {
            return ResponseEntity.internalServerError().body(Map.of("error", e.getMessage()));
        }
    }

    /**
     * Pause simulation
     * POST /api/control/pause
     */
    @PostMapping("/pause")
    public ResponseEntity<SimulationSession.SessionStatus> pause() {
        return ResponseEntity.ok(simulationService.pause());
    }

    /**
     * Resume simulation
     * POST /api/control/resume
     */
    @PostMapping("/resume")
    public ResponseEntity<SimulationSession.SessionStatus> resume() {
        return ResponseEntity.ok(simulationService.resume());
    }

    /**
     * Stop simulation
     * POST /api/control/stop
     */
    @PostMapping("/stop")
    public ResponseEntity<SimulationSession.SessionStatus> stop() {
        return ResponseEntity.ok(simulationService.stop());
    }

    /**
     * Reset simulation session
     * POST /api/control/reset
     */
    @PostMapping("/reset")
    public ResponseEntity<SimulationSession.SessionStatus> reset() {
        return ResponseEntity.ok(simulationService.reset());
    }

    /**
     * Set simulation speed
     * POST /api/control/speed?multiplier=2.0
     */
    @PostMapping("/speed")
    public ResponseEntity<SimulationSession.SessionStatus> setSpeed(
            @RequestParam double multiplier) {
        return ResponseEntity.ok(simulationService.setSpeed(multiplier));
    }

    /**
     * Get default configuration
     * GET /api/control/config/default
     */
    @GetMapping("/config/default")
    public ResponseEntity<SimulationConfig> getDefaultConfig() {
        return ResponseEntity.ok(SimulationConfig.fromDefaults());
    }

    /**
     * Get available sectors
     * GET /api/control/sectors
     */
    @GetMapping("/sectors")
    public ResponseEntity<List<String>> getSectors() {
        List<String> sectors = Arrays.stream(Sector.values())
                .map(Sector::name)
                .collect(Collectors.toList());
        return ResponseEntity.ok(sectors);
    }

    /**
     * Get current metrics
     * GET /api/control/metrics
     */
    @GetMapping("/metrics")
    public ResponseEntity<Map<String, Double>> getMetrics() {
        return ResponseEntity.ok(simulationService.getCurrentMetrics());
    }

    // =====================================================
    // Policy Slot APIs
    // =====================================================

    /**
     * Get current policy slot values
     * GET /api/control/policy
     */
    @GetMapping("/policy")
    public ResponseEntity<Map<String, Object>> getCurrentPolicy() {
        return ResponseEntity.ok(simulationService.getCurrentPolicy());
    }



    /**
     * GET /api/control/events
     * List all scheduled events with execution status
     */
    @GetMapping("/events")
    public ResponseEntity<List<Map<String, Object>>> getScheduledEvents() {
        return ResponseEntity.ok(simulationService.getScheduledEvents());
    }

    @PostMapping("/events/clear")
    public ResponseEntity<?> clearManualEvents() {
        try {
            simulationService.clearManualEvents();
            return ResponseEntity.ok(Map.of("cleared", true));
        } catch (IllegalStateException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    /**
     * Inject a scheduled policy change event.
     * The event will execute at the specified day during simulation.
     * POST /api/control/policy/inject
     *
     * Body: { "day": 100, "policyType": "CIRCUIT_BREAKER", "value": 0.05, "description": "..." }
     * Valid policyTypes: PRICE_LIMIT, CIRCUIT_BREAKER, LEVERAGE, SETTLEMENT
     */
    @PostMapping("/policy/inject")
    public ResponseEntity<?> injectPolicyEvent(@RequestBody Map<String, Object> params) {
        try {
            int day = ((Number) params.get("day")).intValue();
            String policyType = (String) params.get("policyType");
            double value = ((Number) params.get("value")).doubleValue();
            String description = (String) params.getOrDefault("description",
                    "Scheduled policy change: " + policyType + " -> " + value + " on day " + day);

            PolicyEvent event = simulationService.injectPolicyEvent(day, policyType, value, description);
            return ResponseEntity.ok(Map.of(
                    "id", event.getId(),
                    "day", day,
                    "policyType", policyType,
                    "value", value,
                    "injected", true,
                    "status", event.isExecuted() ? "EXECUTED" : "PENDING"
            ));
        } catch (IllegalStateException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", "Invalid policy type: " + e.getMessage()));
        }
    }

    /**
     * Inject a scheduled market shock event.
     * POST /api/control/shock/inject
     *
     * Body: {
     *   "day": 80,
     *   "shockType": "SENTIMENT_CRASH",
     *   "magnitude": 0.25,
     *   "halfLifeDays": 5,
     *   "targetSector": "ALL",
     *   "targetTraderId": -1,
     *   "description": "..."
     * }
     */
    @PostMapping("/shock/inject")
    public ResponseEntity<?> injectMarketShock(@RequestBody Map<String, Object> params) {
        try {
            int day = ((Number) params.get("day")).intValue();
            String shockType = (String) params.get("shockType");
            double magnitude = ((Number) params.get("magnitude")).doubleValue();
            int halfLifeDays = params.containsKey("halfLifeDays") ? ((Number) params.get("halfLifeDays")).intValue() : 5;
            String targetSector = (String) params.getOrDefault("targetSector", "ALL");
            int targetTraderId = params.containsKey("targetTraderId") ? ((Number) params.get("targetTraderId")).intValue() : -1;
            String description = (String) params.getOrDefault("description",
                    "Market shock: " + shockType + " (magnitude=" + magnitude + ", target=" + targetSector + ") on day " + day);

            MarketShockEvent event = simulationService.injectMarketShock(day, shockType, magnitude, halfLifeDays, targetSector, targetTraderId, description);
            return ResponseEntity.ok(Map.of(
                    "id", event.getId(),
                    "day", day,
                    "shockType", shockType,
                    "magnitude", magnitude,
                    "halfLifeDays", halfLifeDays,
                    "targetSector", targetSector,
                    "injected", true,
                    "status", event.isExecuted() ? "EXECUTED" : "PENDING"
            ));
        } catch (IllegalStateException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", "Invalid shock parameter: " + e.getMessage()));
        }
    }
}
