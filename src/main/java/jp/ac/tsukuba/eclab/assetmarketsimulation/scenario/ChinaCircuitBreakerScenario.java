package jp.ac.tsukuba.eclab.assetmarketsimulation.scenario;

import java.util.List;

public class ChinaCircuitBreakerScenario implements MarketScenario {
    @Override
    public String getName() {
        return "ChinaCircuitBreakerScenario";
    }

    @Override
    public String getDescription() {
        return "Replicates the 2016 China circuit breaker crisis: 5% breaker activation, panic crash, emergency suspension, bailout injection, and deleveraging.";
    }

    @Override
    public List<SimulationEvent> createEvents() {
        return List.of(
                new PolicyEvent(200, PolicyEvent.PolicyType.CIRCUIT_BREAKER, 0.05,
                        "Enable 5% Circuit Breaker"),
                new MarketShockEvent(210, MarketShockEvent.ShockType.SENTIMENT_CRASH, 0.25, 7, "ALL", -1,
                        "Panic sell-off triggering circuit breaker magnet effect"),
                new PolicyEvent(220, PolicyEvent.PolicyType.CIRCUIT_BREAKER, 1.0,
                        "Emergency Suspend Circuit Breaker"),
                new MarketShockEvent(350, MarketShockEvent.ShockType.CAPITAL_INJECTION, 0.20, 1, "ALL", -1,
                        "Stabilization fund liquidity injection"),
                new PolicyEvent(480, PolicyEvent.PolicyType.LEVERAGE, 1.5,
                        "Tighten Max Leverage to 1.5x")
        );
    }
}
