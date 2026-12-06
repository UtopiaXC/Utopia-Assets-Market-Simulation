# 系统模拟边界测试套件（单变量控制版 / Controlled Single-Variable Boundary Suites）

本目录包含用于探测系统**5 类物理/工程极限边界**的配置套件（`version: "2.0"`），共 **5 个子目录 × 5 个渐进递增测试例 = 25 个 JSON 文件**。

> **控制变量原则**：同一子目录下的 5 个测试例之间**仅改变 1 个自变量**（除用于区分输出 `.db` 文件名的 `simulationName` 外，其余所有配置字段、随机种子 `seed=1024` 以及基础 `manualEvents` 均完全一致），以便在实验后直接绘制单自变量边界曲线（例如 `totalAgents` vs. 耗时、`simulationDays` vs. 资金守恒误差/I/O、`maxLeverageRatio` vs. 破产率等）。

---

## 1. `01_algorithm_complexity_throughput/` —— 算法复杂度与计算吞吐边界

- **单一自变量**：`totalAgents`（`2000` → `5000` → `10000` → `15000` → `25000`）
- **固定基线**：`numStocks=1`，`simulationDays=200`，`totalCapitalPool=1.0e10`，`priceLimitRatio=0.30`，`valTradeIntervalMin/Max=1/1`，`valDailyScanRatio*=1.0`，`valMaxConcentration*=1.0`，`valNoiseStdDevInst=0.10` / `Retail=0.25` / `Noise=0.45`，关闭高频明细日志（`logTrades=logHoldingsDelta=logAgentDaily=false`）。
- **观测指标**：订单簿撮合与清算耗时随 Agent 数量的超线性退化拐点、`total_runtime_ms`、`peak_cpu_percent`、`peak_memory_mb`。
- **测试例**：
  - `01_l1_2000a.json` (`totalAgents = 2000`)
  - `01_l2_5000a.json` (`totalAgents = 5000`)
  - `01_l3_10000a.json` (`totalAgents = 10000`)
  - `01_l4_15000a.json` (`totalAgents = 15000`)
  - `01_l5_25000a.json` (`totalAgents = 25000`)

---

## 2. `02_numerical_stability_precision/` —— 数值稳定性与浮点精度边界

- **单一自变量**：`simulationDays`（`500` → `1000` → `2000` → `3500` → `5000`）
- **固定基线**：`totalAgents=1000`，`totalCapitalPool=1.0e9`，`numStocks=10`，`socialPoolRatio=0.0`，`socialSoftmaxTemperature=1e-5`（极小 Softmax 温度），`socialSensitivityBeta=2.0`，`priceLimitRatio=1.0`（取消涨跌停），`maxLeverageRatio=1.0` / `leverageInterestRateDaily=0.0` / `leverageRequestProb=0.0`（关闭杠杆），`valTradeIntervalMin/Max Retail/Noise=1/1`，第 1 天 `manualEvents` 清零交易税费。
- **观测指标**：在超低温 Softmax 与无涨跌停持续高频交易下，随运行天数累积出现的 `NaN`/`Infinity` 传播及浮点舍入引起的宏观资金守恒漂移（$\lvert\Delta W_t\rvert / W_0$）。
- **测试例**：
  - `02_l1_500d.json` (`simulationDays = 500`)
  - `02_l2_1000d.json` (`simulationDays = 1000`)
  - `02_l3_2000d.json` (`simulationDays = 2000`)
  - `02_l4_3500d.json` (`simulationDays = 3500`)
  - `02_l5_5000d.json` (`simulationDays = 5000`)

---

## 3. `03_state_machine_deadlock_topology/` —— 状态机死锁与极端拓扑退化边界

- **单一自变量**：`maxLeverageRatio`（`2.0` → `4.0` → `6.0` → `8.0` → `10.0`）
- **固定基线**：`totalAgents=2000`，`totalCapitalPool=2.0e9`，`numStocks=10`，`simulationDays=200`，`socialPoolRatio=0.0`（关闭新 Agent 生成），`settlementDays=50`（T+50 持仓长期锁死），`instInvestRatio=retailInvestRatio=noiseInvestRatio=0.95`，`leverageMarginCallRatio=1.85`，`leverageInterestRateDaily=0.01`，`leverageRequestProb=0.70`，`priceLimitRatio=0.50`，`logAgentDaily=true`，并在 `manualEvents` 中固定注入 7 条事件（Day 20 市场暴跌 `0.70`；Day 50 并发冲突：`CIRCUIT_BREAKER 0.02`、`SETTLEMENT 50`、`SENTIMENT_CRASH 0.75`、`LIQUIDITY_SQUEEZE 0.90`、`CAPITAL_INJECTION 0.30`；Day 80 `RATING_DOWNGRADE 0.80`）。
- **观测指标**：随最高杠杆倍数提高，持仓锁死 + 高杠杆 + 并发冲击叠加时，追保/强平/破产/种群灭绝（Active Agents → 0）状态机是否发生死锁、资金卡死或空集合异常。
- **测试例**：
  - `03_l1_lev2x.json` (`maxLeverageRatio = 2.0`)
  - `03_l2_lev4x.json` (`maxLeverageRatio = 4.0`)
  - `03_l3_lev6x.json` (`maxLeverageRatio = 6.0`)
  - `03_l4_lev8x.json` (`maxLeverageRatio = 8.0`)
  - `03_l5_lev10x.json` (`maxLeverageRatio = 10.0`)

---

## 4. `04_memory_io_persistence/` —— 内存占用与数据库 I/O 持久化边界

- **单一自变量**：`simulationDays`（`200` → `400` → `600` → `800` → `1000`）
- **固定基线**：`totalAgents=5000`，`totalCapitalPool=5.0e9`，`numStocks=50`，全量开启高频落盘日志（`logTrades=true`、`logHoldingsDelta=true`、`logAgentDaily=true`、`logSampleInterval=1`、`holdingsSnapshotInterval=50`）。
- **观测指标**：全量高频日志开启下，SQLite 事务批量写入耗时、`total_runtime_ms`、JVM `peak_memory_mb`、`peak_cpu_percent` 与 `.db` 文件膨胀斜率。
- **测试例**：
  - `04_l1_200d.json` (`simulationDays = 200`)
  - `04_l2_400d.json` (`simulationDays = 400`)
  - `04_l3_600d.json` (`simulationDays = 600`)
  - `04_l4_800d.json` (`simulationDays = 800`)
  - `04_l5_1000d.json` (`simulationDays = 1000`)

---

## 5. `05_event_engine_stress/` —— 政策与冲击事件引擎压力边界

- **单一自变量**：`manualEvents` 注入事件数量（`5` → `12` → `24` → `40` → `60`，覆盖全部 11 种 `PolicyType` 与 4 种 `ShockType`）
- **固定基线**：`totalAgents=2000`，`totalCapitalPool=2.0e9`，`numStocks=20`，`simulationDays=360`，`logTrades=false`，`logHoldingsDelta=false`，`logAgentDaily=true`。
- **观测指标**：随高密度事件切换与同日多线程并发事件增多，参数热更新一致性、熔断/恢复调度以及异常事件防御情况。
- **测试例**：
  - `05_l1_5_events.json` (`5` 条事件)
  - `05_l2_12_events.json` (`12` 条事件)
  - `05_l3_24_events.json` (`24` 条事件)
  - `05_l4_40_events.json` (`40` 条事件)
  - `05_l5_60_events.json` (`60` 条事件)

---

## 运行与性能采样建议

1. 通过前端 **Config Queue / Batch Runner** 依次导入同一子目录下的 5 个 JSON 文件并串行执行。
2. 每次运行结束后，项目会在输出 SQLite 数据库的 `simulation_metadata` 表中记录本进程指标：
   - `total_runtime_ms`（总耗时，ms）
   - `peak_cpu_percent`（本进程 CPU 峰值占用率，%）
   - `peak_memory_mb`（本进程内存峰值占用，MB）
3. 可使用如下 Python 片段按子目录读取全部 5 个 `.db` 的 `simulation_metadata`，生成单变量边界对比表：

```python
import glob, os, sqlite3

for db_path in sorted(glob.glob("*.db")):
    conn = sqlite3.connect(db_path)
    row = conn.execute(
        "SELECT simulation_name, total_runtime_ms, peak_cpu_percent, peak_memory_mb "
        "FROM simulation_metadata LIMIT 1"
    ).fetchone()
    conn.close()
    size_mb = os.path.getsize(db_path) / (1024 * 1024)
    print(f"{row[0]:32s} | time={row[1]:8d} ms | cpu={row[2]:6.2f}% | mem={row[3]:7.2f} MB | db={size_mb:7.2f} MB")
```
