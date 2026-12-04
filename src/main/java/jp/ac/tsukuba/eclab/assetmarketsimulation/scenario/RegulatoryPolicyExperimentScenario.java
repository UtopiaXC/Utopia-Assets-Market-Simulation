package jp.ac.tsukuba.eclab.assetmarketsimulation.scenario;

import java.util.List;

public class RegulatoryPolicyExperimentScenario implements MarketScenario {
    @Override
    public String getName() {
        return "RegulatoryPolicyExperimentScenario";
    }

    @Override
    public String getDescription() {
        return "Microstructure & sentiment-control experiment: T+0 vs T+2 settlement switching and social-network opinion censorship under crash stress.";
    }

    @Override
    public List<SimulationEvent> createEvents() {
        return List.of(
                new PolicyEvent(200, PolicyEvent.PolicyType.SETTLEMENT, 0,
                        "Enable T+0 Settlement"),
                new PolicyEvent(300, PolicyEvent.PolicyType.OPINION_CENSORSHIP, 0.60,
                        "Enable Social Opinion Censorship (0.60 damping)"),
                new MarketShockEvent(310, MarketShockEvent.ShockType.SENTIMENT_CRASH, 0.30, 6, "ALL", -1,
                        "Sentiment crash test under opinion damping"),
                new PolicyEvent(440, PolicyEvent.PolicyType.SETTLEMENT, 2,
                        "Tighten Settlement to T+2"),
                new PolicyEvent(520, PolicyEvent.PolicyType.OPINION_CENSORSHIP, 0.0,
                        "Lift Opinion Censorship Damping")
        );
    }
}
