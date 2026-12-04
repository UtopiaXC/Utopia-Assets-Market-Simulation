package jp.ac.tsukuba.eclab.assetmarketsimulation.entity;

/**
 * Per-agent leverage and lifecycle event entity stored in SQLite table `agent_event`.
 */
public class AgentEventEntity {
    private Long id;
    private Integer day;
    private Integer agentId;
    private String eventType;
    private Double amount;
    private Double borrowedAfter;
    private Double totalAssets;
    private Double netEquity;
    private Double marginRatio;
    private String description;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Integer getDay() { return day; }
    public void setDay(Integer day) { this.day = day; }
    public Integer getAgentId() { return agentId; }
    public void setAgentId(Integer agentId) { this.agentId = agentId; }
    public String getEventType() { return eventType; }
    public void setEventType(String eventType) { this.eventType = eventType; }
    public Double getAmount() { return amount; }
    public void setAmount(Double amount) { this.amount = amount; }
    public Double getBorrowedAfter() { return borrowedAfter; }
    public void setBorrowedAfter(Double borrowedAfter) { this.borrowedAfter = borrowedAfter; }
    public Double getTotalAssets() { return totalAssets; }
    public void setTotalAssets(Double totalAssets) { this.totalAssets = totalAssets; }
    public Double getNetEquity() { return netEquity; }
    public void setNetEquity(Double netEquity) { this.netEquity = netEquity; }
    public Double getMarginRatio() { return marginRatio; }
    public void setMarginRatio(Double marginRatio) { this.marginRatio = marginRatio; }
    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }
}
