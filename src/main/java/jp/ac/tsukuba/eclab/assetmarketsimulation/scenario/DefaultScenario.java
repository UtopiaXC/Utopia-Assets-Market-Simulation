package jp.ac.tsukuba.eclab.assetmarketsimulation.scenario;

import java.util.Collections;
import java.util.List;

public class DefaultScenario implements MarketScenario {
    @Override
    public String getName() {
        return "DefaultScenario";
    }

    @Override
    public String getDescription() {
        return "Endogenous baseline market with constant policy parameters and no external shocks.";
    }

    @Override
    public List<SimulationEvent> createEvents() {
        return Collections.emptyList();
    }
}
