package jp.ac.tsukuba.eclab.assetmarketsimulation.api;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jp.ac.tsukuba.eclab.assetmarketsimulation.entity.EventLogEntity;
import jp.ac.tsukuba.eclab.assetmarketsimulation.entity.SimulationMeta;
import jp.ac.tsukuba.eclab.assetmarketsimulation.mapper.EventLogMapper;
import jp.ac.tsukuba.eclab.assetmarketsimulation.mapper.SimulationMetaMapper;
import jp.ac.tsukuba.eclab.assetmarketsimulation.service.DatabaseService;
import jp.ac.tsukuba.eclab.assetmarketsimulation.service.DatabaseService.SimulationFile;
import org.apache.ibatis.session.SqlSession;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.io.File;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * REST API for simulation management
 */
@RestController
@RequestMapping("/api/simulations")
public class SimulationController {

    @Autowired
    private DatabaseService databaseService;

    private final ObjectMapper objectMapper = new ObjectMapper();

    /**
     * List all available simulation result files
     * GET /api/simulations
     */
    @GetMapping
    public ResponseEntity<List<SimulationFile>> listSimulations() {
        List<SimulationFile> simulations = databaseService.listSimulations();
        return ResponseEntity.ok(simulations);
    }

    /**
     * Get simulation metadata, saved run configuration, and scheduled/executed events
     * GET /api/simulations/{fileName}/info
     */
    @GetMapping("/{fileName}/info")
    public ResponseEntity<Map<String, Object>> getSimulationInfo(@PathVariable String fileName) {
        try {
            String decodedName = URLDecoder.decode(fileName, StandardCharsets.UTF_8);
            SimulationFile file = databaseService.listSimulations().stream()
                    .filter(f -> f.name.equals(decodedName))
                    .findFirst()
                    .orElse(null);

            if (file == null) {
                return ResponseEntity.notFound().build();
            }

            Map<String, Object> result = new LinkedHashMap<>();
            result.put("name", file.name);
            result.put("path", file.path);
            result.put("lastModified", file.lastModified);
            result.put("size", file.size);
            result.put("days", file.days);

            Map<String, Object> metaMap = null;
            Map<String, Object> configMap = null;
            List<Map<String, Object>> eventsList = new ArrayList<>();
            List<Map<String, Object>> executedEventsList = new ArrayList<>();

            try (SqlSession session = databaseService.openSession(decodedName)) {
                try {
                    SimulationMeta meta = session.getMapper(SimulationMetaMapper.class).selectFirst();
                    if (meta != null) {
                        metaMap = new LinkedHashMap<>();
                        metaMap.put("id", meta.getId());
                        metaMap.put("seed", meta.getSeed());
                        metaMap.put("startTime", meta.getStartTime());
                        metaMap.put("scenarioName", meta.getScenarioName());
                        metaMap.put("numStocks", meta.getNumStocks());
                        metaMap.put("numAgents", meta.getNumAgents());
                        metaMap.put("simulationDays", meta.getSimulationDays());
                        metaMap.put("stepsPerDay", meta.getStepsPerDay());
                        metaMap.put("endTime", meta.getEndTime());
                        metaMap.put("durationMs", meta.getDurationMs());
                        metaMap.put("processCpuTimeMs", meta.getProcessCpuTimeMs());
                        metaMap.put("peakCpuLoad", meta.getPeakCpuLoad());
                        metaMap.put("avgCpuLoad", meta.getAvgCpuLoad());
                        metaMap.put("peakHeapMemoryMb", meta.getPeakHeapMemoryMb());
                        metaMap.put("peakProcessMemoryMb", meta.getPeakProcessMemoryMb());
                        metaMap.put("availableProcessors", meta.getAvailableProcessors());

                        if (meta.getConfigJson() != null && !meta.getConfigJson().isBlank()) {
                            try {
                                configMap = objectMapper.readValue(
                                        meta.getConfigJson(),
                                        new TypeReference<LinkedHashMap<String, Object>>() {});
                            } catch (Exception ignored) {}
                        }
                    }
                } catch (Exception ignored) {}

                try {
                    List<EventLogEntity> rawEvents = session.getMapper(EventLogMapper.class).selectAll();
                    if (rawEvents != null) {
                        for (EventLogEntity entity : rawEvents) {
                            Map<String, Object> ev = new LinkedHashMap<>();
                            ev.put("eventId", entity.getEventId());
                            ev.put("day", entity.getDay());
                            ev.put("eventType", entity.getEventType());
                            ev.put("source", entity.getSource() != null ? entity.getSource() : "SYSTEM");
                            ev.put("description", entity.getDescription());

                            if (entity.getParametersJson() != null && !entity.getParametersJson().isBlank()) {
                                try {
                                    Map<String, Object> parsed = objectMapper.readValue(
                                            entity.getParametersJson(),
                                            new TypeReference<LinkedHashMap<String, Object>>() {});
                                    for (Map.Entry<String, Object> entry : parsed.entrySet()) {
                                        if ("day".equals(entry.getKey()) && ev.get("day") != null) continue;
                                        ev.putIfAbsent(entry.getKey(), entry.getValue());
                                    }
                                    if (parsed.containsKey("executed")) {
                                        ev.put("executed", parsed.get("executed"));
                                    }
                                    if (parsed.containsKey("status")) {
                                        ev.put("status", parsed.get("status"));
                                    }
                                    if (parsed.containsKey("eventCategory")) {
                                        ev.put("eventCategory", parsed.get("eventCategory"));
                                    }
                                    if (parsed.containsKey("source") && entity.getSource() == null) {
                                        ev.put("source", parsed.get("source"));
                                    }
                                } catch (Exception ignored) {}
                            }

                            if (!ev.containsKey("eventCategory")) {
                                String rawType = entity.getEventType();
                                if ("POLICY_CHANGE".equals(rawType) || "POLICY".equals(rawType)) {
                                    ev.put("eventCategory", "POLICY");
                                } else if ("MARKET_SHOCK".equals(rawType) || "SHOCK".equals(rawType)) {
                                    ev.put("eventCategory", "SHOCK");
                                } else if ("CIRCUIT_BREAKER".equals(rawType)) {
                                    ev.put("eventCategory", "CIRCUIT_BREAKER");
                                } else {
                                    ev.put("eventCategory", rawType != null ? rawType : "OTHER");
                                }
                            }

                            boolean isExecuted = true;
                            Object execObj = ev.get("executed");
                            if (execObj instanceof Boolean b) {
                                isExecuted = b;
                            } else if (execObj != null) {
                                isExecuted = Boolean.parseBoolean(String.valueOf(execObj));
                            }
                            ev.put("executed", isExecuted);
                            ev.putIfAbsent("status", isExecuted ? "EXECUTED" : "PENDING");

                            eventsList.add(ev);
                            if (isExecuted) {
                                executedEventsList.add(ev);
                            }
                        }
                    }
                } catch (Exception ignored) {}
            } catch (Exception ignored) {}

            eventsList.sort(Comparator.comparingInt(m -> ((Number) m.getOrDefault("day", 0)).intValue()));
            executedEventsList.sort(Comparator.comparingInt(m -> ((Number) m.getOrDefault("day", 0)).intValue()));

            result.put("meta", metaMap);
            result.put("config", configMap);
            result.put("events", eventsList);
            result.put("executedEvents", executedEventsList);

            return ResponseEntity.ok(result);
        } catch (Exception e) {
            return ResponseEntity.internalServerError().body(Map.of("error", e.getMessage()));
        }
    }

    /**
     * Rename a simulation result file
     * POST /api/simulations/{fileName}/rename
     */
    @PostMapping("/{fileName}/rename")
    public ResponseEntity<Map<String, Object>> renameSimulation(
            @PathVariable String fileName,
            @RequestBody Map<String, String> body) {
        try {
            String decodedName = URLDecoder.decode(fileName, StandardCharsets.UTF_8);
            String newName = body.get("newName");

            if (newName == null || newName.trim().isEmpty()) {
                return ResponseEntity.badRequest().body(Map.of("error", "New name is required"));
            }

            // Ensure .db extension
            if (!newName.endsWith(".db")) {
                newName = newName + ".db";
            }

            SimulationFile file = databaseService.listSimulations().stream()
                    .filter(f -> f.name.equals(decodedName))
                    .findFirst()
                    .orElse(null);

            if (file == null) {
                return ResponseEntity.notFound().build();
            }

            File oldFile = new File(file.path);
            File newFile = new File(oldFile.getParent(), newName);

            if (newFile.exists()) {
                return ResponseEntity.badRequest().body(Map.of("error", "A file with that name already exists"));
            }

            boolean success = oldFile.renameTo(newFile);
            if (success) {
                return ResponseEntity.ok(Map.of("success", true, "newName", newName));
            } else {
                return ResponseEntity.internalServerError().body(Map.of("error", "Failed to rename file"));
            }
        } catch (Exception e) {
            return ResponseEntity.internalServerError().body(Map.of("error", e.getMessage()));
        }
    }

    /**
     * Delete a simulation result file
     * DELETE /api/simulations/{fileName}
     */
    @DeleteMapping("/{fileName}")
    public ResponseEntity<Map<String, Object>> deleteSimulation(@PathVariable String fileName) {
        try {
            String decodedName = URLDecoder.decode(fileName, StandardCharsets.UTF_8);

            SimulationFile file = databaseService.listSimulations().stream()
                    .filter(f -> f.name.equals(decodedName))
                    .findFirst()
                    .orElse(null);

            if (file == null) {
                return ResponseEntity.notFound().build();
            }

            File dbFile = new File(file.path);
            boolean success = dbFile.delete();

            if (success) {
                return ResponseEntity.ok(Map.of("success", true));
            } else {
                return ResponseEntity.internalServerError().body(Map.of("error", "Failed to delete file"));
            }
        } catch (Exception e) {
            return ResponseEntity.internalServerError().body(Map.of("error", e.getMessage()));
        }
    }
}
