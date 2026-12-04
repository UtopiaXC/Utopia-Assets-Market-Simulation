package jp.ac.tsukuba.eclab.assetmarketsimulation.scenario;

import java.util.List;

public class FomoBubbleAndBurstScenario implements MarketScenario {
    @Override
    public String getName() {
        return "FomoBubbleAndBurstScenario";
    }

    @Override
    public String getDescription() {
        return "Leveraged FOMO mania and deleveraging crash: loose credit & capital inflows fuel a bubble, followed by a leverage crackdown and liquidity squeeze.";
    }

    @Override
    public List<SimulationEvent> createEvents() {
        return List.of(
                new PolicyEvent(200, PolicyEvent.PolicyType.LEVERAGE, 4.0,
                        "Relax Max Leverage to 4.0x"),
                new PolicyEvent(210, PolicyEvent.PolicyType.BENCHMARK_RATE, 0.015,
                        "Cut Benchmark Interest Rate to 1.5%"),
                new MarketShockEvent(310, MarketShockEvent.ShockType.CAPITAL_INJECTION, 0.25, 1, "ALL", -1,
                        "Speculative capital inflow fueling FOMO rally"),
                new PolicyEvent(450, PolicyEvent.PolicyType.LEVERAGE, 1.5,
                        "Regulatory Deleveraging: Cut Max Leverage to 1.5x"),
                new MarketShockEvent(460, MarketShockEvent.ShockType.LIQUIDITY_SQUEEZE, 0.30, 10, "ALL", -1,
                        "Margin squeeze and forced liquidation cascade")
        );
    }
}
