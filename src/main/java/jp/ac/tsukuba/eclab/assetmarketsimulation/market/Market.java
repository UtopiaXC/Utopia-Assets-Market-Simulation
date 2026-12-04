package jp.ac.tsukuba.eclab.assetmarketsimulation.market;

import sim.engine.SimState;
import sim.engine.Steppable;
import sim.util.Bag;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Comparator;

import jp.ac.tsukuba.eclab.assetmarketsimulation.Config;
import jp.ac.tsukuba.eclab.assetmarketsimulation.StockMarketSim;
import jp.ac.tsukuba.eclab.assetmarketsimulation.data.SimulationDataLogger;
import jp.ac.tsukuba.eclab.assetmarketsimulation.scenario.PolicySlot;
import jp.ac.tsukuba.eclab.assetmarketsimulation.scenario.ShockManager;
import jp.ac.tsukuba.eclab.assetmarketsimulation.trade.trader.BaseTrader;

public class Market implements Steppable {

    private class Order {
        BaseTrader trader;
        Stock stock;
        double quantity;
        double price; // Limit Price
        long timestamp;
        final long sequenceId;

        Order(BaseTrader trader, Stock stock, double quantity, double price, long timestamp, long sequenceId) {
            this.trader = trader;
            this.stock = stock;
            this.quantity = quantity;
            this.price = price;
            this.timestamp = timestamp;
            this.sequenceId = sequenceId;
        }
    }

    private class OrderBook {
        PriorityQueue<Order> buyOrders = new PriorityQueue<>(
                Comparator.comparingDouble((Order o) -> o.price).reversed()
                        .thenComparingLong(o -> o.timestamp)
                        .thenComparingLong(o -> o.sequenceId));
        PriorityQueue<Order> sellOrders = new PriorityQueue<>(
                Comparator.comparingDouble((Order o) -> o.price)
                        .thenComparingLong(o -> o.timestamp)
                        .thenComparingLong(o -> o.sequenceId));
    }

    private Map<Stock, OrderBook> allOrderBooks;
    private Map<Stock, ArrayList<Double>> priceHistories;
    private long nextOrderSequence = 0L;

    // 市场指数历史，用于计算 FOMO 和趋势
    private ArrayList<Double> marketIndexHistory = new ArrayList<>();

    private long currentStep = 0;

    public final int STEPS_PER_DAY;
    public final int LUNCH_BREAK_START;
    public final int LUNCH_BREAK_END;
    public final int STEPS_PER_QUARTER;
    public final double INDEX_BASE;

    public double marketIndex = 3000.0;
    public double indexOpen = 3000.0;
    public double indexHigh = 3000.0;
    public double indexLow = 3000.0;
    public double totalVolumeThisDay = 0;
    public double totalTurnoverThisDay = 0;
    public double marketTotalMarketCap = 0;
    public double marketAmplitude = 0;
    public double marketTurnoverRate = 0;

    private double initialTotalLiquidMarketCap = 0;

    private StockMarketSim model;

    // 政策插槽
    public PolicySlot policySlot;

    // 市场冲击管理器
    public ShockManager shockManager = new ShockManager();

    // 熔断状态
    private boolean circuitBreakerTriggered = false;

    // 聚簇公共信息流状态
    private double newsVolatilityState = 1.0;
    private double dailyPublicNewsSignal = 0.0;

    // 订单有效期 (3 天)
    private final long ORDER_EXPIRY_STEPS;

    public Market() {
        this(Config.MARKET_STEPS_PER_DAY);
    }

    public Market(int stepsPerDay) {
        this.allOrderBooks = new LinkedHashMap<>();
        this.priceHistories = new LinkedHashMap<>();
        this.marketIndexHistory = new ArrayList<>();
        this.policySlot = new PolicySlot();

        this.STEPS_PER_DAY = stepsPerDay;

        if (stepsPerDay == Config.MARKET_STEPS_PER_DAY) {
            this.LUNCH_BREAK_START = Config.MARKET_LUNCH_BREAK_START;
            this.LUNCH_BREAK_END = Config.MARKET_LUNCH_BREAK_END;
            this.STEPS_PER_QUARTER = Config.MARKET_STEPS_PER_QUARTER;
        } else {
            this.LUNCH_BREAK_START = stepsPerDay;
            this.LUNCH_BREAK_END = stepsPerDay;
            this.STEPS_PER_QUARTER = (int) (Config.MARKET_STEPS_PER_QUARTER
                    * ((double) stepsPerDay / Config.MARKET_STEPS_PER_DAY));
        }

        this.INDEX_BASE = Config.MARKET_INDEX_BASE;
        this.ORDER_EXPIRY_STEPS = (long) 3 * this.STEPS_PER_DAY;
    }

    public void setup(StockMarketSim model) {
        this.model = model;
        this.nextOrderSequence = 0L;
        Bag stocks = model.stocks;
        double totalCap = 0;
        double totalMarketCap = 0;
        for (int i = 0; i < stocks.size(); i++) {
            Stock s = (Stock) stocks.get(i);
            allOrderBooks.put(s, new OrderBook());
            ArrayList<Double> history = new ArrayList<>();
            history.add(s.currentPrice);
            this.priceHistories.put(s, history);
            s.updateDerivedData();
            totalCap += s.liquidMarketCap;
            totalMarketCap += s.totalMarketCap;
        }
        this.initialTotalLiquidMarketCap = (totalCap > 0) ? totalCap : 1.0;
        this.marketTotalMarketCap = totalMarketCap;
        this.marketIndex = INDEX_BASE;
        this.indexOpen = INDEX_BASE;
        this.indexHigh = INDEX_BASE;
        this.indexLow = INDEX_BASE;

        this.marketIndexHistory.add(INDEX_BASE);
        if (this.shockManager != null) {
            this.shockManager.clear();
        }
    }

    public int getCurrentDay() {
        return (int) (currentStep / STEPS_PER_DAY) + 1;
    }

    public boolean isTradingHours() {
        // 熔断时停止交易
        if (circuitBreakerTriggered) return false;

        long stepInDay = currentStep % STEPS_PER_DAY;
        return (stepInDay < LUNCH_BREAK_START) || (stepInDay >= LUNCH_BREAK_END);
    }

    public double getDailyPublicNewsSignal() {
        return dailyPublicNewsSignal;
    }

    public StockMarketSim getModel() {
        return model;
    }

    /**
     * Convenience bridge to record per-agent leverage & lifecycle events when logger is attached.
     */
    public void logAgentEvent(BaseTrader trader, String eventType, double amount, String description) {
        if (model == null || model.dbLogger == null || trader == null) return;
        double totalAssets = trader.portfolio.getTotalAssets();
        double netEquity = trader.portfolio.getNetEquity();
        double mr = (trader.portfolio.borrowedCash > 0) ? trader.portfolio.getMarginRatio() : 0.0;
        model.dbLogger.logAgentEvent(
                getCurrentDay(),
                trader,
                eventType,
                amount,
                trader.portfolio.borrowedCash,
                totalAssets,
                netEquity,
                mr,
                description
        );
    }

    public boolean isCircuitBreakerTriggered() {
        return circuitBreakerTriggered;
    }

    /**
     * 检查熔断条件
     * 基于中国2016年熔断机制: 当日指数跌幅超过阈值时触发
     */
    private void checkCircuitBreaker() {
        if (circuitBreakerTriggered) return;
        if (indexOpen <= 0) return;

        double dayReturn = (marketIndex - indexOpen) / indexOpen;
        double threshold = policySlot.getCircuitBreakerThreshold();

        if (threshold > 0 && Math.abs(dayReturn) >= threshold) {
            circuitBreakerTriggered = true;
            System.out.println(">>> [CIRCUIT BREAKER] TRIGGERED! Index change: " +
                    String.format("%.2f%%", dayReturn * 100) +
                    " (threshold: ±" + String.format("%.2f%%", threshold * 100) + ")");

            // 记录结构化熔断事件
            SimulationDataLogger logger = model.dbLogger;
            if (logger != null) {
                int currentDay = getCurrentDay();
                Map<String, Object> params = new java.util.LinkedHashMap<>();
                params.put("eventCategory", "CIRCUIT_BREAKER");
                params.put("subtype", "CIRCUIT_BREAKER");
                params.put("dayReturn", dayReturn);
                params.put("threshold", threshold);
                params.put("executed", true);
                params.put("status", "EXECUTED");
                logger.logEvent(
                        "SYSTEM_CIRCUIT_BREAKER_D" + currentDay,
                        "CIRCUIT_BREAKER",
                        currentDay,
                        "SYSTEM",
                        params,
                        String.format("Index change %.2f%% exceeded threshold ±%.2f%%",
                                dayReturn * 100, threshold * 100)
                );
            }
        }
    }

    public synchronized boolean submitBuyOrder(BaseTrader trader, Stock stock, double quantity, double price) {
        if (!isTradingHours()) return false;
        if (price > stock.limitUp || price < stock.limitDown) {
            return false;
        }
        OrderBook ob = allOrderBooks.get(stock);
        if (ob != null) {
            ob.buyOrders.add(new Order(trader, stock, quantity, price, currentStep, ++nextOrderSequence));
            return true;
        }
        return false;
    }

    public synchronized boolean submitSellOrder(BaseTrader trader, Stock stock, double quantity, double price) {
        if (!isTradingHours()) return false;
        if (price > stock.limitUp || price < stock.limitDown) {
            return false;
        }
        OrderBook ob = allOrderBooks.get(stock);
        if (ob != null) {
            ob.sellOrders.add(new Order(trader, stock, quantity, price, currentStep, ++nextOrderSequence));
            return true;
        }
        return false;
    }

    public synchronized void cancelTraderOrders(BaseTrader trader) {
        if (trader == null) return;
        for (OrderBook ob : allOrderBooks.values()) {
            ob.buyOrders.removeIf(order -> order.trader == trader);
            ob.sellOrders.removeIf(order -> order.trader == trader);
        }
    }

    /**
     * 当日有效委托（Day Order）：收盘清理所有未成交买单与卖单，并解冻对应冻结资金
     */
    public synchronized void cancelAllUnfilledOrders() {
        for (OrderBook ob : allOrderBooks.values()) {
            for (Order buyOrder : ob.buyOrders) {
                if (buyOrder.trader != null && buyOrder.trader.isActive() && buyOrder.quantity > 0) {
                    buyOrder.trader.portfolio.releaseReservedCash(buyOrder.quantity * buyOrder.price);
                }
            }
            ob.buyOrders.clear();
            ob.sellOrders.clear();
        }
    }

    @Override
    public void step(SimState state) {
        currentStep = state.schedule.getSteps();
        Bag stocksBag = model.stocks;

        boolean isNewDay = (currentStep % STEPS_PER_DAY == 0);
        if (isNewDay) {
            this.indexOpen = this.marketIndex;
            this.indexHigh = this.marketIndex;
            this.indexLow = this.marketIndex;
            this.totalVolumeThisDay = 0;
            this.totalTurnoverThisDay = 0;
            this.marketAmplitude = 0;
            this.marketTurnoverRate = 0;
            this.circuitBreakerTriggered = false; // 重置熔断

            double priceLimitRatio = policySlot.getPriceLimitRatio();
            for (int i = 0; i < stocksBag.size(); i++) {
                Stock s = (Stock) stocksBag.get(i);
                s.updateLimits(priceLimitRatio);
                s.resetDailyOHLC();
            }

            cancelAllUnfilledOrders();

            if (model != null && model.random != null) {
                double rawNews;
                if (model.random.nextDouble() < 0.007) {
                    // Rare macro headline jump (~140d average interval); negative shocks amplify uncertainty more than positive ones
                    double sign = model.random.nextBoolean() ? 1.0 : -1.0;
                    newsVolatilityState = (sign < 0.0)
                            ? (3.8 + model.random.nextDouble() * 1.2)
                            : (1.4 + model.random.nextDouble() * 0.5);
                    rawNews = sign * (0.045 + model.random.nextDouble() * 0.023);
                } else {
                    newsVolatilityState = 1.0 + 0.58 * (newsVolatilityState - 1.0);
                    double scale = (newsVolatilityState > 1.35) ? (0.0048 * newsVolatilityState) : 0.0003;
                    rawNews = model.random.nextGaussian() * scale;
                }
                dailyPublicNewsSignal = Math.max(-0.10, Math.min(0.10, rawNews));
            }
        }

        int disclosureDays = policySlot.getEarningsDisclosurePeriodDays();
        long stepsPerPeriod = (long) Math.max(1, disclosureDays) * STEPS_PER_DAY;
        int stockCount = Math.max(1, stocksBag.size());
        if (currentStep > 0) {
            for (int i = 0; i < stocksBag.size(); i++) {
                int offsetDays = (int) (((long) i * Math.max(1, disclosureDays)) / stockCount);
                long triggerStep = (long) offsetDays * STEPS_PER_DAY;
                if (currentStep % stepsPerPeriod == triggerStep) {
                    ((Stock) stocksBag.get(i)).updateFundamentals(state, model);
                }
            }
        }

        if (isTradingHours()) {
            double currentTotalLiquidMarketCap = 0;
            double currentTotalMarketCap = 0;

            for (Map.Entry<Stock, OrderBook> entry : allOrderBooks.entrySet()) {
                Stock stock = entry.getKey();
                OrderBook ob = entry.getValue();

                while (true) {
                    Order bestBuy = ob.buyOrders.peek();
                    Order bestSell = ob.sellOrders.peek();
                    if (bestBuy == null || bestSell == null) break;

                    if (!bestBuy.trader.isActive()) {
                        ob.buyOrders.poll();
                        continue;
                    }
                    if (!bestSell.trader.isActive()) {
                        ob.sellOrders.poll();
                        continue;
                    }

                    if (bestBuy.price >= bestSell.price) {
                        double tradePrice = (bestBuy.timestamp < bestSell.timestamp) ? bestBuy.price : bestSell.price;

                        if (tradePrice > stock.limitUp) tradePrice = stock.limitUp;
                        if (tradePrice < stock.limitDown) tradePrice = stock.limitDown;

                        double tradeQuantity = Math.min(bestBuy.quantity, bestSell.quantity);

                        double sellerAvailable = bestSell.trader.portfolio.getAvailableQuantity(stock);
                        if (sellerAvailable < tradeQuantity - 0.000001) {
                            ob.sellOrders.poll();
                            continue;
                        }

                        double costBasis = bestSell.trader.portfolio.reducePositionWithCost(stock, tradeQuantity, tradePrice);
                        boolean sellSuccess = (costBasis >= 0);

                        if (sellSuccess) {
                            boolean buySuccess = bestBuy.trader.portfolio.addPosition(
                                    stock, tradeQuantity, tradePrice, bestBuy.price);

                            if (!buySuccess) {
                                System.err.println("CRITICAL: Buy execution failed.");
                                bestSell.trader.portfolio.cash -= (tradeQuantity * tradePrice);
                                if (bestSell.trader.portfolio.cash < 0)
                                    bestSell.trader.portfolio.cash = 0;
                                ob.buyOrders.poll();
                                continue;
                            }

                            // 1. 印花税 (Stamp Duty): 扣除卖方成交额的 stampDutyRate，闭环归集到 socialWealthPool
                            double stampDutyRate = policySlot.getStampDutyRate();
                            if (stampDutyRate > 0) {
                                double stampTax = tradeQuantity * tradePrice * stampDutyRate;
                                bestSell.trader.portfolio.cash -= stampTax;
                                if (bestSell.trader.portfolio.cash < 0) bestSell.trader.portfolio.cash = 0;
                                if (model != null) model.socialWealthPool += stampTax;
                            }

                            // 2. 资本利得税 (Capital Gains Tax): 对卖方盈利部分征收，闭环归集到 socialWealthPool
                            double cgtRate = policySlot.getCapitalGainsTaxRate();
                            if (cgtRate > 0 && tradePrice > costBasis) {
                                double gain = (tradePrice - costBasis) * tradeQuantity;
                                double cgtTax = gain * cgtRate;
                                bestSell.trader.portfolio.cash -= cgtTax;
                                if (bestSell.trader.portfolio.cash < 0) bestSell.trader.portfolio.cash = 0;
                                if (model != null) model.socialWealthPool += cgtTax;
                            }

                            // 3. 盘中成交自动偿还配资债务，保证保证金率实时闭环
                            if (bestSell.trader.portfolio.borrowedCash > 0 && bestSell.trader.portfolio.cash > 0) {
                                double autoRepay = Math.min(bestSell.trader.portfolio.cash, bestSell.trader.portfolio.borrowedCash);
                                if (autoRepay > 0) {
                                    bestSell.trader.portfolio.cash -= autoRepay;
                                    bestSell.trader.portfolio.borrowedCash -= autoRepay;
                                    if (autoRepay >= 0.01) {
                                        logAgentEvent(
                                                bestSell.trader,
                                                "REPAY",
                                                autoRepay,
                                                String.format(java.util.Locale.US, "Repaid %.2f from stock sale (Debt left %.2f)",
                                                        autoRepay, bestSell.trader.portfolio.borrowedCash)
                                        );
                                    }
                                }
                            }
                        } else {
                            ob.sellOrders.poll();
                            continue;
                        }

                        stock.currentPrice = tradePrice;
                        stock.high = Math.max(stock.high, tradePrice);
                        stock.low = Math.min(stock.low, tradePrice);

                        bestBuy.quantity -= tradeQuantity;
                        bestSell.quantity -= tradeQuantity;

                        if (bestBuy.quantity < 0.001) ob.buyOrders.poll();
                        if (bestSell.quantity < 0.001) ob.sellOrders.poll();

                        // 仅在订单实际成交后更新买卖双方对该股的冷却期（未成交撤单不限制频次）
                        int tradeDay = getCurrentDay();
                        bestBuy.trader.recordStockTrade(stock, tradeDay, model);
                        bestSell.trader.recordStockTrade(stock, tradeDay, model);

                        // Log trade record
                        SimulationDataLogger logger = model.dbLogger;
                        if (logger != null) {
                            int stockIdx = -1;
                            for (int si = 0; si < model.stocks.size(); si++) {
                                if (model.stocks.get(si) == stock) { stockIdx = si; break; }
                            }
                            logger.logTrade(getCurrentDay(), stockIdx,
                                    bestBuy.trader.traderId, bestSell.trader.traderId,
                                    tradePrice, tradeQuantity, bestBuy.trader.getLastInfluenceJson());
                        }

                    } else {
                        break;
                    }
                }

                stock.updateDerivedData();
                currentTotalLiquidMarketCap += stock.liquidMarketCap;
                currentTotalMarketCap += stock.totalMarketCap;
            }

            this.totalVolumeThisDay = 0;
            this.totalTurnoverThisDay = 0;
            for (int i = 0; i < stocksBag.size(); i++) {
                Stock stock = (Stock) stocksBag.get(i);
                this.totalVolumeThisDay += stock.volumeThisDay;
                this.totalTurnoverThisDay += stock.turnoverThisDay;
            }
            this.marketIndex = (currentTotalLiquidMarketCap / this.initialTotalLiquidMarketCap) * INDEX_BASE;
            this.indexHigh = Math.max(this.indexHigh, this.marketIndex);
            this.indexLow = Math.min(this.indexLow, this.marketIndex);
            this.marketTotalMarketCap = currentTotalMarketCap;
            if (this.indexOpen > 0) {
                this.marketAmplitude = (this.indexHigh - this.indexLow) / this.indexOpen;
            }
            if (this.marketTotalMarketCap > 0) {
                this.marketTurnoverRate = this.totalTurnoverThisDay / this.marketTotalMarketCap;
            }

            // 检查熔断
            checkCircuitBreaker();
        }

        if (currentStep % STEPS_PER_DAY == STEPS_PER_DAY - 1) {
            // 收盘自动撤销当日所有未成交订单并释放冻结资金
            cancelAllUnfilledOrders();

            // 记录指数历史
            this.marketIndexHistory.add(this.marketIndex);

            for (int i = 0; i < model.traders.size(); i++) {
                Object obj = model.traders.get(i);
                if (obj instanceof BaseTrader) {
                    ((BaseTrader) obj).mutateTraits(state);
                }
            }
            double macroFundamentalShock = (model != null && model.random != null) ? model.random.nextGaussian() : 0.0;
            for (int i = 0; i < stocksBag.size(); i++) {
                Stock s = (Stock) stocksBag.get(i);
                this.priceHistories.get(s).add(s.currentPrice);
                s.update52WeekHistory(s.currentPrice);
                if (model != null && model.random != null) {
                    s.applyDailyFundamentalDrift(macroFundamentalShock, model.random.nextGaussian());
                }
            }

            // 每日结算 T+N
            for (int i = 0; i < model.traders.size(); i++) {
                Object obj = model.traders.get(i);
                if (obj instanceof BaseTrader) {
                    ((BaseTrader) obj).portfolio.settleDay();
                }
            }
        }
    }

    public double getPriceTrend(Stock stock, int lookbackDays) {
        ArrayList<Double> history = priceHistories.get(stock);
        if (history == null || history.isEmpty()) {
            return stock.currentPrice;
        }
        int actualLookback = Math.min(lookbackDays, history.size());
        int start = history.size() - actualLookback;
        double sum = 0;
        for (int i = start; i < history.size(); i++) {
            sum += history.get(i);
        }
        return sum / actualLookback;
    }

    /**
     * 获取股票相对指数平滑均线 (EMA) 的趋势动量回报率，
     * 避免固定滞后单点差值引起的矩形窗“回声相位锁定”震荡。
     */
    public double getPriceReturn(Stock stock, int lookbackDays) {
        ArrayList<Double> history = priceHistories.get(stock);
        if (history == null || history.size() < 2) return 0.0;

        int effectiveLookback = Math.max(2, lookbackDays);
        double alpha = 2.0 / (2.0 * effectiveLookback + 1.0);
        int startIdx = Math.max(0, history.size() - 1 - effectiveLookback * 4);
        double ema = history.get(startIdx);
        for (int i = startIdx + 1; i < history.size(); i++) {
            double p = history.get(i);
            if (p > 0) {
                ema = alpha * p + (1.0 - alpha) * ema;
            }
        }

        double currentPrice = history.get(history.size() - 1);
        if (ema <= 0) return 0.0;
        return (currentPrice - ema) / ema;
    }

    /**
     * 获取近期市场回报率
     */
    public double getRecentReturn(int lookbackDays) {
        if (marketIndexHistory.isEmpty()) return 0.0;
        int currentIdx = marketIndexHistory.size() - 1;
        int pastIdx = Math.max(0, currentIdx - lookbackDays);

        double currentVal = marketIndexHistory.get(currentIdx);
        double pastVal = marketIndexHistory.get(pastIdx);

        if (pastVal <= 0) return 0.0;
        return (currentVal - pastVal) / pastVal;
    }

    /**
     * 获取市场波动率 σ (近期指数标准差)
     */
    public double getMarketVolatility(int lookbackDays) {
        if (marketIndexHistory.size() < 2) return 0.0;

        int start = Math.max(0, marketIndexHistory.size() - lookbackDays);
        List<Double> window = marketIndexHistory.subList(start, marketIndexHistory.size());

        // 计算日收益率的标准差
        double[] returns = new double[window.size() - 1];
        for (int i = 1; i < window.size(); i++) {
            if (window.get(i - 1) > 0) {
                returns[i - 1] = (window.get(i) - window.get(i - 1)) / window.get(i - 1);
            }
        }

        if (returns.length == 0) return 0.0;

        double mean = 0;
        for (double r : returns) mean += r;
        mean /= returns.length;

        double variance = 0;
        for (double r : returns) variance += (r - mean) * (r - mean);
        variance /= returns.length;

        return Math.sqrt(variance);
    }
}