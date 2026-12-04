package jp.ac.tsukuba.eclab.assetmarketsimulation.scenario;

import java.util.List;

public class LiquidityCrisisAndBailoutScenario implements MarketScenario {
    @Override
    public String getName() {
        return "LiquidityCrisisAndBailoutScenario";
    }

    @Override
    public String getDescription() {
        return "Systemic financial liquidity crisis and policy rescue: finance-sector squeeze, market panic contagion, RRR cut, bailout injection, and stamp duty cut.";
    }

    @Override
    public List<SimulationEvent> createEvents() {
        return List.of(
                new MarketShockEvent(200, MarketShockEvent.ShockType.LIQUIDITY_SQUEEZE, 0.40, 12, "FINANCE", -1,
                        "Finance sector liquidity freeze"),
                new MarketShockEvent(210, MarketShockEvent.ShockType.SENTIMENT_CRASH, 0.30, 8, "ALL", -1,
                        "Cross-market panic contagion"),
                new PolicyEvent(320, PolicyEvent.PolicyType.REQUIRED_RESERVE_RATIO, 0.05,
                        "Cut RRR to 5.0% to release liquidity"),
                new MarketShockEvent(330, MarketShockEvent.ShockType.CAPITAL_INJECTION, 0.35, 1, "ALL", -1,
                        "Central bank / stabilization bailout injection"),
                new PolicyEvent(460, PolicyEvent.PolicyType.STAMP_DUTY, 0.0005,
                        "Halve Stamp Duty to 0.5‰ to boost trading")
        );
    }
}
