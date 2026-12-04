package jp.ac.tsukuba.eclab.assetmarketsimulation.scenario;

import java.util.List;

public class InstitutionalValueShockScenario implements MarketScenario {
    @Override
    public String getName() {
        return "InstitutionalValueShockScenario";
    }

    @Override
    public String getDescription() {
        return "Developed institutional market stress test: sector earnings downgrade, rate hike cycle, T+0 transition, and monetary easing.";
    }

    @Override
    public List<SimulationEvent> createEvents() {
        return List.of(
                new MarketShockEvent(200, MarketShockEvent.ShockType.RATING_DOWNGRADE, 0.35, 20, "TECH", -1,
                        "Tech sector earnings & growth downgrade"),
                new PolicyEvent(310, PolicyEvent.PolicyType.BENCHMARK_RATE, 0.05,
                        "Rate Hike Cycle: Raise Benchmark Rate to 5.0%"),
                new PolicyEvent(420, PolicyEvent.PolicyType.SETTLEMENT, 0,
                        "Switch Settlement to T+0"),
                new PolicyEvent(520, PolicyEvent.PolicyType.BENCHMARK_RATE, 0.025,
                        "Monetary Easing: Cut Benchmark Rate to 2.5%")
        );
    }
}
