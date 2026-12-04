package jp.ac.tsukuba.eclab.assetmarketsimulation.scenario;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class ScenarioRegistry {

    private static final Map<String, MarketScenario> scenarios = new LinkedHashMap<>();

    static {
        register(new DefaultScenario());
        register(new ChinaCircuitBreakerScenario());
        register(new FomoBubbleAndBurstScenario());
        register(new InstitutionalValueShockScenario());
        register(new LiquidityCrisisAndBailoutScenario());
        register(new RegulatoryPolicyExperimentScenario());
    }

    public static void register(MarketScenario scenario) {
        scenarios.put(scenario.getName(), scenario);
    }

    public static void register(MarketScenario scenario, String description) {
        scenarios.put(scenario.getName(), scenario);
    }

    public static MarketScenario getScenario(String name) {
        return scenarios.getOrDefault(name, new DefaultScenario());
    }

    public static List<ScenarioInfo> listScenarios() {
        List<ScenarioInfo> list = new ArrayList<>();
        for (MarketScenario scenario : scenarios.values()) {
            List<Map<String, Object>> eventMaps = new ArrayList<>();
            for (SimulationEvent event : scenario.createEvents()) {
                Map<String, Object> map = new LinkedHashMap<>(event.toMap());
                map.put("source", "SCENARIO");
                map.put("executed", false);
                map.put("status", "PENDING");
                eventMaps.add(map);
            }
            list.add(new ScenarioInfo(scenario.getName(), scenario.getDescription(), eventMaps));
        }
        return list;
    }

    public static class ScenarioInfo {
        public String name;
        public String description;
        public List<Map<String, Object>> events;

        public ScenarioInfo(String name, String description, List<Map<String, Object>> events) {
            this.name = name;
            this.description = description;
            this.events = events;
        }
    }
}
