#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
System Boundary & Stress Analysis Script for Utopia Assets Market Simulation
===========================================================================
Generates English, publication- and academic-slide-ready dual-panel figures
and summary tables across five controlled single-variable boundary suites:

  1. Algorithmic Complexity & Computational Throughput (varying totalAgents)
  2. Numerical Stability & Floating-Point Precision (varying simulationDays)
  3. State Machine Deadlock & Systemic Depletion (varying maxLeverageRatio)
  4. Memory Footprint & SQLite I/O Persistence (varying simulationDays)
  5. Policy & Shock Event Engine Concurrency Stress (varying manualEvents)

Also supports arbitrary individual or custom lists of SQLite `.db` files:
  python Analyze/analyze_boundaries.py output/Boundary_*.db
  python Analyze/analyze_boundaries.py output/Boundary_01_L1_2000a_1.db
  python Analyze/analyze_boundaries.py output/
  python Analyze/analyze_boundaries.py
"""

from __future__ import annotations

import argparse
import csv
import glob
import json
import math
import os
import re
import sqlite3
from dataclasses import dataclass, field
from typing import Dict, List, Optional, Sequence, Tuple

import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt
import matplotlib.ticker as ticker
import numpy as np


# =============================================================================
# Academic Slide Aesthetics (16:9 friendly, crisp vector + 300 DPI PNG)
# =============================================================================
PALETTE = {
    "navy": "#1B4F72",
    "crimson": "#C0392B",
    "teal": "#117A65",
    "amber": "#D68910",
    "purple": "#6C3483",
    "slate": "#34495E",
    "sky": "#2E86C1",
    "gray": "#7F8C8D",
}

SERIES_COLORS = [
    PALETTE["navy"],
    PALETTE["teal"],
    PALETTE["amber"],
    PALETTE["crimson"],
    PALETTE["purple"],
]


def configure_matplotlib_for_slides() -> None:
    plt.rcParams.update({
        "font.family": "sans-serif",
        "font.sans-serif": ["Arial", "DejaVu Sans", "Helvetica", "sans-serif"],
        "axes.unicode_minus": False,
        "figure.facecolor": "white",
        "axes.facecolor": "white",
        "axes.edgecolor": "#2C3E50",
        "axes.linewidth": 1.0,
        "axes.titlesize": 13.5,
        "axes.titleweight": "bold",
        "axes.labelsize": 11.5,
        "axes.labelweight": "bold",
        "xtick.labelsize": 10.5,
        "ytick.labelsize": 10.5,
        "legend.fontsize": 9.8,
        "legend.frameon": True,
        "legend.framealpha": 0.94,
        "legend.edgecolor": "#D5D8DC",
        "grid.color": "#D5D8DC",
        "grid.linestyle": "--",
        "grid.linewidth": 0.7,
        "grid.alpha": 0.75,
        "savefig.facecolor": "white",
        "savefig.bbox": "tight",
    })


def style_axis(ax: plt.Axes) -> None:
    ax.spines["top"].set_visible(False)
    ax.spines["right"].set_visible(False)
    ax.grid(True, axis="both", zorder=0)


def save_figure(fig: plt.Figure, out_base: str, fmt: str) -> List[str]:
    saved = []
    if fmt in ("png", "both"):
        p = f"{out_base}.png"
        fig.savefig(p, dpi=300, bbox_inches="tight", pad_inches=0.18)
        saved.append(p)
    if fmt in ("pdf", "both"):
        p = f"{out_base}.pdf"
        fig.savefig(p, bbox_inches="tight", pad_inches=0.18)
        saved.append(p)
    plt.close(fig)
    return saved


# =============================================================================
# SQLite Extraction & Scenario Detection
# =============================================================================
@dataclass
class RunMetrics:
    db_path: str
    filename: str
    sim_name: str
    scenario_key: str  # "01", "02", "03", "04", "05", or "custom"
    db_size_mb: float

    # Meta / process telemetry
    num_stocks: int = 0
    num_agents: int = 0
    simulation_days: int = 0
    steps_per_day: int = 0
    duration_ms: int = 0
    process_cpu_time_ms: int = 0
    peak_cpu_load: float = 0.0
    avg_cpu_load: float = 0.0
    peak_heap_mb: float = 0.0
    peak_process_mb: float = 0.0
    available_processors: int = 0

    # Key config knobs
    max_leverage_ratio: float = 1.0
    settlement_days: int = 1
    social_softmax_temp: float = 1.0
    price_limit_ratio: float = 0.1
    social_pool_ratio: float = 0.0
    log_trades: bool = False
    log_holdings_delta: bool = False
    log_agent_daily: bool = False
    manual_event_count_cfg: int = 0

    # Market & agent aggregates
    actual_days: int = 0
    close_start: float = 0.0
    close_end: float = 0.0
    close_min: float = 0.0
    close_max: float = 0.0
    max_drawdown_pct: float = 0.0
    daily_vol_pct: float = 0.0
    max_abs_log_ret: float = 0.0
    total_volume: float = 0.0
    total_turnover: float = 0.0
    min_active_agents: int = 0
    max_active_agents: int = 0
    end_active_agents: int = 0
    circuit_breakers: int = 0

    # Integrity & accounting checks
    non_finite_count: int = 0
    non_positive_stock_rows: int = 0
    d1_system_liquidity: float = 0.0
    dn_system_liquidity: float = 0.0
    d1_total_agent_assets: float = 0.0
    dn_total_agent_assets: float = 0.0

    # Event counts
    manual_events_logged: int = 0
    system_events_logged: int = 0
    borrow_count: int = 0
    repay_count: int = 0
    margin_call_count: int = 0
    forced_liq_count: int = 0
    bankruptcy_count: int = 0

    # Table row counts (for I/O suite & telemetry)
    total_db_rows: int = 0
    table_rows: Dict[str, int] = field(default_factory=dict)

    # Time series for trajectory overlays
    days_series: np.ndarray = field(default_factory=lambda: np.array([]))
    close_series: np.ndarray = field(default_factory=lambda: np.array([]))
    active_series: np.ndarray = field(default_factory=lambda: np.array([]))
    social_pool_series: np.ndarray = field(default_factory=lambda: np.array([]))
    priv_savings_series: np.ndarray = field(default_factory=lambda: np.array([]))
    agent_assets_series: np.ndarray = field(default_factory=lambda: np.array([]))


def _safe_float(val, default: float = 0.0) -> float:
    if val is None:
        return default
    try:
        f = float(val)
        return f if math.isfinite(f) else default
    except (TypeError, ValueError):
        return default


def _classify_scenario(filename: str, sim_name: str, cfg: dict, meta: dict) -> str:
    probe = f"{filename} {sim_name}".lower()
    if re.search(r"(boundary_01|^01_l\d)", probe):
        return "01"
    if re.search(r"(boundary_02|^02_l\d)", probe):
        return "02"
    if re.search(r"(boundary_03|^03_l\d)", probe):
        return "03"
    if re.search(r"(boundary_04|^04_l\d)", probe):
        return "04"
    if re.search(r"(boundary_05|^05_l\d)", probe):
        return "05"

    # Fallback heuristic from config_json and simulation_meta for arbitrary filenames
    if cfg.get("logTrades") and cfg.get("logHoldingsDelta") and cfg.get("logAgentDaily"):
        return "04"
    if _safe_float(cfg.get("socialSoftmaxTemperature"), 1.0) <= 1e-3 or (
        _safe_float(cfg.get("priceLimitRatio"), 0.1) >= 0.99
        and _safe_float(cfg.get("maxLeverageRatio"), 2.0) <= 1.01
    ):
        return "02"
    if int(cfg.get("settlementDays") or 1) >= 20 or (
        _safe_float(cfg.get("socialPoolRatio"), 1.0) == 0.0
        and _safe_float(cfg.get("maxLeverageRatio"), 1.0) >= 2.0
    ):
        return "03"
    if len(cfg.get("manualEvents") or []) >= 5 and int(meta.get("num_stocks") or 0) >= 10:
        return "05"
    if int(meta.get("num_stocks") or 0) == 1:
        return "01"
    return "custom"


def load_run_metrics(db_path: str) -> Optional[RunMetrics]:
    if not os.path.isfile(db_path):
        return None
    conn = sqlite3.connect(db_path)
    try:
        tables = {
            r[0]
            for r in conn.execute(
                "SELECT name FROM sqlite_master WHERE type='table'"
            ).fetchall()
        }
        if "simulation_meta" not in tables or "market_daily" not in tables:
            return None

        meta_cols = [r[1] for r in conn.execute("PRAGMA table_info(simulation_meta)").fetchall()]
        meta_row = conn.execute("SELECT * FROM simulation_meta LIMIT 1").fetchone()
        if not meta_row:
            return None
        meta = dict(zip(meta_cols, meta_row))
        cfg = {}
        if meta.get("config_json"):
            try:
                cfg = json.loads(meta["config_json"])
            except Exception:
                cfg = {}

        filename = os.path.basename(db_path)
        sim_name = str(cfg.get("simulationName") or os.path.splitext(filename)[0])
        scenario_key = _classify_scenario(filename, sim_name, cfg, meta)

        m = RunMetrics(
            db_path=db_path,
            filename=filename,
            sim_name=sim_name,
            scenario_key=scenario_key,
            db_size_mb=os.path.getsize(db_path) / (1024.0 * 1024.0),
            num_stocks=int(meta.get("num_stocks") or 0),
            num_agents=int(meta.get("num_agents") or 0),
            simulation_days=int(meta.get("simulation_days") or 0),
            steps_per_day=int(meta.get("steps_per_day") or 0),
            duration_ms=int(meta.get("duration_ms") or 0),
            process_cpu_time_ms=int(meta.get("process_cpu_time_ms") or 0),
            peak_cpu_load=_safe_float(meta.get("peak_cpu_load")),
            avg_cpu_load=_safe_float(meta.get("avg_cpu_load")),
            peak_heap_mb=_safe_float(meta.get("peak_heap_memory_mb")),
            peak_process_mb=_safe_float(meta.get("peak_process_memory_mb")),
            available_processors=int(meta.get("available_processors") or 0),
            max_leverage_ratio=_safe_float(cfg.get("maxLeverageRatio"), 1.0),
            settlement_days=int(cfg.get("settlementDays") or 1),
            social_softmax_temp=_safe_float(cfg.get("socialSoftmaxTemperature"), 1.0),
            price_limit_ratio=_safe_float(cfg.get("priceLimitRatio"), 0.1),
            social_pool_ratio=_safe_float(cfg.get("socialPoolRatio"), 0.0),
            log_trades=bool(cfg.get("logTrades", False)),
            log_holdings_delta=bool(cfg.get("logHoldingsDelta", False)),
            log_agent_daily=bool(cfg.get("logAgentDaily", False)),
            manual_event_count_cfg=len(cfg.get("manualEvents") or []),
        )

        # Market daily time series
        md_rows = conn.execute(
            """
            SELECT day, close, volume, turnover, social_wealth_pool,
                   active_agents, total_private_savings, total_agent_assets,
                   circuit_breaker_triggered
            FROM market_daily
            ORDER BY day ASC
            """
        ).fetchall()

        if md_rows:
            days = np.array([r[0] for r in md_rows], dtype=float)
            closes = np.array([_safe_float(r[1], np.nan) for r in md_rows], dtype=float)
            vols = np.array([_safe_float(r[2], 0.0) for r in md_rows], dtype=float)
            turns = np.array([_safe_float(r[3], 0.0) for r in md_rows], dtype=float)
            socials = np.array([_safe_float(r[4], 0.0) for r in md_rows], dtype=float)
            actives = np.array([int(r[5] or 0) for r in md_rows], dtype=float)
            privs = np.array([_safe_float(r[6], 0.0) for r in md_rows], dtype=float)
            assets = np.array([_safe_float(r[7], 0.0) for r in md_rows], dtype=float)
            cbs = np.array([int(r[8] or 0) for r in md_rows], dtype=int)

            m.actual_days = len(days)
            m.days_series = days
            m.close_series = closes
            m.active_series = actives
            m.social_pool_series = socials
            m.priv_savings_series = privs
            m.agent_assets_series = assets

            valid_c = closes[np.isfinite(closes) & (closes > 0)]
            if len(valid_c) > 0:
                m.close_start = float(valid_c[0])
                m.close_end = float(valid_c[-1])
                m.close_min = float(np.min(valid_c))
                m.close_max = float(np.max(valid_c))
                running_peak = np.maximum.accumulate(valid_c)
                dd = (valid_c - running_peak) / running_peak
                m.max_drawdown_pct = float(-np.min(dd) * 100.0)
                if len(valid_c) > 1:
                    log_r = np.diff(np.log(valid_c))
                    m.daily_vol_pct = float(np.std(log_r, ddof=1) * 100.0)
                    m.max_abs_log_ret = float(np.max(np.abs(log_r)))

            m.total_volume = float(np.sum(vols))
            m.total_turnover = float(np.sum(turns))
            m.min_active_agents = int(np.min(actives))
            m.max_active_agents = int(np.max(actives))
            m.end_active_agents = int(actives[-1])
            m.circuit_breakers = int(np.sum(cbs))
            m.d1_total_agent_assets = float(assets[0])
            m.dn_total_agent_assets = float(assets[-1])

        # Non-finite checks in market_daily & stock_daily
        m.non_finite_count = conn.execute(
            """
            SELECT COUNT(*) FROM market_daily
            WHERE close IS NULL OR close != close
               OR total_market_cap != total_market_cap
               OR social_wealth_pool != social_wealth_pool
               OR total_agent_assets != total_agent_assets
            """
        ).fetchone()[0]

        if "stock_daily" in tables:
            m.non_positive_stock_rows = conn.execute(
                """
                SELECT COUNT(*) FROM stock_daily
                WHERE close IS NULL OR close <= 0 OR close != close
                   OR open != open OR high != high OR low != low
                   OR pe_ttm != pe_ttm OR pb_ratio != pb_ratio
                """
            ).fetchone()[0]

        if "agent_type_daily" in tables:
            d_bounds = conn.execute(
                """
                SELECT a.day, SUM(a.cash), SUM(a.private_savings), m.social_wealth_pool
                FROM agent_type_daily a
                JOIN market_daily m ON a.day = m.day
                WHERE a.day = (SELECT MIN(day) FROM agent_type_daily)
                   OR a.day = (SELECT MAX(day) FROM agent_type_daily)
                GROUP BY a.day
                ORDER BY a.day ASC
                """
            ).fetchall()
            if d_bounds:
                m.d1_system_liquidity = sum(_safe_float(x) for x in d_bounds[0][1:4])
                m.dn_system_liquidity = sum(_safe_float(x) for x in d_bounds[-1][1:4])

        if "event_log" in tables:
            for src, cnt in conn.execute(
                "SELECT source, COUNT(*) FROM event_log GROUP BY source"
            ).fetchall():
                if str(src).upper() == "MANUAL":
                    m.manual_events_logged = int(cnt)
                else:
                    m.system_events_logged += int(cnt)

        if "agent_event" in tables:
            ae_map = dict(
                conn.execute(
                    "SELECT event_type, COUNT(*) FROM agent_event GROUP BY event_type"
                ).fetchall()
            )
            m.borrow_count = int(ae_map.get("BORROW", 0))
            m.repay_count = int(ae_map.get("REPAY", 0))
            m.margin_call_count = int(ae_map.get("MARGIN_CALL", 0))
            m.forced_liq_count = int(ae_map.get("FORCED_LIQUIDATION", 0))
            m.bankruptcy_count = int(ae_map.get("BANKRUPTCY", 0))

        # Collect row counts on key persisted tables (always collect for scenario 04 or small DBs)
        inspect_tables = [
            "market_daily",
            "stock_daily",
            "agent_asset_daily",
            "holdings_snapshot",
            "holdings_delta",
            "trade_record",
            "agent_event",
            "event_log",
        ]
        total_rows = 0
        for tbl in inspect_tables:
            if tbl in tables:
                cnt = int(conn.execute(f"SELECT COUNT(*) FROM {tbl}").fetchone()[0])
                m.table_rows[tbl] = cnt
                total_rows += cnt
        m.total_db_rows = total_rows

        return m
    finally:
        conn.close()


# =============================================================================
# Plotting Functions (5 Academic Slide Dual-Panel Figures + Custom Fallback)
# =============================================================================
def plot_scenario_01(runs: List[RunMetrics], out_dir: str, fmt: str) -> List[str]:
    """Scenario 01: Algorithmic Complexity & Computational Throughput."""
    runs = sorted(runs, key=lambda r: r.num_agents)
    agents = np.array([r.num_agents for r in runs], dtype=float)
    agents_k = agents / 1000.0
    dur_s = np.array([r.duration_ms / 1000.0 for r in runs], dtype=float)
    cpu_s = np.array([r.process_cpu_time_ms / 1000.0 for r in runs], dtype=float)
    mem_mb = np.array([r.peak_process_mb for r in runs], dtype=float)
    peak_cpu = np.array([r.peak_cpu_load for r in runs], dtype=float)
    forced_liq = np.array([r.forced_liq_count for r in runs], dtype=float)

    fig, (ax1, ax2) = plt.subplots(1, 2, figsize=(13.5, 5.2))
    fig.suptitle("Algorithmic Scaling", fontsize=15, fontweight="bold", y=1.01)

    # Panel A: Runtime & Linear Scaling Fit
    style_axis(ax1)
    slope, intercept = np.polyfit(agents_k, dur_s, 1)
    y_pred = slope * agents_k + intercept
    ss_res = np.sum((dur_s - y_pred) ** 2)
    ss_tot = np.sum((dur_s - np.mean(dur_s)) ** 2)
    r2 = 1.0 - ss_res / ss_tot if ss_tot > 0 else 1.0

    ax1.plot(
        agents_k, dur_s, marker="o", markersize=8, linewidth=2.4,
        color=PALETTE["navy"], label="Wall Time", zorder=4,
    )
    ax1.plot(
        agents_k, cpu_s, marker="s", markersize=7, linewidth=2.0, linestyle="--",
        color=PALETTE["teal"], label="CPU Time", zorder=3,
    )
    ax1.plot(
        agents_k, y_pred, linestyle=":", linewidth=1.6, color=PALETTE["crimson"],
        label=f"Linear Fit ($R^2={r2:.4f}$)", zorder=2,
    )

    for x, y in zip(agents_k, dur_s):
        ax1.annotate(
            f"{y:.1f}s",
            xy=(x, y), xytext=(4, -14), textcoords="offset points",
            ha="center", va="top", fontsize=9, fontweight="bold", color=PALETTE["navy"],
        )

    ax1.set_title("Execution Time vs. Population Scale")
    ax1.set_xlabel("Active Agents (k)")
    ax1.set_ylabel("Time (s)")
    ax1.set_xticks(agents_k)
    ax1.set_xticklabels([f"{int(k)}k" for k in agents_k])
    ax1.set_ylim(-14, max(np.max(cpu_s), np.max(dur_s)) * 1.16)
    ax1.legend(loc="upper left")

    # Panel B: Process Memory & Peak CPU Utilization
    style_axis(ax2)
    l1 = ax2.plot(
        agents_k, mem_mb, marker="D", markersize=7.5, linewidth=2.3,
        color=PALETTE["purple"], label="Peak Memory (MB)", zorder=4,
    )
    for x, y in zip(agents_k, mem_mb):
        ax2.annotate(
            f"{y:.0f}", xy=(x, y), xytext=(0, 9), textcoords="offset points",
            ha="center", va="bottom", fontsize=9, color=PALETTE["purple"], fontweight="bold",
        )

    ax2_r = ax2.twinx()
    ax2_r.spines["top"].set_visible(False)
    cpu_vals = peak_cpu * 100.0 if np.max(peak_cpu) <= 1.0 else peak_cpu
    l3 = ax2_r.plot(
        agents_k, cpu_vals,
        marker="^", markersize=7.5, linewidth=2.0, linestyle="--",
        color=PALETTE["amber"], label="Peak CPU (%)", zorder=3,
    )
    for x, cp in zip(agents_k, cpu_vals):
        ax2_r.annotate(
            f"{cp:.1f}%", xy=(x, cp), xytext=(0, -14), textcoords="offset points",
            ha="center", va="top", fontsize=8.8, color="#9A6305", fontweight="bold",
        )

    ax2.set_title("Resource Utilization")
    ax2.set_xlabel("Active Agents (k)")
    ax2.set_ylabel("Peak Memory (MB)", color=PALETTE["purple"])
    ax2.tick_params(axis="y", labelcolor=PALETTE["purple"])
    ax2.set_xticks(agents_k)
    ax2.set_xticklabels([f"{int(k)}k" for k in agents_k])
    mem_span = max(np.max(mem_mb) - np.min(mem_mb), 100.0)
    ax2.set_ylim(np.min(mem_mb) - mem_span * 0.50, np.max(mem_mb) + mem_span * 0.45)
    ax2_r.set_ylabel("Peak CPU (%)", color="#9A6305")
    ax2_r.tick_params(axis="y", labelcolor="#9A6305")
    ax2_r.set_ylim(0, max(np.max(cpu_vals), 20.0) * 1.45)

    lines = l1 + l3
    ax2.legend(lines, [l.get_label() for l in lines], loc="upper left")

    fig.tight_layout()
    return save_figure(fig, os.path.join(out_dir, "boundary_01_complexity_throughput"), fmt)


def plot_scenario_02(runs: List[RunMetrics], out_dir: str, fmt: str) -> List[str]:
    """Scenario 02: Numerical Stability & Floating-Point Precision."""
    runs = sorted(runs, key=lambda r: r.simulation_days)
    longest = runs[-1]
    days_vec = np.array([r.simulation_days for r in runs], dtype=float)
    runtime_s = np.array([r.duration_ms / 1000.0 for r in runs], dtype=float)
    max_abs_ret = np.array([r.max_abs_log_ret * 100.0 for r in runs], dtype=float)
    price_span = np.array([r.close_max / max(r.close_min, 1e-9) for r in runs], dtype=float)
    nan_total = int(sum(r.non_finite_count + r.non_positive_stock_rows for r in runs))

    fig, (ax1, ax2) = plt.subplots(1, 2, figsize=(13.5, 5.2))
    fig.suptitle("Numerical Precision", fontsize=15, fontweight="bold", y=1.01)

    # Panel A: Longest-horizon Market Index trajectory
    style_axis(ax1)
    ax1.plot(
        longest.days_series, longest.close_series, linewidth=1.25,
        color=PALETTE["navy"], label=f"Market Index (NaN/Inf: {nan_total})",
    )
    ax1.fill_between(
        longest.days_series, longest.close_series, np.min(longest.close_series) * 0.96,
        color=PALETTE["sky"], alpha=0.12,
    )
    for horizon in days_vec[:-1]:
        ax1.axvline(horizon, color=PALETTE["gray"], linestyle=":", linewidth=1.0, alpha=0.8)

    ax1.set_title(f"Price Trajectory ({int(longest.simulation_days)} Days)")
    ax1.set_xlabel("Trading Day")
    ax1.set_ylabel("Market Composite Index")
    ax1.yaxis.set_major_formatter(ticker.FuncFormatter(lambda x, _: f"{x:,.0f}"))
    ax1.set_ylim(longest.close_min * 0.92, longest.close_max * 1.12)
    ax1.legend(loc="lower right")

    # Panel B: Long-run Monetary Pool Evolution & Runtime Scaling
    style_axis(ax2)
    t_days = longest.days_series
    ax2.plot(
        t_days, longest.agent_assets_series / 1e9, linewidth=2.1,
        color=PALETTE["navy"], label="Agent Assets (B)",
    )
    ax2.plot(
        t_days, longest.social_pool_series / 1e9, linewidth=2.0, linestyle="--",
        color=PALETTE["teal"], label="Social Pool (B)",
    )
    ax2.plot(
        t_days, longest.priv_savings_series / 1e9, linewidth=1.8, linestyle="-.",
        color=PALETTE["amber"], label="Private Savings (B)",
    )

    ax2_r = ax2.twinx()
    ax2_r.spines["top"].set_visible(False)
    ax2_r.scatter(
        days_vec, runtime_s, s=65, color=PALETTE["crimson"], zorder=5,
        label="Wall Time (s)",
    )
    ax2_r.plot(days_vec, runtime_s, color=PALETTE["crimson"], linewidth=1.3, alpha=0.65)
    for idx, (d, rt) in enumerate(zip(days_vec, runtime_s)):
        xy_off = (-20, 4) if idx == len(days_vec) - 1 else (0, 8)
        ax2_r.annotate(
            f"{rt:.0f}s", xy=(d, rt), xytext=xy_off, textcoords="offset points",
            ha="center", va="bottom", fontsize=8.8, color=PALETTE["crimson"], fontweight="bold",
            bbox=dict(boxstyle="round,pad=0.12", facecolor="white", edgecolor="none", alpha=0.82),
        )

    ax2.set_title("Liquidity Evolution")
    ax2.set_xlabel("Trading Day")
    ax2.set_ylabel("Capital (Billions)", color=PALETTE["navy"])
    ax2.set_ylim(0, max(np.max(longest.social_pool_series), np.max(longest.agent_assets_series)) / 1e9 * 1.18)
    ax2_r.set_ylabel("Wall Time (s)", color=PALETTE["crimson"])
    ax2_r.tick_params(axis="y", labelcolor=PALETTE["crimson"])
    ax2_r.set_ylim(0, np.max(runtime_s) * 1.25)

    h1, l1 = ax2.get_legend_handles_labels()
    h2, l2 = ax2_r.get_legend_handles_labels()
    ax2.legend(h1 + h2, l1 + l2, loc="upper left")

    fig.tight_layout()
    return save_figure(fig, os.path.join(out_dir, "boundary_02_numerical_stability"), fmt)


def plot_scenario_03(runs: List[RunMetrics], out_dir: str, fmt: str) -> List[str]:
    """Scenario 03: State Machine Deadlock & Systemic Depletion."""
    runs = sorted(runs, key=lambda r: r.max_leverage_ratio)
    levs = np.array([r.max_leverage_ratio for r in runs], dtype=float)
    bankruptcies = np.array([r.bankruptcy_count for r in runs], dtype=float)
    survival_pct = np.array([100.0 * r.min_active_agents / max(r.num_agents, 1) for r in runs], dtype=float)
    forced_k = np.array([r.forced_liq_count / 1000.0 for r in runs], dtype=float)

    fig, (ax1, ax2) = plt.subplots(1, 2, figsize=(13.5, 5.2))
    fig.suptitle("Systemic Depletion", fontsize=15, fontweight="bold", y=1.01)

    # Panel A: Survival Rate, Bankruptcies, Forced Liquidations vs Leverage
    style_axis(ax1)
    x_pos = np.arange(len(runs))
    width = 0.36
    b1 = ax1.bar(
        x_pos - width / 2, bankruptcies, width=width,
        color=PALETTE["crimson"], alpha=0.86, label="Bankruptcies", zorder=3,
    )
    for bar, val in zip(b1, bankruptcies):
        ax1.annotate(
            f"{int(val):,}", xy=(bar.get_x() + bar.get_width() / 2, val * 0.24),
            ha="center", va="center", fontsize=9, fontweight="bold", color="white",
        )

    ax1_r = ax1.twinx()
    ax1_r.spines["top"].set_visible(False)
    l_surv = ax1_r.plot(
        x_pos, survival_pct, marker="o", markersize=8, linewidth=2.4,
        color=PALETTE["navy"], label="Min Survival (%)", zorder=5,
    )
    l_fl = ax1_r.plot(
        x_pos, forced_k, marker="^", markersize=7.5, linewidth=2.1, linestyle="--",
        color=PALETTE["amber"], label="Liquidations (k)", zorder=4,
    )
    for idx, sv in enumerate(survival_pct):
        ax1_r.annotate(
            f"{sv:.1f}%", xy=(idx, sv), xytext=(0, -14), textcoords="offset points",
            ha="center", va="top", fontsize=8.8, fontweight="bold", color=PALETTE["navy"],
        )

    ax1.set_title("Liquidation Cascade")
    ax1.set_xlabel("Maximum Leverage Ratio")
    ax1.set_ylabel("Bankruptcies", color=PALETTE["crimson"])
    ax1.tick_params(axis="y", labelcolor=PALETTE["crimson"])
    ax1.set_xticks(x_pos)
    ax1.set_xticklabels([f"{int(l)}x" for l in levs])
    ax1.set_ylim(0, max(np.max(bankruptcies), 100.0) * 1.28)
    ax1_r.set_ylabel("Survival (%) / Liquidations (k)", color=PALETTE["navy"])
    ax1_r.set_ylim(0, max(115.0, np.max(forced_k) * 1.24))

    ax1.legend([b1] + l_surv + l_fl, [b1.get_label(), l_surv[0].get_label(), l_fl[0].get_label()], loc="upper left")

    # Panel B: Active Agents Trajectory over 200 Days
    style_axis(ax2)
    for idx, r in enumerate(runs):
        ax2.plot(
            r.days_series, r.active_series, linewidth=2.0,
            color=SERIES_COLORS[idx % len(SERIES_COLORS)],
            label=f"{int(r.max_leverage_ratio)}x Leverage",
        )

    for ev_day in (20, 50, 80):
        ax2.axvline(ev_day, color=PALETTE["slate"], linestyle="--", linewidth=1.1, alpha=0.65)

    ax2.set_title("Active Agent Trajectory")
    ax2.set_xlabel("Trading Day")
    ax2.set_ylabel("Active Agents")
    ax2.yaxis.set_major_formatter(ticker.FuncFormatter(lambda x, _: f"{x:,.0f}"))
    min_act = min(r.min_active_agents for r in runs)
    ax2.set_ylim(max(0, min_act - 240), runs[0].num_agents * 1.06)
    ax2.legend(loc="lower left", ncol=3, fontsize=8.8)

    fig.tight_layout()
    return save_figure(fig, os.path.join(out_dir, "boundary_03_state_machine_deadlock"), fmt)


def plot_scenario_04(runs: List[RunMetrics], out_dir: str, fmt: str) -> List[str]:
    """Scenario 04: Memory Footprint & SQLite I/O Persistence."""
    runs = sorted(runs, key=lambda r: r.simulation_days)
    days = np.array([r.simulation_days for r in runs], dtype=float)
    db_mb = np.array([r.db_size_mb for r in runs], dtype=float)
    total_rows_m = np.array([r.total_db_rows / 1e6 for r in runs], dtype=float)
    dur_s = np.array([r.duration_ms / 1000.0 for r in runs], dtype=float)
    heap_mb = np.array([r.peak_heap_mb for r in runs], dtype=float)
    proc_mb = np.array([r.peak_process_mb for r in runs], dtype=float)

    fig, (ax1, ax2) = plt.subplots(1, 2, figsize=(13.5, 5.2))
    fig.suptitle("Storage Scaling", fontsize=15, fontweight="bold", y=1.01)

    # Panel A: DB Size & Total Persisted Rows vs Horizon
    style_axis(ax1)
    slope_mb, _ = np.polyfit(days, db_mb, 1)
    b_size = ax1.bar(
        days, db_mb, width=85, color=PALETTE["sky"], alpha=0.80,
        edgecolor=PALETTE["navy"], linewidth=1.2,
        label=f"SQLite Size ({slope_mb:.2f} MB/day)", zorder=2,
    )
    for x, y in zip(days, db_mb):
        lbl = f"{y/1024:.2f} GB" if y >= 1024 else f"{y:.0f} MB"
        ax1.annotate(
            lbl, xy=(x, y), xytext=(0, 5), textcoords="offset points",
            ha="center", va="bottom", fontsize=9, fontweight="bold", color=PALETTE["navy"],
        )

    ax1_r = ax1.twinx()
    ax1_r.spines["top"].set_visible(False)
    l_rows = ax1_r.plot(
        days, total_rows_m, marker="o", markersize=8, linewidth=2.3,
        color=PALETTE["crimson"], label="Persisted Rows (M)", zorder=4,
    )
    for x, y in zip(days, total_rows_m):
        ax1_r.annotate(
            f"{y:.2f}M", xy=(x, y), xytext=(0, -14), textcoords="offset points",
            ha="center", va="top", fontsize=8.8, fontweight="bold", color=PALETTE["crimson"],
        )

    ax1.set_title("Database Growth")
    ax1.set_xlabel("Simulation Horizon (Days)")
    ax1.set_ylabel("Database Size (MB)", color=PALETTE["navy"])
    ax1.tick_params(axis="y", labelcolor=PALETTE["navy"])
    ax1.set_xticks(days)
    ax1.set_ylim(0, np.max(db_mb) * 1.24)
    ax1_r.set_ylabel("Persisted Rows (Millions)", color=PALETTE["crimson"])
    ax1_r.tick_params(axis="y", labelcolor=PALETTE["crimson"])
    ax1_r.set_ylim(0, np.max(total_rows_m) * 1.28)
    ax1.legend([b_size] + l_rows, [b_size.get_label(), l_rows[0].get_label()], loc="upper left")

    # Panel B: Wall-Clock Time & Bounded JVM/Process Memory
    style_axis(ax2)
    slope_s, _ = np.polyfit(days, dur_s, 1)
    l_time = ax2.plot(
        days, dur_s, marker="s", markersize=8, linewidth=2.4,
        color=PALETTE["navy"], label=f"Wall Time ({slope_s:.2f} s/day)", zorder=4,
    )
    for idx, (x, y) in enumerate(zip(days, dur_s)):
        xy_off = (10, -14) if idx < 2 else ((-14, 10) if idx == 2 else (0, 10))
        va_pos = "top" if idx < 2 else "bottom"
        ax2.annotate(
            f"{y:.0f}s", xy=(x, y), xytext=xy_off, textcoords="offset points",
            ha="center", va=va_pos, fontsize=9, fontweight="bold", color=PALETTE["navy"],
        )

    ax2_r = ax2.twinx()
    ax2_r.spines["top"].set_visible(False)
    l_proc = ax2_r.plot(
        days, proc_mb, marker="D", markersize=7, linewidth=2.1, linestyle="--",
        color=PALETTE["purple"], label="Peak RSS (MB)", zorder=3,
    )
    l_heap = ax2_r.plot(
        days, heap_mb, marker="^", markersize=7, linewidth=1.9, linestyle=":",
        color=PALETTE["teal"], label="Peak Heap (MB)", zorder=3,
    )

    ax2.set_title("Runtime Memory Profile")
    ax2.set_xlabel("Simulation Horizon (Days)")
    ax2.set_ylabel("Wall Time (s)", color=PALETTE["navy"])
    ax2.tick_params(axis="y", labelcolor=PALETTE["navy"])
    ax2.set_xticks(days)
    ax2.set_ylim(0, np.max(dur_s) * 1.24)
    ax2_r.set_ylabel("Peak Memory (MB)", color=PALETTE["purple"])
    ax2_r.tick_params(axis="y", labelcolor=PALETTE["purple"])
    mem_lo = min(np.min(heap_mb), np.min(proc_mb))
    mem_hi = max(np.max(heap_mb), np.max(proc_mb))
    ax2_r.set_ylim(mem_lo - 120, mem_hi + 180)
    lines = l_time + l_proc + l_heap
    ax2.legend(lines, [l.get_label() for l in lines], loc="upper left")

    fig.tight_layout()
    return save_figure(fig, os.path.join(out_dir, "boundary_04_memory_io_persistence"), fmt)


def plot_scenario_05(runs: List[RunMetrics], out_dir: str, fmt: str) -> List[str]:
    """Scenario 05: Policy & Shock Event Engine Stress."""
    def _ev_x(r: RunMetrics) -> int:
        return r.manual_event_count_cfg if r.manual_event_count_cfg > 0 else r.manual_events_logged

    runs = sorted(runs, key=_ev_x)
    ev_counts = np.array([_ev_x(r) for r in runs], dtype=float)
    forced_liq = np.array([r.forced_liq_count for r in runs], dtype=float)
    peak_cpu = np.array([r.peak_cpu_load for r in runs], dtype=float)
    drawdowns = np.array([r.max_drawdown_pct for r in runs], dtype=float)
    vols = np.array([r.daily_vol_pct for r in runs], dtype=float)
    dur_s = np.array([r.duration_ms / 1000.0 for r in runs], dtype=float)

    fig, (ax1, ax2) = plt.subplots(1, 2, figsize=(13.5, 5.2))
    fig.suptitle("Event Concurrency", fontsize=15, fontweight="bold", y=1.01)

    # Panel A: Forced Liquidation Surge & Peak CPU Load
    style_axis(ax1)
    x_pos = np.arange(len(runs))
    bars = ax1.bar(
        x_pos, forced_liq, width=0.52, color=PALETTE["crimson"], alpha=0.84,
        label="Forced Liquidations", zorder=2,
    )
    for bar, val in zip(bars, forced_liq):
        if val >= 1000:
            ax1.annotate(
                f"{int(val):,}", xy=(bar.get_x() + bar.get_width() / 2, val * 0.50),
                ha="center", va="center", fontsize=9.2, fontweight="bold", color="white",
            )
        else:
            ax1.annotate(
                f"{int(val):,}", xy=(bar.get_x() + bar.get_width() / 2, val),
                xytext=(0, 5), textcoords="offset points", ha="center", va="bottom",
                fontsize=9.2, fontweight="bold", color=PALETTE["crimson"],
            )

    ax1_r = ax1.twinx()
    ax1_r.spines["top"].set_visible(False)
    l_cpu = ax1_r.plot(
        x_pos, peak_cpu, marker="D", markersize=7.5, linewidth=2.2,
        color=PALETTE["navy"], label="Peak CPU (%)", zorder=4,
    )
    for idx, val in enumerate(peak_cpu):
        ax1_r.annotate(
            f"{val:.1f}%", xy=(idx, val), xytext=(0, 10), textcoords="offset points",
            ha="center", va="bottom", fontsize=8.8, fontweight="bold", color=PALETTE["navy"],
        )

    ratio = forced_liq[-1] / max(forced_liq[0], 1.0)
    ax1.set_title(f"Deleveraging Cascade ({ratio:.1f}x)")
    ax1.set_xlabel("Injected Events")
    ax1.set_ylabel("Forced Liquidations", color=PALETTE["crimson"])
    ax1.tick_params(axis="y", labelcolor=PALETTE["crimson"])
    ax1.set_xticks(x_pos)
    ax1.set_xticklabels([f"{int(e)}" for e in ev_counts])
    ax1.set_ylim(0, np.max(forced_liq) * 1.28)
    ax1_r.set_ylabel("Peak CPU (%)", color=PALETTE["navy"])
    ax1_r.tick_params(axis="y", labelcolor=PALETTE["navy"])
    ax1_r.set_ylim(0, max(np.max(peak_cpu), 10.0) * 1.22)
    ax1.legend([bars] + l_cpu, [bars.get_label(), l_cpu[0].get_label()], loc="upper left")

    # Panel B: Max Drawdown, Daily Volatility & Wall Time
    style_axis(ax2)
    l_dd = ax2.plot(
        x_pos, drawdowns, marker="o", markersize=8, linewidth=2.3,
        color=PALETTE["purple"], label="Max Drawdown (%)", zorder=4,
    )
    l_vol = ax2.plot(
        x_pos, vols, marker="s", markersize=7, linewidth=2.0, linestyle="--",
        color=PALETTE["teal"], label="Return Volatility (%)", zorder=3,
    )
    for idx, dd in enumerate(drawdowns):
        below = idx in (0, 2)
        ax2.annotate(
            f"{dd:.1f}%", xy=(idx, dd), xytext=(0, -15 if below else 8), textcoords="offset points",
            ha="center", va="top" if below else "bottom",
            fontsize=8.8, fontweight="bold", color=PALETTE["purple"],
        )

    ax2_r = ax2.twinx()
    ax2_r.spines["top"].set_visible(False)
    l_rt = ax2_r.plot(
        x_pos, dur_s, marker="^", markersize=7.5, linewidth=2.0, linestyle="-.",
        color=PALETTE["amber"], label="Wall Time (s)", zorder=3,
    )

    ax2.set_title("Market Fragility")
    ax2.set_xlabel("Injected Events")
    ax2.set_ylabel("Drawdown / Volatility (%)", color=PALETTE["purple"])
    ax2.set_xticks(x_pos)
    ax2.set_xticklabels([f"{int(e)}" for e in ev_counts])
    ax2.set_ylim(0, max(np.max(drawdowns), 10.0) * 1.28)
    ax2_r.set_ylabel("Wall Time (s)", color=PALETTE["amber"])
    ax2_r.tick_params(axis="y", labelcolor=PALETTE["amber"])
    ax2_r.set_ylim(0, np.max(dur_s) * 1.42)

    lines = l_dd + l_vol + l_rt
    ax2.legend(lines, [l.get_label() for l in lines], loc="lower left")

    fig.tight_layout()
    return save_figure(fig, os.path.join(out_dir, "boundary_05_event_engine_stress"), fmt)


def plot_custom_runs(runs: List[RunMetrics], out_dir: str, fmt: str) -> List[str]:
    """Generic diagnostic plot when user runs the script on custom or single .db file(s)."""
    if len(runs) == 1:
        r = runs[0]
        fig, (ax1, ax2) = plt.subplots(1, 2, figsize=(13.5, 5.0))
        fig.suptitle(
            f"Simulation Boundary Diagnostic: {r.sim_name}\n"
            f"Agents: {r.num_agents:,} | Stocks: {r.num_stocks} | Days: {r.simulation_days:,} | "
            f"Runtime: {r.duration_ms/1000:.2f}s | Peak RSS: {r.peak_process_mb:.0f} MB | Peak CPU: {r.peak_cpu_load:.1f}%",
            fontsize=12.5, fontweight="bold", y=1.02,
        )
        style_axis(ax1)
        ax1.plot(r.days_series, r.close_series, color=PALETTE["navy"], linewidth=1.8, label="Market Index")
        ax1.set_title("Market Composite Index Trajectory")
        ax1.set_xlabel("Trading Day")
        ax1.set_ylabel("Index Close")
        ax1.legend(loc="best")

        style_axis(ax2)
        ax2.plot(r.days_series, r.active_series, color=PALETTE["teal"], linewidth=2.0, label="Active Agents")
        ax2.set_title("Active Agents & Lifecycle Summary")
        ax2.set_xlabel("Trading Day")
        ax2.set_ylabel("Active Agents")
        info = (
            f"DB Size: {r.db_size_mb:.2f} MB\n"
            f"Margin Calls: {r.margin_call_count:,}\n"
            f"Liquidations: {r.forced_liq_count:,}\n"
            f"Bankruptcies: {r.bankruptcy_count:,}\n"
            f"NaN/Inf Errors: {r.non_finite_count}"
        )
        ax2.text(
            0.04, 0.94, info, transform=ax2.transAxes, va="top", fontsize=9.5,
            bbox=dict(boxstyle="round", facecolor="#F8F9F9", edgecolor=PALETTE["slate"]),
        )
        ax2.legend(loc="lower left")
        fig.tight_layout()
        safe = re.sub(r"[^A-Za-z0-9_-]+", "_", r.sim_name)
        return save_figure(fig, os.path.join(out_dir, f"diagnostic_{safe}"), fmt)

    # Multi-run custom comparison
    fig, (ax1, ax2) = plt.subplots(1, 2, figsize=(13.5, 5.2))
    fig.suptitle(
        "Multi-Run Telemetry & Stability Comparison",
        fontsize=14, fontweight="bold", y=1.02,
    )
    labels = [r.sim_name[:22] for r in runs]
    x = np.arange(len(runs))
    durs = [r.duration_ms / 1000.0 for r in runs]
    mems = [r.peak_process_mb for r in runs]

    style_axis(ax1)
    bars = ax1.bar(x, durs, color=PALETTE["navy"], alpha=0.84)
    ax1.set_title("Wall-Clock Runtime Comparison")
    ax1.set_ylabel("Seconds")
    ax1.set_xticks(x)
    ax1.set_xticklabels(labels, rotation=20, ha="right")
    for b, v in zip(bars, durs):
        ax1.annotate(f"{v:.1f}s", (b.get_x() + b.get_width() / 2, v), xytext=(0, 4),
                     textcoords="offset points", ha="center", fontsize=8.8)

    style_axis(ax2)
    bars2 = ax2.bar(x, mems, color=PALETTE["purple"], alpha=0.84)
    ax2.set_title("Peak Process Memory Comparison")
    ax2.set_ylabel("Memory (MB)")
    ax2.set_xticks(x)
    ax2.set_xticklabels(labels, rotation=20, ha="right")
    for b, v in zip(bars2, mems):
        ax2.annotate(f"{v:.0f}", (b.get_x() + b.get_width() / 2, v), xytext=(0, 4),
                     textcoords="offset points", ha="center", fontsize=8.8)

    fig.tight_layout()
    return save_figure(fig, os.path.join(out_dir, "custom_runs_comparison"), fmt)


# =============================================================================
# Summary Reports (CSV + Markdown)
# =============================================================================
def export_reports(all_runs: List[RunMetrics], out_dir: str) -> Tuple[str, str]:
    csv_path = os.path.join(out_dir, "boundary_summary.csv")
    md_path = os.path.join(out_dir, "boundary_report.md")

    fields = [
        "scenario_key", "filename", "sim_name", "num_agents", "num_stocks", "simulation_days",
        "max_leverage_ratio", "manual_events", "duration_s", "process_cpu_s",
        "peak_cpu_pct", "avg_cpu_pct", "peak_heap_mb", "peak_process_mb", "db_size_mb",
        "total_db_rows", "close_min", "close_max", "max_drawdown_pct", "daily_vol_pct",
        "min_active_agents", "end_active_agents", "margin_calls", "forced_liquidations",
        "bankruptcies", "non_finite_errors", "non_positive_stock_rows",
    ]
    ordered = sorted(all_runs, key=lambda r: (r.scenario_key, r.num_agents, r.simulation_days, r.max_leverage_ratio, r.manual_event_count_cfg, r.filename))

    with open(csv_path, "w", newline="", encoding="utf-8") as f:
        w = csv.DictWriter(f, fieldnames=fields)
        w.writeheader()
        for r in ordered:
            w.writerow({
                "scenario_key": r.scenario_key,
                "filename": r.filename,
                "sim_name": r.sim_name,
                "num_agents": r.num_agents,
                "num_stocks": r.num_stocks,
                "simulation_days": r.simulation_days,
                "max_leverage_ratio": r.max_leverage_ratio,
                "manual_events": r.manual_event_count_cfg or r.manual_events_logged,
                "duration_s": round(r.duration_ms / 1000.0, 2),
                "process_cpu_s": round(r.process_cpu_time_ms / 1000.0, 2),
                "peak_cpu_pct": round(r.peak_cpu_load, 2),
                "avg_cpu_pct": round(r.avg_cpu_load, 2),
                "peak_heap_mb": round(r.peak_heap_mb, 2),
                "peak_process_mb": round(r.peak_process_mb, 2),
                "db_size_mb": round(r.db_size_mb, 2),
                "total_db_rows": r.total_db_rows,
                "close_min": round(r.close_min, 2),
                "close_max": round(r.close_max, 2),
                "max_drawdown_pct": round(r.max_drawdown_pct, 2),
                "daily_vol_pct": round(r.daily_vol_pct, 3),
                "min_active_agents": r.min_active_agents,
                "end_active_agents": r.end_active_agents,
                "margin_calls": r.margin_call_count,
                "forced_liquidations": r.forced_liq_count,
                "bankruptcies": r.bankruptcy_count,
                "non_finite_errors": r.non_finite_count,
                "non_positive_stock_rows": r.non_positive_stock_rows,
            })

    with open(md_path, "w", encoding="utf-8") as f:
        f.write("# System Boundary Benchmark Summary\n\n")
        f.write("| Suite | Run | Agents | Days | Lev | Events | Runtime (s) | Peak CPU (%) | Peak RSS (MB) | DB (MB) | Bankrupt | Liquidations | Max DD (%) | NaN/Inf |\n")
        f.write("|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|\n")
        for r in ordered:
            f.write(
                f"| {r.scenario_key} | {r.sim_name} | {r.num_agents:,} | {r.simulation_days:,} | "
                f"{r.max_leverage_ratio:.1f}x | {r.manual_event_count_cfg or r.manual_events_logged} | "
                f"{r.duration_ms/1000.0:.2f} | {r.peak_cpu_load:.2f} | {r.peak_process_mb:.1f} | "
                f"{r.db_size_mb:.2f} | {r.bankruptcy_count:,} | {r.forced_liq_count:,} | "
                f"{r.max_drawdown_pct:.1f} | {r.non_finite_count + r.non_positive_stock_rows} |\n"
            )

    return csv_path, md_path


# =============================================================================
# Input Discovery & CLI Entrypoint
# =============================================================================
def discover_db_paths(inputs: Sequence[str]) -> List[str]:
    paths: List[str] = []
    if not inputs:
        candidates = []
        for base in ("output", ".", os.path.join("..", "output")):
            if os.path.isdir(base):
                b_hits = sorted(glob.glob(os.path.join(base, "Boundary_*.db")))
                if b_hits:
                    candidates.extend(b_hits)
                    break
                all_hits = sorted(glob.glob(os.path.join(base, "*.db")))
                if all_hits:
                    candidates.extend(all_hits)
                    break
        paths = candidates
    else:
        for item in inputs:
            if os.path.isdir(item):
                b_hits = sorted(glob.glob(os.path.join(item, "Boundary_*.db")))
                paths.extend(b_hits if b_hits else sorted(glob.glob(os.path.join(item, "*.db"))))
            else:
                matched = sorted(glob.glob(item))
                if matched:
                    paths.extend(matched)
                elif os.path.isfile(item):
                    paths.append(item)

    seen = set()
    unique: List[str] = []
    for p in paths:
        norm = os.path.abspath(p)
        if norm.lower().endswith(".db") and norm not in seen and os.path.isfile(norm):
            seen.add(norm)
            unique.append(norm)
    return unique


def main() -> int:
    parser = argparse.ArgumentParser(
        description="Analyze simulation SQLite databases and generate English boundary plots for academic slides."
    )
    parser.add_argument(
        "inputs",
        nargs="*",
        help="One or more .db files, glob patterns (e.g. output/Boundary_*.db), or directories. Omit to auto-discover.",
    )
    parser.add_argument(
        "--out-dir",
        default=None,
        help="Directory to write generated PNG/PDF plots and CSV/MD summaries (default: Analyze/boundary_plots).",
    )
    parser.add_argument(
        "--format",
        choices=("png", "pdf", "both"),
        default="both",
        help="Output figure format (default: both PNG and vector PDF).",
    )
    parser.add_argument(
        "--scenario",
        choices=("all", "01", "02", "03", "04", "05"),
        default="all",
        help="Plot only a specific boundary suite (default: all).",
    )
    args = parser.parse_args()

    db_paths = discover_db_paths(args.inputs)
    if not db_paths:
        print("Error: No SQLite .db files found from inputs or default output directories.")
        return 1

    script_dir = os.path.dirname(os.path.abspath(__file__))
    out_dir = args.out_dir or os.path.join(script_dir, "boundary_plots")
    os.makedirs(out_dir, exist_ok=True)

    configure_matplotlib_for_slides()

    print(f"Inspecting {len(db_paths)} SQLite database(s)...")
    runs: List[RunMetrics] = []
    for p in db_paths:
        m = load_run_metrics(p)
        if m is not None:
            runs.append(m)
            print(f"  [{m.scenario_key}] {m.filename:32s} | agents={m.num_agents:6d} | days={m.simulation_days:5d} | lev={m.max_leverage_ratio:4.1f}x | time={m.duration_ms/1000:7.2f}s | db={m.db_size_mb:7.2f} MB")

    if not runs:
        print("Error: No valid simulation databases containing simulation_meta & market_daily were found.")
        return 1

    grouped: Dict[str, List[RunMetrics]] = {}
    for r in runs:
        grouped.setdefault(r.scenario_key, []).append(r)

    plotters = {
        "01": plot_scenario_01,
        "02": plot_scenario_02,
        "03": plot_scenario_03,
        "04": plot_scenario_04,
        "05": plot_scenario_05,
    }

    generated_files: List[str] = []
    for key in ("01", "02", "03", "04", "05"):
        if args.scenario not in ("all", key):
            continue
        suite_runs = grouped.get(key, [])
        if len(suite_runs) >= 2:
            saved = plotters[key](suite_runs, out_dir, args.format)
            generated_files.extend(saved)
        elif len(suite_runs) == 1:
            saved = plot_custom_runs(suite_runs, out_dir, args.format)
            generated_files.extend(saved)

    if grouped.get("custom") and args.scenario == "all":
        generated_files.extend(plot_custom_runs(grouped["custom"], out_dir, args.format))

    csv_path, md_path = export_reports(runs, out_dir)
    print("\nGenerated artifacts:")
    for f in generated_files:
        print(f"  {f}")
    print(f"  {csv_path}")
    print(f"  {md_path}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
