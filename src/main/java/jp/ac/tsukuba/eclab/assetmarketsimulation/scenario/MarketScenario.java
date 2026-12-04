package jp.ac.tsukuba.eclab.assetmarketsimulation.scenario;

import jp.ac.tsukuba.eclab.assetmarketsimulation.Config;
import jp.ac.tsukuba.eclab.assetmarketsimulation.StockMarketSim;

import java.util.List;

/**
 * 市场剧本接口
 * 定义一组宏观政策干预与外生市场冲击事件，并统一注入 MASON 调度器。
 */
public interface MarketScenario {

    /**
     * 获取剧本名称
     */
    String getName();

    /**
     * 获取剧本说明
     */
    String getDescription();

    /**
     * 构建该剧本包含的事件清单（用于应用调度与前端预览）
     */
    List<SimulationEvent> createEvents();

    /**
     * 将剧本事件注册到模拟器（由固定挂载的 ScheduledEventDispatcher 统一按目标交易日触发）
     */
    default void apply(StockMarketSim sim) {
        System.out.println("Applying scenario: " + getName());
        for (SimulationEvent event : createEvents()) {
            sim.registerScenarioEvent(event);
        }
    }
}
