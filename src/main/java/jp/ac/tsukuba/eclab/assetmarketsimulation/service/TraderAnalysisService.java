package jp.ac.tsukuba.eclab.assetmarketsimulation.service;

import jp.ac.tsukuba.eclab.assetmarketsimulation.dto.TraderDetailDTO;
import jp.ac.tsukuba.eclab.assetmarketsimulation.dto.TraderDetailDTO.*;
import jp.ac.tsukuba.eclab.assetmarketsimulation.entity.AgentAssetDailyEntity;
import jp.ac.tsukuba.eclab.assetmarketsimulation.entity.AgentEntity;
import jp.ac.tsukuba.eclab.assetmarketsimulation.entity.AgentEventEntity;
import jp.ac.tsukuba.eclab.assetmarketsimulation.entity.HoldingsSnapshotEntity;
import jp.ac.tsukuba.eclab.assetmarketsimulation.entity.StockDailyEntity;
import jp.ac.tsukuba.eclab.assetmarketsimulation.mapper.AgentAssetDailyMapper;
import jp.ac.tsukuba.eclab.assetmarketsimulation.mapper.AgentEventMapper;
import jp.ac.tsukuba.eclab.assetmarketsimulation.mapper.AgentMapper;
import jp.ac.tsukuba.eclab.assetmarketsimulation.mapper.HoldingsMapper;
import jp.ac.tsukuba.eclab.assetmarketsimulation.mapper.StockDailyMapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.ibatis.session.SqlSession;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Trader analysis service - uses MyBatis mappers
 */
@Service
public class TraderAnalysisService {

    @Autowired
    private DatabaseService databaseService;

    private final ObjectMapper jsonMapper = new ObjectMapper();

    public List<TraderSummary> getTraderList(String dbFile, int day) {
        List<TraderSummary> traders = new ArrayList<>();
        try (SqlSession session = databaseService.openSession(dbFile)) {
            AgentAssetDailyMapper mapper = session.getMapper(AgentAssetDailyMapper.class);
            for (AgentAssetDailyEntity e : mapper.selectByDay(day)) {
                double borrowed = e.getBorrowedCash() != null ? e.getBorrowedCash() : 0.0;
                double netEq = e.getNetEquity() != null ? e.getNetEquity()
                        : ((e.getTotalAssets() != null ? e.getTotalAssets() : 0.0) - borrowed);
                traders.add(new TraderSummary(
                        e.getAgentId(),
                        e.getAgentType() != null ? e.getAgentType() : "",
                        e.getIsActive() != null ? e.getIsActive() : false,
                        e.getTotalAssets() != null ? e.getTotalAssets() : 0,
                        e.getPrivateSavings() != null ? e.getPrivateSavings() : 0,
                        e.getCash() != null ? e.getCash() : 0,
                        e.getStockValue() != null ? e.getStockValue() : 0,
                        borrowed,
                        netEq,
                        e.getMarginRatio() != null ? e.getMarginRatio() : 0.0));
            }
        }
        return traders;
    }

    public TraderDetailDTO getTraderDetail(String dbFile, int traderId, int day) {
        TraderDetailDTO result = new TraderDetailDTO();
        result.traderId = traderId;

        try (SqlSession session = databaseService.openSession(dbFile)) {
            AgentMapper agentMapper = session.getMapper(AgentMapper.class);
            AgentAssetDailyMapper assetMapper = session.getMapper(AgentAssetDailyMapper.class);

            // Get static agent info
            AgentEntity agent = agentMapper.selectById(traderId);
            if (agent != null) {
                result.traderType = agent.getAgentType();
            }

            // Get history
            List<AgentAssetDailyEntity> history = assetMapper.selectByAgentId(traderId);
            result.history = new ArrayList<>();
            for (AgentAssetDailyEntity e : history) {
                result.history.add(toDayData(e));
            }

            // Current day status
            AgentAssetDailyEntity current = assetMapper.selectByAgentIdAndDay(traderId, day);
            if (current != null) {
                result.isActive = current.getIsActive() != null ? current.getIsActive() : false;
            }

            // Get current metrics
            result.currentMetrics = getCurrentMetrics(traderId, day, result.history);

            // Get holdings from snapshot
            result.holdings = getHoldings(session, traderId, day);

            // Get leverage & lifecycle events (tolerant for legacy DBs without agent_event table)
            result.events = loadAgentEvents(session, traderId);
            result.lifecycleSummary = buildLifecycleSummary(result.events, result.history, result.currentMetrics);
        }
        return result;
    }

    public List<TraderDayData> getTraderHistoryOnly(String dbFile, int traderId) {
        try (SqlSession session = databaseService.openSession(dbFile)) {
            AgentAssetDailyMapper assetMapper = session.getMapper(AgentAssetDailyMapper.class);
            List<AgentAssetDailyEntity> history = assetMapper.selectByAgentId(traderId);
            List<TraderDayData> list = new ArrayList<>(history.size());
            for (AgentAssetDailyEntity e : history) {
                list.add(toDayData(e));
            }
            return list;
        }
    }

    private TraderDayData toDayData(AgentAssetDailyEntity e) {
        TraderDayData data = new TraderDayData();
        data.day = e.getDay();
        data.totalAssets = e.getTotalAssets() != null ? e.getTotalAssets() : 0;
        data.privateSavings = e.getPrivateSavings() != null ? e.getPrivateSavings() : 0;
        data.cash = e.getCash() != null ? e.getCash() : 0;
        data.reservedCash = e.getReservedCash() != null ? e.getReservedCash() : 0;
        data.stockValue = e.getStockValue() != null ? e.getStockValue() : 0;
        data.riskTolerance = e.getRiskTolerance() != null ? e.getRiskTolerance() : 0;
        data.borrowedCash = e.getBorrowedCash() != null ? e.getBorrowedCash() : 0;
        if (e.getNetEquity() != null && (e.getNetEquity() != 0 || data.borrowedCash > 0 || data.totalAssets == 0)) {
            data.netEquity = e.getNetEquity();
        } else {
            data.netEquity = data.totalAssets - data.borrowedCash;
        }
        data.marginRatio = e.getMarginRatio() != null ? e.getMarginRatio() : 0;
        data.isActive = e.getIsActive() != null ? e.getIsActive() : false;
        return data;
    }

    private TraderMetrics getCurrentMetrics(int traderId, int day, List<TraderDayData> history) {
        TraderDayData current = null;
        TraderDayData previous = null;
        for (TraderDayData data : history) {
            if (data.day == day) current = data;
            else if (data.day == day - 1) previous = data;
        }
        if (current == null) return null;

        double dailyPnl = previous != null ? current.totalAssets - previous.totalAssets : 0;
        return new TraderMetrics(current.totalAssets, dailyPnl, current.privateSavings,
                current.cash, current.reservedCash, current.stockValue, current.riskTolerance,
                current.borrowedCash, current.netEquity, current.marginRatio);
    }

    private List<AgentEvent> loadAgentEvents(SqlSession session, int traderId) {
        List<AgentEvent> list = new ArrayList<>();
        try {
            AgentEventMapper eventMapper = session.getMapper(AgentEventMapper.class);
            for (AgentEventEntity e : eventMapper.selectByAgentId(traderId)) {
                AgentEvent dto = new AgentEvent();
                dto.id = e.getId() != null ? e.getId() : 0L;
                dto.day = e.getDay() != null ? e.getDay() : 0;
                dto.eventType = e.getEventType();
                dto.amount = e.getAmount() != null ? e.getAmount() : 0.0;
                dto.borrowedAfter = e.getBorrowedAfter() != null ? e.getBorrowedAfter() : 0.0;
                dto.totalAssets = e.getTotalAssets() != null ? e.getTotalAssets() : 0.0;
                dto.netEquity = e.getNetEquity() != null ? e.getNetEquity() : 0.0;
                dto.marginRatio = e.getMarginRatio() != null ? e.getMarginRatio() : 0.0;
                dto.description = e.getDescription();
                list.add(dto);
            }
        } catch (Exception ignored) {
            // Legacy DB without agent_event table
        }
        return list;
    }

    private LifecycleSummary buildLifecycleSummary(List<AgentEvent> events, List<TraderDayData> history, TraderMetrics current) {
        LifecycleSummary summary = new LifecycleSummary();
        for (AgentEvent ev : events) {
            if (ev.eventType == null) continue;
            switch (ev.eventType) {
                case "BORROW" -> {
                    summary.borrowCount++;
                    summary.totalBorrowedAmount += ev.amount;
                    if (summary.firstBorrowDay == null) summary.firstBorrowDay = ev.day;
                }
                case "REPAY" -> {
                    summary.repayCount++;
                    summary.totalRepaidAmount += ev.amount;
                    if (summary.firstRepayDay == null) summary.firstRepayDay = ev.day;
                }
                case "MARGIN_CALL" -> {
                    summary.marginCallCount++;
                    if (summary.firstMarginCallDay == null) summary.firstMarginCallDay = ev.day;
                }
                case "FORCED_LIQUIDATION" -> {
                    summary.forcedLiquidationCount++;
                    if (summary.firstForcedLiquidationDay == null) summary.firstForcedLiquidationDay = ev.day;
                }
                case "BANKRUPTCY" -> {
                    summary.bankrupted = true;
                    if (summary.bankruptcyDay == null) summary.bankruptcyDay = ev.day;
                }
                default -> {}
            }
        }
        // Fallback bankruptcy inference from daily active flag if no BANKRUPTCY row (e.g., legacy DB)
        if (!summary.bankrupted && history != null && !history.isEmpty()) {
            boolean sawActive = false;
            for (TraderDayData d : history) {
                if (d.isActive) {
                    sawActive = true;
                } else if (sawActive) {
                    summary.bankrupted = true;
                    summary.bankruptcyDay = d.day;
                    break;
                }
            }
        }
        if (current != null) {
            summary.currentBorrowedCash = current.borrowedCash;
            summary.currentNetEquity = current.netEquity;
            summary.currentMarginRatio = current.marginRatio;
        }
        return summary;
    }

    private List<Holding> getHoldings(SqlSession session, int traderId, int day) {
        List<Holding> holdings = new ArrayList<>();
        try {
            HoldingsMapper holdingsMapper = session.getMapper(HoldingsMapper.class);
            StockDailyMapper stockDailyMapper = session.getMapper(StockDailyMapper.class);

            HoldingsSnapshotEntity snapshot = holdingsMapper.selectLatestSnapshot(traderId, day);
            if (snapshot == null) return holdings;

            Map<String, Double> holdingsMap = jsonMapper.readValue(
                    snapshot.getHoldingsJson(), new TypeReference<Map<String, Double>>() {});

            for (Map.Entry<String, Double> entry : holdingsMap.entrySet()) {
                int stockId = Integer.parseInt(entry.getKey());
                double quantity = entry.getValue();

                StockDailyEntity stockDaily = stockDailyMapper.selectByStockIdAndDay(stockId, day);
                double price = stockDaily != null ? stockDaily.getClose() : 0;

                holdings.add(new Holding(
                        stockDaily != null && stockDaily.getStockCode() != null ?
                                stockDaily.getStockCode() : entry.getKey(),
                        quantity, price, quantity * price));
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
        return holdings;
    }

    /**
     * Trader summary DTO for list view
     */
    public static class TraderSummary {
        public int traderId;
        public String traderType;
        public boolean isActive;
        public double totalAssets;
        public double privateSavings;
        public double cash;
        public double stockValue;
        public double borrowedCash;
        public double netEquity;
        public double marginRatio;

        public TraderSummary(int traderId, String traderType, boolean isActive,
                double totalAssets, double privateSavings, double cash, double stockValue,
                double borrowedCash, double netEquity, double marginRatio) {
            this.traderId = traderId;
            this.traderType = traderType;
            this.isActive = isActive;
            this.totalAssets = totalAssets;
            this.privateSavings = privateSavings;
            this.cash = cash;
            this.stockValue = stockValue;
            this.borrowedCash = borrowedCash;
            this.netEquity = netEquity;
            this.marginRatio = marginRatio;
        }
    }
}
