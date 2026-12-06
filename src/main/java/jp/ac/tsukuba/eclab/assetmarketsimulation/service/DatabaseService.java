package jp.ac.tsukuba.eclab.assetmarketsimulation.service;

import jp.ac.tsukuba.eclab.assetmarketsimulation.data.DynamicSqlSessionManager;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Service for managing database connections to simulation result files.
 * Now uses MyBatis SqlSessionFactory instead of raw JDBC connections.
 */
@Service
public class DatabaseService {

    @Value("${simulation.output.directory:output}")
    private String outputDirectory;

    private final Map<String, SimulationFileSummary> summaryCache = new ConcurrentHashMap<>();

    private static class SimulationFileSummary {
        final int days;
        final Integer numAgents;
        final Long durationMs;
        final Double peakCpuLoad;
        final Double peakHeapMemoryMb;
        final Double peakProcessMemoryMb;

        SimulationFileSummary(int days, Integer numAgents, Long durationMs,
                              Double peakCpuLoad, Double peakHeapMemoryMb, Double peakProcessMemoryMb) {
            this.days = days;
            this.numAgents = numAgents;
            this.durationMs = durationMs;
            this.peakCpuLoad = peakCpuLoad;
            this.peakHeapMemoryMb = peakHeapMemoryMb;
            this.peakProcessMemoryMb = peakProcessMemoryMb;
        }
    }

    /**
     * List all available simulation database files
     */
    public List<SimulationFile> listSimulations() {
        List<SimulationFile> simulations = new ArrayList<>();
        File dir = new File(outputDirectory);

        if (!dir.exists() || !dir.isDirectory()) {
            return simulations;
        }

        File[] dbFiles = dir.listFiles((d, name) -> name.endsWith(".db"));
        if (dbFiles == null) {
            return simulations;
        }

        Arrays.sort(dbFiles, Comparator.comparingLong(File::lastModified).reversed());

        for (File file : dbFiles) {
            SimulationFileSummary summary = getFileSummary(file);
            SimulationFile sf = new SimulationFile(
                    file.getName(),
                    file.getAbsolutePath(),
                    file.lastModified(),
                    file.length(),
                    summary.days);
            sf.numAgents = summary.numAgents;
            sf.durationMs = summary.durationMs;
            sf.peakCpuLoad = summary.peakCpuLoad;
            sf.peakHeapMemoryMb = summary.peakHeapMemoryMb;
            sf.peakProcessMemoryMb = summary.peakProcessMemoryMb;
            simulations.add(sf);
        }

        return simulations;
    }

    private SimulationFileSummary getFileSummary(File file) {
        String cacheKey = file.getName() + "_" + file.lastModified() + "_" + file.length();
        SimulationFileSummary cached = summaryCache.get(cacheKey);
        if (cached != null) {
            return cached;
        }

        String url = "jdbc:sqlite:" + file.getAbsolutePath();
        int maxDays = 0;
        Integer numAgents = null;
        Long durationMs = null;
        Double peakCpuLoad = null;
        Double peakHeapMemoryMb = null;
        Double peakProcessMemoryMb = null;

        try (java.sql.Connection conn = java.sql.DriverManager.getConnection(url);
             java.sql.Statement stmt = conn.createStatement()) {
            try (java.sql.ResultSet rs = stmt.executeQuery("SELECT MAX(day) FROM market_daily")) {
                if (rs.next()) {
                    maxDays = rs.getInt(1);
                }
            } catch (Exception ignored) {
                try (java.sql.ResultSet rs2 = stmt.executeQuery("SELECT MAX(day) FROM stock_daily")) {
                    if (rs2.next()) {
                        maxDays = rs2.getInt(1);
                    }
                } catch (Exception ignored2) {}
            }

            try (java.sql.ResultSet rsMeta = stmt.executeQuery(
                    "SELECT num_agents, duration_ms, peak_cpu_load, peak_heap_memory_mb, peak_process_memory_mb " +
                    "FROM simulation_meta LIMIT 1")) {
                if (rsMeta.next()) {
                    numAgents = rsMeta.getObject("num_agents") != null ? rsMeta.getInt("num_agents") : null;
                    durationMs = rsMeta.getObject("duration_ms") != null ? rsMeta.getLong("duration_ms") : null;
                    peakCpuLoad = rsMeta.getObject("peak_cpu_load") != null ? rsMeta.getDouble("peak_cpu_load") : null;
                    peakHeapMemoryMb = rsMeta.getObject("peak_heap_memory_mb") != null ? rsMeta.getDouble("peak_heap_memory_mb") : null;
                    peakProcessMemoryMb = rsMeta.getObject("peak_process_memory_mb") != null ? rsMeta.getDouble("peak_process_memory_mb") : null;
                }
            } catch (Exception ignored) {
                // Legacy DB without telemetry columns: fallback to basic num_agents if present
                try (java.sql.ResultSet rsBasic = stmt.executeQuery("SELECT num_agents FROM simulation_meta LIMIT 1")) {
                    if (rsBasic.next() && rsBasic.getObject(1) != null) {
                        numAgents = rsBasic.getInt(1);
                    }
                } catch (Exception ignored2) {}
            }
        } catch (Exception ignored) {}

        SimulationFileSummary summary = new SimulationFileSummary(
                maxDays, numAgents, durationMs, peakCpuLoad, peakHeapMemoryMb, peakProcessMemoryMb);
        summaryCache.put(cacheKey, summary);
        return summary;
    }

    /**
     * Get a MyBatis SqlSession for a specific simulation file.
     * Caller is responsible for closing the session.
     */
    public SqlSession openSession(String dbFileName) {
        String dbPath = resolveDbPath(dbFileName);
        return DynamicSqlSessionManager.openSession(dbPath);
    }

    /**
     * Get the SqlSessionFactory for a specific simulation file.
     */
    public SqlSessionFactory getSessionFactory(String dbFileName) {
        String dbPath = resolveDbPath(dbFileName);
        return DynamicSqlSessionManager.getOrCreate(dbPath);
    }

    private String resolveDbPath(String dbFileName) {
        File file = new File(dbFileName);
        if (file.exists()) {
            return file.getAbsolutePath();
        }
        file = new File(outputDirectory, dbFileName);
        if (file.exists()) {
            return file.getAbsolutePath();
        }
        throw new RuntimeException("Database file not found: " + dbFileName);
    }

    /**
     * DTO for simulation file info
     */
    public static class SimulationFile {
        public String name;
        public String path;
        public long lastModified;
        public long size;
        public int days;
        public Integer numAgents;
        public Long durationMs;
        public Double peakCpuLoad;
        public Double peakHeapMemoryMb;
        public Double peakProcessMemoryMb;

        public SimulationFile(String name, String path, long lastModified, long size) {
            this(name, path, lastModified, size, 0);
        }

        public SimulationFile(String name, String path, long lastModified, long size, int days) {
            this.name = name;
            this.path = path;
            this.lastModified = lastModified;
            this.size = size;
            this.days = days;
        }
    }
}
