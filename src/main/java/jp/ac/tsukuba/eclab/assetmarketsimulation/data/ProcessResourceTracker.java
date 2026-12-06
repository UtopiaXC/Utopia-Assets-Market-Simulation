package jp.ac.tsukuba.eclab.assetmarketsimulation.data;

import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.lang.management.OperatingSystemMXBean;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Lightweight per-process telemetry monitor for simulation boundary benchmarking.
 * Strictly measures resources consumed by THIS JVM process (CPU load, CPU time,
 * Heap used, and Heap + Non-Heap used), never machine-wide totals.
 */
public class ProcessResourceTracker {

    public static class Snapshot {
        public final String endTime;
        public final long durationMs;
        public final long processCpuTimeMs;
        public final double peakCpuLoad;
        public final double avgCpuLoad;
        public final double peakHeapMemoryMb;
        public final double peakProcessMemoryMb;
        public final int availableProcessors;

        public Snapshot(String endTime, long durationMs, long processCpuTimeMs,
                        double peakCpuLoad, double avgCpuLoad,
                        double peakHeapMemoryMb, double peakProcessMemoryMb,
                        int availableProcessors) {
            this.endTime = endTime;
            this.durationMs = durationMs;
            this.processCpuTimeMs = processCpuTimeMs;
            this.peakCpuLoad = peakCpuLoad;
            this.avgCpuLoad = avgCpuLoad;
            this.peakHeapMemoryMb = peakHeapMemoryMb;
            this.peakProcessMemoryMb = peakProcessMemoryMb;
            this.availableProcessors = availableProcessors;
        }
    }

    private static final double BYTES_PER_MB = 1024.0 * 1024.0;
    private static final long MIN_SYNC_SAMPLE_INTERVAL_NS = 200_000_000L;

    private final OperatingSystemMXBean baseOsBean;
    private final com.sun.management.OperatingSystemMXBean sunOsBean;
    private final MemoryMXBean memoryBean;
    private final int availableProcessors;

    private long startWallNs;
    private long startCpuNs;
    private long lastSampleWallNs;

    private double peakCpuLoadPct = 0.0;
    private double peakHeapMb = 0.0;
    private double peakProcessMb = 0.0;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean stopped = new AtomicBoolean(false);
    private Thread samplerThread;
    private Snapshot finalSnapshot;

    public ProcessResourceTracker() {
        this.baseOsBean = ManagementFactory.getOperatingSystemMXBean();
        this.sunOsBean = (this.baseOsBean instanceof com.sun.management.OperatingSystemMXBean bean) ? bean : null;
        this.memoryBean = ManagementFactory.getMemoryMXBean();
        this.availableProcessors = Math.max(1, Runtime.getRuntime().availableProcessors());
    }

    public synchronized void start() {
        if (running.get() || stopped.get()) return;
        this.startWallNs = System.nanoTime();
        this.lastSampleWallNs = this.startWallNs;
        this.startCpuNs = readProcessCpuTimeNs();
        // Prime initial OS process CPU counter
        readProcessCpuLoadPct();
        sampleNow();

        running.set(true);
        samplerThread = new Thread(() -> {
            while (running.get()) {
                try {
                    Thread.sleep(200);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
                if (running.get()) {
                    sampleNow();
                }
            }
        }, "sim-resource-monitor");
        samplerThread.setDaemon(true);
        samplerThread.start();
    }

    public void sampleIfDue() {
        if (stopped.get()) return;
        long now = System.nanoTime();
        if (now - lastSampleWallNs >= MIN_SYNC_SAMPLE_INTERVAL_NS) {
            sampleNow();
        }
    }

    private synchronized void sampleNow() {
        if (stopped.get()) return;
        this.lastSampleWallNs = System.nanoTime();

        double cpuPct = readProcessCpuLoadPct();
        if (cpuPct >= 0.0 && cpuPct > peakCpuLoadPct) {
            peakCpuLoadPct = cpuPct;
        }

        long heapUsed = Math.max(0L, memoryBean.getHeapMemoryUsage().getUsed());
        long nonHeapUsed = Math.max(0L, memoryBean.getNonHeapMemoryUsage().getUsed());

        double heapMb = heapUsed / BYTES_PER_MB;
        double processMb = (heapUsed + nonHeapUsed) / BYTES_PER_MB;
        if (heapMb > peakHeapMb) peakHeapMb = heapMb;
        if (processMb > peakProcessMb) peakProcessMb = processMb;
    }

    public synchronized Snapshot stopAndSnapshot() {
        if (finalSnapshot != null) return finalSnapshot;

        running.set(false);
        if (samplerThread != null) {
            samplerThread.interrupt();
            try {
                samplerThread.join(300);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        sampleNow();
        stopped.set(true);

        long endWallNs = System.nanoTime();
        long wallDeltaNs = Math.max(1_000_000L, endWallNs - startWallNs);
        long durationMs = wallDeltaNs / 1_000_000L;

        long endCpuNs = readProcessCpuTimeNs();
        long cpuDeltaNs = (startCpuNs >= 0 && endCpuNs >= startCpuNs) ? (endCpuNs - startCpuNs) : 0L;
        long cpuTimeMs = cpuDeltaNs / 1_000_000L;

        double avgCpuPct = Math.min(100.0, Math.max(0.0,
                (cpuDeltaNs / (wallDeltaNs * (double) availableProcessors)) * 100.0));
        double effectivePeakCpu = Math.max(peakCpuLoadPct, avgCpuPct);

        String endTimeStr = LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME);
        finalSnapshot = new Snapshot(
                endTimeStr,
                durationMs,
                cpuTimeMs,
                round2(effectivePeakCpu),
                round2(avgCpuPct),
                round2(peakHeapMb),
                round2(peakProcessMb),
                availableProcessors
        );
        return finalSnapshot;
    }

    private long readProcessCpuTimeNs() {
        if (sunOsBean == null) return -1L;
        try {
            return sunOsBean.getProcessCpuTime();
        } catch (Exception e) {
            return -1L;
        }
    }

    private double readProcessCpuLoadPct() {
        if (sunOsBean == null) return -1.0;
        try {
            double load = sunOsBean.getProcessCpuLoad();
            if (Double.isNaN(load) || load < 0.0) return -1.0;
            return Math.min(100.0, Math.max(0.0, load * 100.0));
        } catch (Exception e) {
            return -1.0;
        }
    }

    private static double round2(double v) {
        if (!Double.isFinite(v)) return 0.0;
        return Math.round(v * 100.0) / 100.0;
    }
}
