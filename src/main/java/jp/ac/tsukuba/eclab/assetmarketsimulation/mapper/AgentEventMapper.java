package jp.ac.tsukuba.eclab.assetmarketsimulation.mapper;

import jp.ac.tsukuba.eclab.assetmarketsimulation.entity.AgentEventEntity;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * MyBatis mapper for per-agent leverage & lifecycle events (`agent_event`).
 */
public interface AgentEventMapper {

    @Insert("INSERT INTO agent_event (day, agent_id, event_type, amount, borrowed_after, " +
            "total_assets, net_equity, margin_ratio, description) " +
            "VALUES (#{day}, #{agentId}, #{eventType}, #{amount}, #{borrowedAfter}, " +
            "#{totalAssets}, #{netEquity}, #{marginRatio}, #{description})")
    void insert(AgentEventEntity entity);

    @Select("SELECT * FROM agent_event WHERE agent_id = #{agentId} ORDER BY day ASC, id ASC")
    List<AgentEventEntity> selectByAgentId(int agentId);

    @Select("SELECT * FROM agent_event WHERE agent_id = #{agentId} AND day <= #{day} ORDER BY day ASC, id ASC")
    List<AgentEventEntity> selectByAgentIdUpToDay(@Param("agentId") int agentId, @Param("day") int day);
}
