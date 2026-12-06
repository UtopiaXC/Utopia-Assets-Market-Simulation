package jp.ac.tsukuba.eclab.assetmarketsimulation.mapper;

import jp.ac.tsukuba.eclab.assetmarketsimulation.entity.SimulationMeta;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

public interface SimulationMetaMapper {

    @Insert("INSERT INTO simulation_meta (seed, start_time, scenario_name, num_stocks, num_agents, simulation_days, steps_per_day, config_json) " +
            "VALUES (#{seed}, #{startTime}, #{scenarioName}, #{numStocks}, #{numAgents}, #{simulationDays}, #{stepsPerDay}, #{configJson})")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    void insert(SimulationMeta meta);

    @Update("UPDATE simulation_meta SET " +
            "end_time = #{endTime}, " +
            "duration_ms = #{durationMs}, " +
            "process_cpu_time_ms = #{processCpuTimeMs}, " +
            "peak_cpu_load = #{peakCpuLoad}, " +
            "avg_cpu_load = #{avgCpuLoad}, " +
            "peak_heap_memory_mb = #{peakHeapMemoryMb}, " +
            "peak_process_memory_mb = #{peakProcessMemoryMb}, " +
            "available_processors = #{availableProcessors} " +
            "WHERE id = #{id}")
    void updateTelemetry(SimulationMeta meta);

    @Select("SELECT * FROM simulation_meta WHERE id = #{id}")
    SimulationMeta selectById(int id);

    @Select("SELECT * FROM simulation_meta LIMIT 1")
    SimulationMeta selectFirst();
}
