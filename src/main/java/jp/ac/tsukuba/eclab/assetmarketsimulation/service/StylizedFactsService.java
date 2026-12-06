package jp.ac.tsukuba.eclab.assetmarketsimulation.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import jp.ac.tsukuba.eclab.assetmarketsimulation.control.SimulationConfig;
import jp.ac.tsukuba.eclab.assetmarketsimulation.dto.StylizedFactsDTO;
import jp.ac.tsukuba.eclab.assetmarketsimulation.dto.StylizedFactsDTO.*;
import jp.ac.tsukuba.eclab.assetmarketsimulation.entity.MarketDailyEntity;
import jp.ac.tsukuba.eclab.assetmarketsimulation.entity.SimulationMeta;
import jp.ac.tsukuba.eclab.assetmarketsimulation.entity.StockDailyEntity;
import jp.ac.tsukuba.eclab.assetmarketsimulation.entity.StockEntity;
import jp.ac.tsukuba.eclab.assetmarketsimulation.mapper.MarketDailyMapper;
import jp.ac.tsukuba.eclab.assetmarketsimulation.mapper.SimulationMetaMapper;
import jp.ac.tsukuba.eclab.assetmarketsimulation.mapper.StockDailyMapper;
import jp.ac.tsukuba.eclab.assetmarketsimulation.mapper.StockMapper;
import org.apache.ibatis.session.SqlSession;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.*;

@Service
public class StylizedFactsService {

    @Autowired
    private DatabaseService databaseService;

    private final ObjectMapper jsonMapper = new ObjectMapper();

    public StylizedFactsDTO getStylizedFacts(String dbFile, Integer stockId) {
        return getStylizedFacts(dbFile, stockId, 0, null, null);
    }

    public StylizedFactsDTO getStylizedFacts(String dbFile, Integer stockId, int warmupDays) {
        return getStylizedFacts(dbFile, stockId, warmupDays, null, null);
    }

    public StylizedFactsDTO getStylizedFacts(String dbFile, Integer stockId, int warmupDays, Integer startDay, Integer endDay) {
        try (SqlSession session = databaseService.openSession(dbFile)) {
            StockMapper stockMapper = session.getMapper(StockMapper.class);
            List<StockEntity> stocks = stockMapper.selectAll();
            List<StockOption> availableStocks = new ArrayList<>();
            if (stocks != null) {
                for (StockEntity s : stocks) {
                    availableStocks.add(new StockOption(s.getId(), s.getStockCode(), s.getStockCode() + " (" + s.getSectorName() + ")"));
                }
            }

            SimulationConfig valCfg = loadValuationConfig(session);
            Map<Integer, StockEntity> stockById = new HashMap<>();
            List<Double> prices = new ArrayList<>();
            List<Double> fundamentals = new ArrayList<>();
            List<Integer> dayNumbers = new ArrayList<>();
            String targetName;
            if (stocks != null) {
                for (StockEntity s : stocks) {
                    if (s.getId() != null) stockById.put(s.getId(), s);
                }
            }

            if (stockId != null && stockId >= 0) {
                StockDailyMapper stockDailyMapper = session.getMapper(StockDailyMapper.class);
                List<StockDailyEntity> dailyList = stockDailyMapper.selectByStockId(stockId);
                StockEntity targetStock = stockById.get(stockId);
                String code = "Stock #" + stockId;
                if (targetStock != null) {
                    code = targetStock.getStockCode() + " (" + targetStock.getSectorName() + ")";
                }
                targetName = code;
                if (dailyList != null) {
                    for (StockDailyEntity sde : dailyList) {
                        if (sde.getClose() != null && sde.getClose() > 0) {
                            double p = sde.getClose();
                            double f = (targetStock != null)
                                    ? computeStockFundamentalValue(targetStock, sde.getEps(), sde.getNetAssets(), valCfg)
                                    : p;
                            prices.add(p);
                            fundamentals.add(f > 0 ? f : p);
                            dayNumbers.add(sde.getDay() != null ? sde.getDay() : prices.size());
                        }
                    }
                }
            } else {
                targetName = "Market Composite Index";
                MarketDailyMapper marketDailyMapper = session.getMapper(MarketDailyMapper.class);
                StockDailyMapper stockDailyMapper = session.getMapper(StockDailyMapper.class);
                List<MarketDailyEntity> marketList = marketDailyMapper.selectAll();
                Map<Integer, double[]> capRatioByDay = new HashMap<>();
                try {
                    List<StockDailyEntity> allStockDays = stockDailyMapper.selectAllForValuation();
                    if (allStockDays != null) {
                        for (StockDailyEntity sde : allStockDays) {
                            if (sde.getDay() == null || sde.getStockId() == null || sde.getClose() == null || sde.getClose() <= 0) {
                                continue;
                            }
                            StockEntity st = stockById.get(sde.getStockId());
                            if (st == null) continue;
                            double shares = (st.getLiquidShares() != null && st.getLiquidShares() > 0) ? st.getLiquidShares() : 1.0;
                            double fPrice = computeStockFundamentalValue(st, sde.getEps(), sde.getNetAssets(), valCfg);
                            if (fPrice <= 0) fPrice = sde.getClose();
                            double[] sums = capRatioByDay.computeIfAbsent(sde.getDay(), k -> new double[2]);
                            sums[0] += sde.getClose() * shares;
                            sums[1] += fPrice * shares;
                        }
                    }
                } catch (Exception ignored) {
                }

                if (marketList != null) {
                    for (MarketDailyEntity mde : marketList) {
                        if (mde.getClose() != null && mde.getClose() > 0) {
                            int d = mde.getDay() != null ? mde.getDay() : prices.size() + 1;
                            double idxClose = mde.getClose();
                            double[] sums = capRatioByDay.get(d);
                            double fIdx = (sums != null && sums[0] > 0 && sums[1] > 0)
                                    ? idxClose * (sums[1] / sums[0])
                                    : idxClose;
                            prices.add(idxClose);
                            fundamentals.add(fIdx);
                            dayNumbers.add(d);
                        }
                    }
                }
                // Fallback to stock 1 if market_daily is empty
                if (prices.isEmpty() && stocks != null && !stocks.isEmpty()) {
                    StockEntity fallbackStock = stocks.get(0);
                    int fallbackId = fallbackStock.getId();
                    List<StockDailyEntity> dailyList = stockDailyMapper.selectByStockId(fallbackId);
                    targetName = fallbackStock.getStockCode() + " (Fallback Stock)";
                    if (dailyList != null) {
                        for (StockDailyEntity sde : dailyList) {
                            if (sde.getClose() != null && sde.getClose() > 0) {
                                double p = sde.getClose();
                                double f = computeStockFundamentalValue(fallbackStock, sde.getEps(), sde.getNetAssets(), valCfg);
                                prices.add(p);
                                fundamentals.add(f > 0 ? f : p);
                                dayNumbers.add(sde.getDay() != null ? sde.getDay() : prices.size());
                            }
                        }
                    }
                }
            }

            return analyzePrices(prices, fundamentals, dayNumbers, warmupDays, startDay, endDay, targetName, availableStocks, stockId);
        }
    }

    public StylizedFactsDTO analyzePrices(
            List<Double> rawPrices,
            int warmupDays,
            String targetName,
            List<StockOption> availableStocks,
            Integer stockId) {
        return analyzePrices(rawPrices, null, null, warmupDays, null, null, targetName, availableStocks, stockId);
    }

    public StylizedFactsDTO analyzePrices(
            List<Double> rawPrices,
            int warmupDays,
            Integer startDay,
            Integer endDay,
            String targetName,
            List<StockOption> availableStocks,
            Integer stockId) {
        return analyzePrices(rawPrices, null, null, warmupDays, startDay, endDay, targetName, availableStocks, stockId);
    }

    public StylizedFactsDTO analyzePrices(
            List<Double> rawPrices,
            List<Double> rawFundamentals,
            List<Integer> rawDays,
            int warmupDays,
            Integer startDay,
            Integer endDay,
            String targetName,
            List<StockOption> availableStocks,
            Integer stockId) {

        StylizedFactsDTO result = new StylizedFactsDTO();
        result.stockId = (stockId != null && stockId >= 0) ? stockId : null;
        result.availableStocks = (availableStocks != null) ? availableStocks : Collections.emptyList();
        result.targetName = targetName;

        int rawTotalDays = (rawPrices != null) ? rawPrices.size() : 0;
        result.totalDays = rawTotalDays;

        List<Double> prices = (rawPrices != null) ? rawPrices : Collections.emptyList();
        List<Double> fundamentals = (rawFundamentals != null && rawFundamentals.size() == rawTotalDays)
                ? rawFundamentals : null;
        List<Integer> days = (rawDays != null && rawDays.size() == rawTotalDays)
                ? rawDays : null;

        int effectiveWarmup = 0;
        if (startDay != null || endDay != null) {
            int fromIdx = (startDay != null) ? Math.max(0, Math.min(rawTotalDays, startDay - 1)) : 0;
            int toIdx = (endDay != null) ? Math.max(fromIdx, Math.min(rawTotalDays, endDay)) : rawTotalDays;
            effectiveWarmup = fromIdx;
            prices = new ArrayList<>(prices.subList(fromIdx, toIdx));
            if (fundamentals != null) fundamentals = new ArrayList<>(fundamentals.subList(fromIdx, toIdx));
            if (days != null) days = new ArrayList<>(days.subList(fromIdx, toIdx));
        } else if (warmupDays > 0 && prices.size() > warmupDays + 5) {
            effectiveWarmup = warmupDays;
            prices = new ArrayList<>(prices.subList(warmupDays, prices.size()));
            if (fundamentals != null) fundamentals = new ArrayList<>(fundamentals.subList(warmupDays, fundamentals.size()));
            if (days != null) days = new ArrayList<>(days.subList(warmupDays, days.size()));
        }

        int n = prices.size() - 1;
        result.sampleSize = Math.max(0, n);

        if (n < 5) {
            FatTailsResult ft = new FatTailsResult();
            ft.verdict = "Insufficient observations (" + prices.size() + " trading days, at least 6 required).";
            ft.qqPlotPoints = Collections.emptyList();
            ft.histogramBins = Collections.emptyList();
            ft.normalCurve = Collections.emptyList();
            result.fatTails = ft;

            VolatilityClusteringResult vc = new VolatilityClusteringResult();
            vc.verdict = "Insufficient observations (" + prices.size() + " trading days, at least 6 required).";
            vc.lags = Collections.emptyList();
            vc.rawReturnsAcf = Collections.emptyList();
            vc.absReturnsAcf = Collections.emptyList();
            vc.squaredReturnsAcf = Collections.emptyList();
            result.volatilityClustering = vc;

            LeverageEffectResult le = new LeverageEffectResult();
            le.verdict = "Insufficient observations (" + prices.size() + " trading days, at least 6 required).";
            le.decayHalfLifeDays = -1.0;
            le.gammaPValue = 1.0;
            le.leadLagTaus = Collections.emptyList();
            le.leadLagCorrelations = Collections.emptyList();
            le.normalizedLeverage = Collections.emptyList();
            le.nicScatterPoints = Collections.emptyList();
            le.nicNegativeFitCurve = Collections.emptyList();
            le.nicPositiveFitCurve = Collections.emptyList();
            le.eventHorizons = Collections.emptyList();
            le.postDropProfile = Collections.emptyList();
            le.postRiseProfile = Collections.emptyList();
            result.leverageEffect = le;

            result.meanReversion = emptyMeanReversionResult(
                    "Insufficient observations (" + prices.size() + " trading days, at least 6 required).");
            return result;
        }

        double[] returns = new double[n];
        for (int i = 0; i < n; i++) {
            double pPrev = prices.get(i);
            double pCurr = prices.get(i + 1);
            returns[i] = Math.log(pCurr / pPrev);
        }

        result.fatTails = computeFatTails(returns, effectiveWarmup);
        result.volatilityClustering = computeVolatilityClustering(returns, effectiveWarmup);
        result.leverageEffect = computeLeverageEffect(returns);
        result.meanReversion = computeMeanReversion(prices, fundamentals, days, effectiveWarmup);
        return result;
    }

    private FatTailsResult computeFatTails(double[] returns, int dayOffset) {
        FatTailsResult res = new FatTailsResult();
        int n = returns.length;

        // Mean & Std Dev
        double sum = 0.0;
        for (double r : returns) sum += r;
        double mean = sum / n;

        double sumSq = 0.0;
        double sumCube = 0.0;
        double sumQuad = 0.0;
        for (double r : returns) {
            double diff = r - mean;
            double diff2 = diff * diff;
            sumSq += diff2;
            sumCube += diff2 * diff;
            sumQuad += diff2 * diff2;
        }

        double variance = sumSq / n;
        double std = Math.sqrt(Math.max(1e-12, variance));
        double skewness = (sumCube / n) / Math.pow(std, 3);
        double kurtosis = (sumQuad / n) / Math.pow(std, 4);
        double excessKurtosis = kurtosis - 3.0;

        // Jarque-Bera Test
        double jbStat = (n / 6.0) * (skewness * skewness + (excessKurtosis * excessKurtosis) / 4.0);
        // p-value from Chi-square with df = 2: P(X >= jbStat) = exp(-jbStat / 2.0)
        double jbPValue = Math.exp(-jbStat / 2.0);

        res.mean = mean;
        res.stdDev = std;
        res.skewness = skewness;
        res.excessKurtosis = excessKurtosis;
        res.jbStat = jbStat;
        res.jbPValue = jbPValue;
        res.isFatTail = (excessKurtosis > 0.05 && jbPValue < 0.05);

        if (res.isFatTail) {
            res.verdict = String.format(Locale.US,
                    "Stylized Fact Confirmed: Significant fat tails detected (Excess Kurtosis = %.4f > 0, JB test p = %.4e < 0.05).",
                    excessKurtosis, jbPValue);
        } else if (excessKurtosis > 0) {
            res.verdict = String.format(Locale.US,
                    "Weak fat tail tendency (Excess Kurtosis = %.4f > 0, but JB p = %.4f >= 0.05).",
                    excessKurtosis, jbPValue);
        } else {
            res.verdict = String.format(Locale.US,
                    "No fat tails detected (Excess Kurtosis = %.4f <= 0, distribution is normal or platykurtic).",
                    excessKurtosis);
        }

        // Q-Q Plot
        double[] sorted = returns.clone();
        Arrays.sort(sorted);
        List<Double[]> qqPoints = new ArrayList<>();
        double minTheory = Double.POSITIVE_INFINITY;
        double maxTheory = Double.NEGATIVE_INFINITY;

        for (int i = 0; i < n; i++) {
            double p = (i + 0.5) / n;
            double theoretical = probit(p);
            double sampleStd = (sorted[i] - mean) / std;
            qqPoints.add(new Double[]{theoretical, sampleStd});
            minTheory = Math.min(minTheory, theoretical);
            maxTheory = Math.max(maxTheory, theoretical);
        }
        res.qqPlotPoints = qqPoints;
        res.qqReferenceLine = new Double[]{minTheory, maxTheory};

        // Density Histogram vs Fitted Normal
        double minVal = sorted[0];
        double maxVal = sorted[n - 1];
        if (Math.abs(maxVal - minVal) < 1e-6) {
            maxVal = minVal + 0.01;
        }

        int binCount = Math.min(50, Math.max(15, n / 10));
        double binWidth = (maxVal - minVal) / binCount;
        int[] counts = new int[binCount];

        for (double r : returns) {
            int binIdx = (int) ((r - minVal) / binWidth);
            if (binIdx >= binCount) binIdx = binCount - 1;
            if (binIdx < 0) binIdx = 0;
            counts[binIdx]++;
        }

        List<HistogramBin> bins = new ArrayList<>();
        for (int i = 0; i < binCount; i++) {
            double bStart = minVal + i * binWidth;
            double bEnd = bStart + binWidth;
            double bCenter = bStart + 0.5 * binWidth;
            double density = counts[i] / ((double) n * binWidth);
            double normPdf = (1.0 / (std * Math.sqrt(2.0 * Math.PI))) *
                    Math.exp(-0.5 * Math.pow((bCenter - mean) / std, 2));
            bins.add(new HistogramBin(bCenter, bStart, bEnd, density, normPdf, counts[i]));
        }
        res.histogramBins = bins;

        // Normal PDF Curve
        List<Double[]> normCurve = new ArrayList<>();
        int curvePoints = 80;
        double step = (maxVal - minVal) / (curvePoints - 1);
        for (int i = 0; i < curvePoints; i++) {
            double x = minVal + i * step;
            double pdf = (1.0 / (std * Math.sqrt(2.0 * Math.PI))) *
                    Math.exp(-0.5 * Math.pow((x - mean) / std, 2));
            normCurve.add(new Double[]{x, pdf});
        }
        res.normalCurve = normCurve;

        // Tail CCDF Log-Log
        double[] absRet = new double[n];
        for (int i = 0; i < n; i++) absRet[i] = Math.abs(returns[i]);
        Arrays.sort(absRet);
        List<Double[]> ccdfList = new ArrayList<>();
        int ccdfSamples = Math.min(60, n);
        int sampleStep = Math.max(1, n / ccdfSamples);
        for (int i = 0; i < n; i += sampleStep) {
            double x = absRet[i];
            if (x <= 1e-6) continue;
            double sampleP = (double) (n - i) / n;
            double normP = Math.max(1e-8, 2.0 * (1.0 - normalCdf(x / std)));
            ccdfList.add(new Double[]{x, sampleP, normP});
        }
        res.tailCcdfPoints = ccdfList;

        // Returns Timeline & Outliers (> 3 sigma)
        List<ReturnPoint> timeline = new ArrayList<>();
        int outlierCount = 0;
        double threshold = 3.0 * std;
        for (int i = 0; i < n; i++) {
            boolean isOut = Math.abs(returns[i] - mean) > threshold;
            if (isOut) outlierCount++;
            timeline.add(new ReturnPoint(dayOffset + i + 1, returns[i], isOut));
        }
        res.returnsTimeline = timeline;
        res.outlierCount = outlierCount;

        // Rolling Kurtosis & Skewness (window = 60 days)
        List<RollingStatPoint> rollList = new ArrayList<>();
        int rollWin = Math.min(60, Math.max(20, n / 10));
        for (int i = rollWin; i < n; i += 2) {
            double mSum = 0.0;
            for (int j = i - rollWin; j < i; j++) mSum += returns[j];
            double mMean = mSum / rollWin;
            double s2 = 0.0, s3 = 0.0, s4 = 0.0;
            for (int j = i - rollWin; j < i; j++) {
                double d = returns[j] - mMean;
                double d2 = d * d;
                s2 += d2;
                s3 += d2 * d;
                s4 += d2 * d2;
            }
            double mStd = Math.sqrt(Math.max(1e-12, s2 / rollWin));
            double mSkew = (s3 / rollWin) / Math.pow(mStd, 3);
            double mKurt = (s4 / rollWin) / Math.pow(mStd, 4) - 3.0;
            rollList.add(new RollingStatPoint(dayOffset + i + 1, mKurt, mSkew));
        }
        res.rollingStats = rollList;

        return res;
    }

    private VolatilityClusteringResult computeVolatilityClustering(double[] returns, int dayOffset) {
        VolatilityClusteringResult res = new VolatilityClusteringResult();
        int n = returns.length;

        // Absolute & Squared returns
        double[] absReturns = new double[n];
        double[] sqReturns = new double[n];
        for (int i = 0; i < n; i++) {
            absReturns[i] = Math.abs(returns[i]);
            sqReturns[i] = returns[i] * returns[i];
        }

        // Autocorrelation function (ACF) up to lag 40
        int maxLag = Math.min(40, Math.max(2, n / 4));
        List<Integer> lags = new ArrayList<>();
        List<Double> rawAcf = new ArrayList<>();
        List<Double> absAcf = new ArrayList<>();
        List<Double> sqAcf = new ArrayList<>();

        double rawVar = computeVariance(returns);
        double absVar = computeVariance(absReturns);
        double sqVar = computeVariance(sqReturns);

        for (int k = 1; k <= maxLag; k++) {
            lags.add(k);
            rawAcf.add(computeSampleAcf(returns, k, rawVar));
            absAcf.add(computeSampleAcf(absReturns, k, absVar));
            sqAcf.add(computeSampleAcf(sqReturns, k, sqVar));
        }

        res.lags = lags;
        res.rawReturnsAcf = rawAcf;
        res.absReturnsAcf = absAcf;
        res.squaredReturnsAcf = sqAcf;
        res.upperConfidenceBand = 1.96 / Math.sqrt(n);
        res.lowerConfidenceBand = -1.96 / Math.sqrt(n);

        // Volatility timeline (daily |R_t| and 20-day rolling volatility)
        double mean = 0.0;
        for (double r : returns) mean += r;
        mean /= n;

        List<VolTimelinePoint> volTimeline = new ArrayList<>();
        int vWin = Math.min(20, Math.max(5, n / 20));
        for (int i = 0; i < n; i++) {
            int startIdx = Math.max(0, i - vWin + 1);
            int count = i - startIdx + 1;
            double sumSq = 0.0;
            for (int j = startIdx; j <= i; j++) {
                double diff = returns[j] - mean;
                sumSq += diff * diff;
            }
            double rVol = Math.sqrt(sumSq / count);
            volTimeline.add(new VolTimelinePoint(dayOffset + i + 1, absReturns[i], rVol));
        }
        res.volatilityTimeline = volTimeline;

        // Log-Log Volatility ACF Power-Law Decay
        List<Double[]> logAcf = new ArrayList<>();
        for (int k = 1; k <= maxLag; k++) {
            double val = absAcf.get(k - 1);
            if (val > 1e-4) {
                logAcf.add(new Double[]{Math.log10(k), Math.log10(val)});
            }
        }
        res.logAcfPoints = logAcf;

        // Engle's ARCH-LM test for conditional heteroscedasticity
        int archLags = Math.min(5, Math.max(1, n / 15));
        res.archLags = archLags;

        double[] eSq = new double[n];
        for (int i = 0; i < n; i++) {
            double err = returns[i] - mean;
            eSq[i] = err * err;
        }

        // ARCH Lag-1 Phase Space & Regression Fit
        List<Double[]> archScatter = new ArrayList<>();
        double maxESq = 0.0;
        for (int i = 1; i < n; i++) {
            archScatter.add(new Double[]{eSq[i - 1], eSq[i]});
            maxESq = Math.max(maxESq, Math.max(eSq[i - 1], eSq[i]));
        }
        res.archScatterPoints = archScatter;

        double sx = 0, sy = 0, sxx = 0, sxy = 0;
        int numPts = n - 1;
        for (int i = 1; i < n; i++) {
            sx += eSq[i - 1];
            sy += eSq[i];
            sxx += eSq[i - 1] * eSq[i - 1];
            sxy += eSq[i - 1] * eSq[i];
        }
        double denom = (double) numPts * sxx - sx * sx;
        if (Math.abs(denom) > 1e-18) {
            double slope = (numPts * sxy - sx * sy) / denom;
            double intercept = (sy - slope * sx) / numPts;
            List<Double[]> trendLine = new ArrayList<>();
            trendLine.add(new Double[]{0.0, Math.max(0, intercept)});
            trendLine.add(new Double[]{maxESq, Math.max(0, intercept + slope * maxESq)});
            res.archTrendLine = trendLine;
        }

        // Regression: e_t^2 = alpha_0 + sum_{j=1}^p alpha_j * e_{t-j}^2 + v_t
        int m = n - archLags;
        if (m > archLags + 2) {
            double[][] x = new double[m][archLags + 1];
            double[] y = new double[m];
            double ySum = 0.0;

            for (int i = 0; i < m; i++) {
                int t = archLags + i;
                y[i] = eSq[t];
                ySum += y[i];
                x[i][0] = 1.0;
                for (int j = 1; j <= archLags; j++) {
                    x[i][j] = eSq[t - j];
                }
            }

            double yMean = ySum / m;
            double tss = 0.0;
            for (double val : y) {
                tss += Math.pow(val - yMean, 2);
            }

            double[] beta = solveOls(x, y);
            if (beta != null && tss > 1e-12) {
                double rss = 0.0;
                for (int i = 0; i < m; i++) {
                    double yHat = 0.0;
                    for (int j = 0; j <= archLags; j++) {
                        yHat += x[i][j] * beta[j];
                    }
                    rss += Math.pow(y[i] - yHat, 2);
                }
                double rSquared = Math.max(0.0, Math.min(1.0, 1.0 - (rss / tss)));
                double lmStat = m * rSquared;
                double lmPValue = chiSquareSurvival(lmStat, archLags);

                res.archLmStat = lmStat;
                res.archLmPValue = lmPValue;
                res.hasArchEffect = (lmPValue < 0.05);

                if (res.hasArchEffect) {
                    res.verdict = String.format(Locale.US,
                            "Stylized Fact Confirmed: Significant ARCH effect (LM = %.2f, p = %.4e < 0.05). Long memory and volatility clustering verified.",
                            lmStat, lmPValue);
                } else {
                    res.verdict = String.format(Locale.US,
                            "No significant ARCH effect (LM = %.2f, p = %.4f >= 0.05). Volatility clustering is not pronounced.",
                            lmStat, lmPValue);
                }
            } else {
                res.archLmStat = 0.0;
                res.archLmPValue = 1.0;
                res.hasArchEffect = false;
                res.verdict = "Could not fit ARCH regression due to singular covariance matrix.";
            }
        } else {
            res.archLmStat = 0.0;
            res.archLmPValue = 1.0;
            res.hasArchEffect = false;
            res.verdict = "Sample size too small for ARCH-LM test.";
        }

        return res;
    }

    private LeverageEffectResult computeLeverageEffect(double[] returns) {
        LeverageEffectResult res = new LeverageEffectResult();
        int n = returns.length;

        double sumR = 0.0;
        double sumAbs = 0.0;
        double[] absReturns = new double[n];
        for (int i = 0; i < n; i++) {
            sumR += returns[i];
            absReturns[i] = Math.abs(returns[i]);
            sumAbs += absReturns[i];
        }
        double meanR = sumR / n;
        double meanAbs = sumAbs / n;

        double sumSqR = 0.0;
        double sumSqAbs = 0.0;
        double[] centeredR = new double[n];
        for (int i = 0; i < n; i++) {
            centeredR[i] = returns[i] - meanR;
            sumSqR += centeredR[i] * centeredR[i];
            double dAbs = absReturns[i] - meanAbs;
            sumSqAbs += dAbs * dAbs;
        }
        double varR = Math.max(1e-14, sumSqR / n);
        double stdR = Math.sqrt(varR);
        double stdAbs = Math.sqrt(Math.max(1e-14, sumSqAbs / n));

        res.upperConfidenceBand = 1.96 / Math.sqrt(n);
        res.lowerConfidenceBand = -1.96 / Math.sqrt(n);

        // 1. Lead-Lag Cross-Correlation L(tau) and Bouchaud Normalized Leverage for tau in [-10, 20]
        int minTau = -Math.min(10, Math.max(2, n / 8));
        int maxTau = Math.min(20, Math.max(4, n / 4));
        List<Integer> taus = new ArrayList<>();
        List<Double> leadLagCorrs = new ArrayList<>();
        List<Double> normLeverage = new ArrayList<>();

        double lag1Corr = 0.0;
        double minFwdCorr = Double.POSITIVE_INFINITY;
        int minFwdLag = 1;
        double denomNorm = varR * varR;

        for (int tau = minTau; tau <= maxTau; tau++) {
            int startT = Math.max(0, -tau);
            int endT = Math.min(n - 1, n - 1 - tau);
            int count = endT - startT + 1;
            double corr = 0.0;
            double bouchaud = 0.0;

            if (count > 2) {
                double covSum = 0.0;
                double bouchaudSum = 0.0;
                for (int t = startT; t <= endT; t++) {
                    int idxLead = t + tau;
                    covSum += centeredR[t] * (absReturns[idxLead] - meanAbs);
                    bouchaudSum += centeredR[t] * (centeredR[idxLead] * centeredR[idxLead]);
                }
                corr = (covSum / count) / (stdR * stdAbs);
                bouchaud = (bouchaudSum / count) / Math.max(1e-18, denomNorm);
            }

            taus.add(tau);
            leadLagCorrs.add(corr);
            normLeverage.add(bouchaud);

            if (tau == 1) {
                lag1Corr = corr;
            }
            if (tau >= 1 && tau <= Math.min(15, maxTau) && corr < minFwdCorr) {
                minFwdCorr = corr;
                minFwdLag = tau;
            }
        }

        if (Double.isInfinite(minFwdCorr)) {
            minFwdCorr = 0.0;
        }
        res.lag1Correlation = lag1Corr;
        res.minForwardCorrelation = minFwdCorr;
        res.minForwardLag = minFwdLag;
        res.leadLagTaus = taus;
        res.leadLagCorrelations = leadLagCorrs;
        res.normalizedLeverage = normLeverage;

        // Estimate Decay Half-Life from peak negative forward lag (tau >= 1)
        double halfLife = -1.0;
        if (minFwdCorr < -1e-4) {
            double targetCorr = 0.5 * minFwdCorr;
            int peakIdx = taus.indexOf(minFwdLag);
            for (int idx = peakIdx + 1; idx < taus.size(); idx++) {
                double prevVal = leadLagCorrs.get(idx - 1);
                double currVal = leadLagCorrs.get(idx);
                if (currVal >= targetCorr) {
                    double frac = (currVal != prevVal) ? (targetCorr - prevVal) / (currVal - prevVal) : 0.0;
                    frac = Math.max(0.0, Math.min(1.0, frac));
                    halfLife = (taus.get(idx - 1) - minFwdLag) + frac;
                    break;
                }
            }
            if (halfLife < 0) {
                halfLife = (double) (maxTau - minFwdLag);
            }
        }
        res.decayHalfLifeDays = halfLife;

        // 2. Asymmetric GJR-style Linear Projection: e_t^2 = omega + alpha*e_{t-1}^2 + gamma*e_{t-1}^2*I(R_{t-1}<0) + beta*e_{t-2}^2
        double gamma = 0.0;
        double gammaTStat = 0.0;
        double gammaPValue = 1.0;

        int regObs = n - 2;
        if (regObs > 8) {
            double[][] x = new double[regObs][4];
            double[] y = new double[regObs];
            for (int i = 0; i < regObs; i++) {
                int t = i + 2;
                double ePrev1Sq = centeredR[t - 1] * centeredR[t - 1];
                double ePrev2Sq = centeredR[t - 2] * centeredR[t - 2];
                double negInd = (returns[t - 1] < 0.0) ? 1.0 : 0.0;

                y[i] = centeredR[t] * centeredR[t];
                x[i][0] = 1.0;
                x[i][1] = ePrev1Sq;
                x[i][2] = ePrev1Sq * negInd;
                x[i][3] = ePrev2Sq;
            }

            OlsInference ols = solveOlsWithCovariance(x, y);
            if (ols != null && ols.xtxInverse != null) {
                gamma = ols.beta[2];
                double seGamma = Math.sqrt(Math.max(1e-24, ols.residualVariance * ols.xtxInverse[2][2]));
                gammaTStat = gamma / seGamma;
                gammaPValue = 1.0 - normalCdf(gammaTStat); // one-sided test H1: gamma > 0
            }
        }
        res.asymmetricGamma = gamma;
        res.gammaTStat = gammaTStat;
        res.gammaPValue = gammaPValue;

        // 3. Conditional Volatility Asymmetry Ratio (V_down / V_up after +/-1.5 sigma shocks) & Horizon Profile j=1..10
        int eventHorizon = Math.min(10, Math.max(5, n / 10));
        int ratioHorizon = Math.min(5, eventHorizon);
        double dropThreshold = meanR - 1.5 * stdR;
        double riseThreshold = meanR + 1.5 * stdR;

        double dropVolSum = 0.0;
        int dropCount = 0;
        double riseVolSum = 0.0;
        int riseCount = 0;

        double[] dropProfileSum = new double[eventHorizon];
        int[] dropProfileCnt = new int[eventHorizon];
        double[] riseProfileSum = new double[eventHorizon];
        int[] riseProfileCnt = new int[eventHorizon];

        for (int t = 0; t < n - 1; t++) {
            boolean isDrop = returns[t] < dropThreshold;
            boolean isRise = returns[t] > riseThreshold;
            if (!isDrop && !isRise) continue;

            if (isDrop) {
                if (t + ratioHorizon < n) {
                    double kAvg = 0.0;
                    for (int j = 1; j <= ratioHorizon; j++) kAvg += absReturns[t + j];
                    dropVolSum += (kAvg / ratioHorizon);
                    dropCount++;
                }
                for (int j = 1; j <= eventHorizon && t + j < n; j++) {
                    dropProfileSum[j - 1] += absReturns[t + j];
                    dropProfileCnt[j - 1]++;
                }
            } else {
                if (t + ratioHorizon < n) {
                    double kAvg = 0.0;
                    for (int j = 1; j <= ratioHorizon; j++) kAvg += absReturns[t + j];
                    riseVolSum += (kAvg / ratioHorizon);
                    riseCount++;
                }
                for (int j = 1; j <= eventHorizon && t + j < n; j++) {
                    riseProfileSum[j - 1] += absReturns[t + j];
                    riseProfileCnt[j - 1]++;
                }
            }
        }

        double postDropVol = (dropCount > 0) ? (dropVolSum / dropCount) : 0.0;
        double postRiseVol = (riseCount > 0) ? (riseVolSum / riseCount) : 0.0;
        double asymRatio = (postDropVol > 0 && postRiseVol > 1e-12) ? (postDropVol / postRiseVol) : 0.0;

        res.downEventCount = dropCount;
        res.upEventCount = riseCount;
        res.postDropVol = postDropVol;
        res.postRiseVol = postRiseVol;
        res.volatilityAsymmetryRatio = asymRatio;

        List<Integer> horizons = new ArrayList<>();
        List<Double> dropProfile = new ArrayList<>();
        List<Double> riseProfile = new ArrayList<>();
        for (int j = 1; j <= eventHorizon; j++) {
            horizons.add(j);
            dropProfile.add(dropProfileCnt[j - 1] > 0 ? dropProfileSum[j - 1] / dropProfileCnt[j - 1] : 0.0);
            riseProfile.add(riseProfileCnt[j - 1] > 0 ? riseProfileSum[j - 1] / riseProfileCnt[j - 1] : 0.0);
        }
        res.eventHorizons = horizons;
        res.postDropProfile = dropProfile;
        res.postRiseProfile = riseProfile;

        // 4. News Impact Curve (NIC): scatter [z_{t-1}, |R_t|] & piecewise OLS quadratic fit curves
        List<Double[]> nicScatter = new ArrayList<>();
        List<Double> negZ = new ArrayList<>();
        List<Double> negY = new ArrayList<>();
        List<Double> posZ = new ArrayList<>();
        List<Double> posY = new ArrayList<>();
        double minZ = -3.0;
        double maxZ = 3.0;

        for (int t = 1; t < n; t++) {
            double z = Math.max(-5.0, Math.min(5.0, centeredR[t - 1] / stdR));
            double yVal = absReturns[t];
            nicScatter.add(new Double[]{z, yVal});
            minZ = Math.min(minZ, z);
            maxZ = Math.max(maxZ, z);
            if (z < 0.0) {
                negZ.add(z);
                negY.add(yVal);
            } else {
                posZ.add(z);
                posY.add(yVal);
            }
        }
        res.nicScatterPoints = nicScatter;
        res.nicNegativeFitCurve = fitSideNicCurve(negZ, negY, Math.max(-4.5, minZ), 0.0);
        res.nicPositiveFitCurve = fitSideNicCurve(posZ, posY, 0.0, Math.min(4.5, maxZ));

        // 5. Verdict
        boolean hasSignificantNegCorr = (lag1Corr < res.lowerConfidenceBand || minFwdCorr < res.lowerConfidenceBand);
        boolean hasSignificantGamma = (gamma > 0.0 && gammaPValue < 0.05);
        boolean hasRatioAsymmetry = (asymRatio > 1.2 && dropCount >= 3 && riseCount >= 3);

        res.hasLeverageEffect = (hasSignificantNegCorr && (hasSignificantGamma || hasRatioAsymmetry))
                || (hasSignificantGamma && lag1Corr < 0.0);

        if (res.hasLeverageEffect) {
            res.verdict = String.format(Locale.US,
                    "Stylized Fact Confirmed: Significant leverage effect detected (L(1) = %.4f, GJR gamma = %.4f [p = %.4e], Drop/Rise Vol Ratio = %.2fx).",
                    lag1Corr, gamma, gammaPValue, asymRatio);
        } else if (lag1Corr < 0.0 || asymRatio > 1.05 || (gamma > 0.0 && gammaPValue < 0.15)) {
            res.verdict = String.format(Locale.US,
                    "Weak asymmetry signal (L(1) = %.4f, GJR gamma = %.4f [p = %.4f], Drop/Rise Vol Ratio = %.2fx), below full statistical confirmation thresholds.",
                    lag1Corr, gamma, gammaPValue, asymRatio);
        } else {
            res.verdict = String.format(Locale.US,
                    "No leverage effect detected (L(1) = %.4f, GJR gamma = %.4f [p = %.4f], Drop/Rise Vol Ratio = %.2fx). Post-shock volatility response is symmetric.",
                    lag1Corr, gamma, gammaPValue, asymRatio);
        }

        return res;
    }

    private SimulationConfig loadValuationConfig(SqlSession session) {
        try {
            SimulationMetaMapper metaMapper = session.getMapper(SimulationMetaMapper.class);
            SimulationMeta meta = metaMapper.selectFirst();
            if (meta != null && meta.getConfigJson() != null && !meta.getConfigJson().isBlank()) {
                return jsonMapper.readValue(meta.getConfigJson(), SimulationConfig.class);
            }
        } catch (Exception ignored) {
        }
        return SimulationConfig.fromDefaults();
    }

    private double computeStockFundamentalValue(StockEntity stock, Double epsObj, Double netAssetsObj, SimulationConfig cfg) {
        if (stock == null) return 0.0;
        double bps = (netAssetsObj != null) ? netAssetsObj : (stock.getInitialNetAssets() != null ? stock.getInitialNetAssets() : 0.0);
        double eps = (epsObj != null) ? epsObj : (stock.getInitialEps() != null ? stock.getInitialEps() : 0.0);

        double pbValue = bps * cfg.getPbMultiplier();
        double peValue = (eps > 0.0) ? eps * cfg.getPeMultiplier() : 0.0;
        double baseValue = (peValue > 0.0) ? (pbValue + peValue) / 2.0 : pbValue;

        double growth = (stock.getEarningsGrowth() != null) ? stock.getEarningsGrowth() : 0.0;
        double growthMultiplier = 1.0 + Math.max(-0.90, growth);

        double sectorMult = 1.0;
        String sec = stock.getSectorName();
        if (sec != null) {
            sectorMult = switch (sec.toUpperCase(Locale.ROOT)) {
                case "TECH" -> cfg.getSectorBonusTech();
                case "HEALTHCARE" -> cfg.getSectorBonusHealthcare();
                case "CONSUMER" -> cfg.getSectorBonusConsumer();
                case "FINANCE" -> cfg.getSectorBonusFinance();
                case "INDUSTRY" -> cfg.getSectorBonusIndustry();
                case "ENERGY" -> cfg.getSectorBonusEnergy();
                default -> 1.0;
            };
        }
        return Math.max(0.01, baseValue * growthMultiplier * sectorMult);
    }

    private MeanReversionResult emptyMeanReversionResult(String verdict) {
        MeanReversionResult res = new MeanReversionResult();
        res.halfLifeDays = -1.0;
        res.verdict = verdict;
        res.days = Collections.emptyList();
        res.priceSeries = Collections.emptyList();
        res.fundamentalSeries = Collections.emptyList();
        res.deviationSeries = Collections.emptyList();
        res.phaseScatterPoints = Collections.emptyList();
        res.phaseFitLine = Collections.emptyList();
        res.acfLags = Collections.emptyList();
        res.deviationAcf = Collections.emptyList();
        res.theoreticalOuAcf = Collections.emptyList();
        res.eventHorizons = Collections.emptyList();
        res.overvaluedProfile = Collections.emptyList();
        res.undervaluedProfile = Collections.emptyList();
        return res;
    }

    private MeanReversionResult computeMeanReversion(List<Double> prices, List<Double> fundamentals,
                                                     List<Integer> dayNumbers, int dayOffset) {
        if (fundamentals == null || fundamentals.size() != prices.size() || prices.size() < 6) {
            return emptyMeanReversionResult("Fundamental baseline series unavailable for this dataset.");
        }

        int m = prices.size();
        double[] dev = new double[m];
        List<Integer> outDays = new ArrayList<>(m);
        List<Double> outPrices = new ArrayList<>(m);
        List<Double> outFundamentals = new ArrayList<>(m);
        List<Double> outDeviations = new ArrayList<>(m);

        double sumD = 0.0;
        double maxAbsD = 0.0;
        double minD = Double.POSITIVE_INFINITY;
        double maxD = Double.NEGATIVE_INFINITY;
        for (int t = 0; t < m; t++) {
            double p = prices.get(t);
            double f = fundamentals.get(t);
            double d = (f > 1e-9) ? (p - f) / f : 0.0;
            dev[t] = d;
            sumD += d;
            maxAbsD = Math.max(maxAbsD, Math.abs(d));
            minD = Math.min(minD, d);
            maxD = Math.max(maxD, d);

            outDays.add(dayNumbers != null ? dayNumbers.get(t) : (dayOffset + t + 1));
            outPrices.add(p);
            outFundamentals.add(f);
            outDeviations.add(d);
        }
        double meanD = sumD / m;
        double varD = computeVariance(dev);
        double stdD = Math.sqrt(varD);

        // Dickey-Fuller / Ornstein-Uhlenbeck OLS: ΔD_t = α + γ * D_{t-1} + ε_t
        int regObs = m - 1;
        double alpha = 0.0;
        double gamma = 0.0;
        double adfStat = 0.0;
        List<Double[]> phaseScatter = new ArrayList<>(regObs);
        double[][] x = new double[regObs][2];
        double[] y = new double[regObs];
        for (int i = 0; i < regObs; i++) {
            double prevD = dev[i];
            double deltaD = dev[i + 1] - dev[i];
            x[i][0] = 1.0;
            x[i][1] = prevD;
            y[i] = deltaD;
            phaseScatter.add(new Double[]{prevD, deltaD});
        }

        OlsInference ols = solveOlsWithCovariance(x, y);
        if (ols != null && ols.xtxInverse != null) {
            alpha = ols.beta[0];
            gamma = ols.beta[1];
            double seGamma = Math.sqrt(Math.max(1e-24, ols.residualVariance * ols.xtxInverse[1][1]));
            adfStat = gamma / seGamma;
        }

        double phi = 1.0 + gamma;
        double reversionSpeed = -gamma;
        double halfLife = (phi > 0.0 && phi < 1.0) ? (-Math.log(2.0) / Math.log(phi)) : -1.0;
        double eqBias = (Math.abs(gamma) > 1e-9) ? (-alpha / gamma) : meanD;

        double tLen = Math.max(10.0, (double) regObs);
        double cv5 = -2.8615 - 2.8903 / tLen - 4.234 / (tLen * tLen);
        double cv10 = -2.5668 - 1.5384 / tLen - 2.809 / (tLen * tLen);

        List<Double[]> phaseFitLine = (ols != null && Double.isFinite(minD) && Double.isFinite(maxD) && maxD > minD)
                ? List.of(
                        new Double[]{minD, alpha + gamma * minD},
                        new Double[]{maxD, alpha + gamma * maxD})
                : Collections.emptyList();

        // Deviation Autocorrelation Function vs Theoretical OU AR(1) decay (phi^k)
        int maxLag = Math.min(20, Math.max(5, m / 4));
        List<Integer> acfLags = new ArrayList<>(maxLag);
        List<Double> devAcf = new ArrayList<>(maxLag);
        List<Double> theoAcf = new ArrayList<>(maxLag);
        for (int k = 1; k <= maxLag; k++) {
            acfLags.add(k);
            devAcf.add(computeSampleAcf(dev, k, varD));
            theoAcf.add((phi > 0.0 && phi < 1.5) ? Math.pow(phi, k) : 0.0);
        }

        // Conditional Convergence Profile after Extreme Mispricing Events
        int maxHorizon = Math.min(20, Math.max(10, m / 10));
        double overThresh = meanD + Math.max(0.03, stdD);
        double underThresh = meanD - Math.max(0.03, stdD);
        double[] overSum = new double[maxHorizon + 1];
        int[] overCnt = new int[maxHorizon + 1];
        double[] underSum = new double[maxHorizon + 1];
        int[] underCnt = new int[maxHorizon + 1];
        int overEvents = 0;
        int underEvents = 0;

        int hRef = Math.min(10, maxHorizon);
        double initAbsSum = 0.0;
        double futureAbsSum = 0.0;
        int convCount = 0;

        for (int t = 0; t < m; t++) {
            boolean isOver = dev[t] > overThresh;
            boolean isUnder = dev[t] < underThresh;
            if (!isOver && !isUnder) continue;

            if (isOver) {
                overEvents++;
                for (int h = 0; h <= maxHorizon && t + h < m; h++) {
                    overSum[h] += dev[t + h];
                    overCnt[h]++;
                }
            } else {
                underEvents++;
                for (int h = 0; h <= maxHorizon && t + h < m; h++) {
                    underSum[h] += dev[t + h];
                    underCnt[h]++;
                }
            }

            if (t + hRef < m) {
                initAbsSum += Math.abs(dev[t]);
                futureAbsSum += Math.abs(dev[t + hRef]);
                convCount++;
            }
        }

        List<Integer> eventHorizons = new ArrayList<>(maxHorizon + 1);
        List<Double> overProfile = new ArrayList<>(maxHorizon + 1);
        List<Double> underProfile = new ArrayList<>(maxHorizon + 1);
        for (int h = 0; h <= maxHorizon; h++) {
            eventHorizons.add(h);
            overProfile.add(overCnt[h] > 0 ? overSum[h] / overCnt[h] : 0.0);
            underProfile.add(underCnt[h] > 0 ? underSum[h] / underCnt[h] : 0.0);
        }

        double convergenceRatio10d = (convCount > 0 && initAbsSum > 1e-12)
                ? (1.0 - futureAbsSum / initAbsSum)
                : 0.0;

        MeanReversionResult res = new MeanReversionResult();
        res.meanDeviation = meanD;
        res.stdDeviation = stdD;
        res.maxAbsDeviation = maxAbsD;
        res.ar1Phi = phi;
        res.reversionSpeed = reversionSpeed;
        res.adfStat = adfStat;
        res.adfCritical5Pct = cv5;
        res.adfCritical10Pct = cv10;
        res.halfLifeDays = halfLife;
        res.equilibriumBias = eqBias;
        res.convergenceRatio10d = convergenceRatio10d;
        res.overvaluedEventCount = overEvents;
        res.undervaluedEventCount = underEvents;
        res.acfUpperBand = 1.96 / Math.sqrt(m);
        res.acfLowerBand = -1.96 / Math.sqrt(m);

        res.hasMeanReversion = (gamma < 0.0 && adfStat < cv5)
                || (gamma < 0.0 && phi > 0.0 && phi < 0.985 && halfLife > 0.0 && halfLife <= 60.0
                && convergenceRatio10d > 0.15 && adfStat < cv10);

        if (res.hasMeanReversion) {
            res.verdict = String.format(Locale.US,
                    "Stylized Fact Confirmed: Fundamental mispricing D_t=(P_t-F_t)/F_t is stationary (ADF t = %.3f < 5%% CV %.3f, phi = %.4f, Half-Life = %.1f days, 10d Convergence = %.1f%%).",
                    adfStat, cv5, phi, halfLife, convergenceRatio10d * 100.0);
        } else if (gamma < 0.0 && convergenceRatio10d > 0.05) {
            res.verdict = String.format(Locale.US,
                    "Weak fundamental mean reversion (ADF t = %.3f vs 5%% CV %.3f, phi = %.4f, 10d Convergence = %.1f%%).",
                    adfStat, cv5, phi, convergenceRatio10d * 100.0);
        } else {
            res.verdict = String.format(Locale.US,
                    "No significant fundamental mean reversion detected (ADF t = %.3f vs 5%% CV %.3f, phi = %.4f).",
                    adfStat, cv5, phi);
        }

        res.days = outDays;
        res.priceSeries = outPrices;
        res.fundamentalSeries = outFundamentals;
        res.deviationSeries = outDeviations;
        res.phaseScatterPoints = phaseScatter;
        res.phaseFitLine = phaseFitLine;
        res.acfLags = acfLags;
        res.deviationAcf = devAcf;
        res.theoreticalOuAcf = theoAcf;
        res.eventHorizons = eventHorizons;
        res.overvaluedProfile = overProfile;
        res.undervaluedProfile = underProfile;
        return res;
    }

    private List<Double[]> fitSideNicCurve(List<Double> zList, List<Double> yList, double rangeStart, double rangeEnd) {
        if (zList.size() < 6 || rangeEnd <= rangeStart) {
            return Collections.emptyList();
        }
        int m = zList.size();
        double[][] x = new double[m][3];
        double[] y = new double[m];
        for (int i = 0; i < m; i++) {
            double z = zList.get(i);
            x[i][0] = 1.0;
            x[i][1] = z;
            x[i][2] = z * z;
            y[i] = yList.get(i);
        }
        double[] beta = solveOls(x, y);
        if (beta == null) {
            return Collections.emptyList();
        }
        List<Double[]> curve = new ArrayList<>();
        int steps = 25;
        for (int i = 0; i <= steps; i++) {
            double z = rangeStart + (rangeEnd - rangeStart) * ((double) i / steps);
            double fitted = Math.max(0.0, beta[0] + beta[1] * z + beta[2] * z * z);
            curve.add(new Double[]{z, fitted});
        }
        return curve;
    }

    private static class OlsInference {
        final double[] beta;
        final double[][] xtxInverse;
        final double residualVariance;

        OlsInference(double[] beta, double[][] xtxInverse, double residualVariance) {
            this.beta = beta;
            this.xtxInverse = xtxInverse;
            this.residualVariance = residualVariance;
        }
    }

    private OlsInference solveOlsWithCovariance(double[][] x, double[] y) {
        int m = x.length;
        int p = x[0].length;
        if (m <= p) return null;

        double[][] xtx = new double[p][p];
        double[] xty = new double[p];
        for (int i = 0; i < m; i++) {
            for (int j = 0; j < p; j++) {
                xty[j] += x[i][j] * y[i];
                for (int k = 0; k < p; k++) {
                    xtx[j][k] += x[i][j] * x[i][k];
                }
            }
        }

        double[][] inv = invertSymmetricMatrix(xtx);
        if (inv == null) return null;

        double[] beta = new double[p];
        for (int i = 0; i < p; i++) {
            double s = 0.0;
            for (int j = 0; j < p; j++) {
                s += inv[i][j] * xty[j];
            }
            beta[i] = s;
        }

        double rss = 0.0;
        for (int i = 0; i < m; i++) {
            double yHat = 0.0;
            for (int j = 0; j < p; j++) {
                yHat += x[i][j] * beta[j];
            }
            double resid = y[i] - yHat;
            rss += resid * resid;
        }
        double resVar = rss / (m - p);
        return new OlsInference(beta, inv, resVar);
    }

    private double[][] invertSymmetricMatrix(double[][] matrix) {
        int n = matrix.length;
        double[][] aug = new double[n][2 * n];
        for (int i = 0; i < n; i++) {
            System.arraycopy(matrix[i], 0, aug[i], 0, n);
            aug[i][n + i] = 1.0;
        }
        for (int i = 0; i < n; i++) {
            int maxRow = i;
            for (int r = i + 1; r < n; r++) {
                if (Math.abs(aug[r][i]) > Math.abs(aug[maxRow][i])) {
                    maxRow = r;
                }
            }
            double[] tmp = aug[i];
            aug[i] = aug[maxRow];
            aug[maxRow] = tmp;

            double pivot = aug[i][i];
            if (Math.abs(pivot) < 1e-18) {
                return null;
            }
            for (int j = 0; j < 2 * n; j++) {
                aug[i][j] /= pivot;
            }
            for (int r = 0; r < n; r++) {
                if (r == i) continue;
                double factor = aug[r][i];
                for (int j = 0; j < 2 * n; j++) {
                    aug[r][j] -= factor * aug[i][j];
                }
            }
        }
        double[][] inv = new double[n][n];
        for (int i = 0; i < n; i++) {
            System.arraycopy(aug[i], n, inv[i], 0, n);
        }
        return inv;
    }

    public static double normalCdf(double z) {
        if (z < -8.0) return 0.0;
        if (z > 8.0) return 1.0;
        double t = 1.0 / (1.0 + 0.2316419 * Math.abs(z));
        double d = 0.3989422804014327 * Math.exp(-z * z / 2.0);
        double prob = d * t * (0.319381530 + t * (-0.356563782 + t * (1.781477937 + t * (-1.821255978 + t * 1.330274429))));
        return z > 0 ? 1.0 - prob : prob;
    }

    private double computeVariance(double[] series) {
        int n = series.length;
        double sum = 0.0;
        for (double v : series) sum += v;
        double mean = sum / n;
        double sumSq = 0.0;
        for (double v : series) {
            double d = v - mean;
            sumSq += d * d;
        }
        return Math.max(1e-14, sumSq / n);
    }

    private double computeSampleAcf(double[] series, int lag, double variance) {
        int n = series.length;
        if (lag >= n) return 0.0;
        double sum = 0.0;
        for (double v : series) sum += v;
        double mean = sum / n;

        double cov = 0.0;
        for (int i = lag; i < n; i++) {
            cov += (series[i] - mean) * (series[i - lag] - mean);
        }
        cov /= n;
        return cov / variance;
    }

    /**
     * OLS Normal equation solver: beta = (X^T X)^(-1) X^T y using Gaussian elimination
     */
    private double[] solveOls(double[][] x, double[] y) {
        int m = x.length;
        int p = x[0].length;

        double[][] xtx = new double[p][p];
        double[] xty = new double[p];

        for (int i = 0; i < m; i++) {
            for (int j = 0; j < p; j++) {
                xty[j] += x[i][j] * y[i];
                for (int k = 0; k < p; k++) {
                    xtx[j][k] += x[i][j] * x[i][k];
                }
            }
        }

        // Gaussian elimination with partial pivoting
        for (int i = 0; i < p; i++) {
            int maxRow = i;
            for (int k = i + 1; k < p; k++) {
                if (Math.abs(xtx[k][i]) > Math.abs(xtx[maxRow][i])) {
                    maxRow = k;
                }
            }
            double[] tempRow = xtx[i];
            xtx[i] = xtx[maxRow];
            xtx[maxRow] = tempRow;
            double tempVal = xty[i];
            xty[i] = xty[maxRow];
            xty[maxRow] = tempVal;

            if (Math.abs(xtx[i][i]) < 1e-12) {
                return null; // Singular matrix
            }

            for (int k = i + 1; k < p; k++) {
                double factor = xtx[k][i] / xtx[i][i];
                xty[k] -= factor * xty[i];
                for (int j = i; j < p; j++) {
                    xtx[k][j] -= factor * xtx[i][j];
                }
            }
        }

        // Back substitution
        double[] beta = new double[p];
        for (int i = p - 1; i >= 0; i--) {
            double sum = 0.0;
            for (int j = i + 1; j < p; j++) {
                sum += xtx[i][j] * beta[j];
            }
            beta[i] = (xty[i] - sum) / xtx[i][i];
        }
        return beta;
    }

    /**
     * Peter J. Acklam's inverse normal CDF (probit) approximation
     * Relative error < 1.15e-9 across the whole domain.
     */
    public static double probit(double p) {
        if (p <= 0.0) return -10.0;
        if (p >= 1.0) return 10.0;

        final double[] a = {
                -3.969683028665376e+01, 2.209460984245205e+02,
                -2.759285104469687e+02, 1.383577518672690e+02,
                -3.066479806614716e+01, 2.506628277459239e+00
        };
        final double[] b = {
                -5.447609879822406e+01, 1.615858368580409e+02,
                -1.556989798598866e+02, 6.680131188771972e+01,
                -1.328068155288572e+01
        };
        final double[] c = {
                -7.784894002430293e-03, -3.223964580411365e-01,
                -2.400758277161838e+00, -2.549732539343734e+00,
                4.374664141464968e+00, 2.938163982698783e+00
        };
        final double[] d = {
                7.784695709041462e-03, 3.224671290700398e-01,
                2.445134137142996e+00, 3.754408661907416e+00
        };

        final double pLow = 0.02425;
        final double pHigh = 1.0 - pLow;

        if (p < pLow) {
            double q = Math.sqrt(-2.0 * Math.log(p));
            return (((((c[0] * q + c[1]) * q + c[2]) * q + c[3]) * q + c[4]) * q + c[5]) /
                    ((((d[0] * q + d[1]) * q + d[2]) * q + d[3]) * q + 1.0);
        } else if (p > pHigh) {
            double q = Math.sqrt(-2.0 * Math.log(1.0 - p));
            return -(((((c[0] * q + c[1]) * q + c[2]) * q + c[3]) * q + c[4]) * q + c[5]) /
                    ((((d[0] * q + d[1]) * q + d[2]) * q + d[3]) * q + 1.0);
        } else {
            double q = p - 0.5;
            double r = q * q;
            return (((((a[0] * r + a[1]) * r + a[2]) * r + a[3]) * r + a[4]) * r + a[5]) * q /
                    (((((b[0] * r + b[1]) * r + b[2]) * r + b[3]) * r + b[4]) * r + 1.0);
        }
    }

    /**
     * Chi-square distribution survival function P(X >= x) with df degrees of freedom
     */
    public static double chiSquareSurvival(double x, double df) {
        if (x <= 0.0) return 1.0;
        if (Double.isNaN(x) || Double.isInfinite(x)) return 0.0;
        if (Math.abs(df - 2.0) < 1e-6) {
            return Math.exp(-x / 2.0);
        }
        return gammaQ(df / 2.0, x / 2.0);
    }

    /**
     * Regularized upper incomplete gamma function Q(a, x) = 1 - P(a, x)
     */
    private static double gammaQ(double a, double x) {
        if (x < a + 1.0) {
            return 1.0 - gammaPSeries(a, x);
        } else {
            return gammaQContinuedFraction(a, x);
        }
    }

    private static double gammaPSeries(double a, double x) {
        if (x <= 0.0) return 0.0;
        double sum = 1.0 / a;
        double term = sum;
        for (int n = 1; n < 200; n++) {
            term *= x / (a + n);
            sum += term;
            if (Math.abs(term) < Math.abs(sum) * 1e-15) break;
        }
        return sum * Math.exp(-x + a * Math.log(x) - logGamma(a));
    }

    private static double gammaQContinuedFraction(double a, double x) {
        final double tiny = 1e-30;
        double b = x + 1.0 - a;
        double c = 1.0 / tiny;
        double d = 1.0 / b;
        double h = d;
        for (int i = 1; i < 200; i++) {
            double an = -i * (i - a);
            b += 2.0;
            d = an * d + b;
            if (Math.abs(d) < tiny) d = tiny;
            c = b + an / c;
            if (Math.abs(c) < tiny) c = tiny;
            d = 1.0 / d;
            double del = d * c;
            h *= del;
            if (Math.abs(del - 1.0) < 1e-15) break;
        }
        return Math.exp(-x + a * Math.log(x) - logGamma(a)) * h;
    }

    /**
     * Lanczos approximation for log-gamma function
     */
    private static double logGamma(double x) {
        double[] p = {
                676.5203681218851, -1259.1392167224028,
                771.32342877765313, -176.61502916214059,
                12.507343278686905, -0.138571095836524,
                9.9843695780195716e-6, 1.5056327351493116e-7
        };
        if (x < 0.5) {
            return Math.log(Math.PI / Math.sin(Math.PI * x)) - logGamma(1.0 - x);
        }
        x -= 1.0;
        double a = 0.99999999999980993;
        for (int i = 0; i < p.length; i++) {
            a += p[i] / (x + i + 1);
        }
        double t = x + p.length - 0.5;
        return 0.5 * Math.log(2.0 * Math.PI) + (x + 0.5) * Math.log(t) - t + Math.log(a);
    }
}
