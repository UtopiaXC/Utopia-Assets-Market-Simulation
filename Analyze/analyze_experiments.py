#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Controlled Simulation Validation & Counterfactual Analysis Script
=================================================================
Generates English, academic-slide-ready dual-panel figures and verification tables
for four core ABM validation experiments from simulation SQLite databases:

  1. Deterministic Reproducibility   : Same seed repeated runs (e.g. Seed 1024 vs SeedTest)
  2. Exogenous Shock Validation      : Pre/post shock counterfactual (e.g. ShockDay30 vs Baseline)
  3. Policy Counterfactual Analysis  : Same seed, divergent policy regimes (5% vs 10% vs 20% Limit)
  4. Multi-Seed Stochastic Robustness: Cross-seed ensemble dispersion (e.g. Seeds 1025-1029)

General CLI usage:
  python Analyze/analyze_experiments.py output/Baseline*.db
  python Analyze/analyze_experiments.py
  python Analyze/analyze_experiments.py runA.db runB.db --mode repro
"""

from __future__ import annotations

import argparse
import csv
import glob
import json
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
# Academic Slide Aesthetics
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

MULTI_COLORS = ["#1B4F72", "#117A65", "#D68910", "#C0392B", "#6C3483", "#2E86C1"]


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
# Data Model & Loader
# =============================================================================
@dataclass
class ExperimentRun:
    db_path: str
    filename: str
    name: str
    seed: int
    simulation_days: int
    num_agents: int
    num_stocks: int
    price_limit_ratio: float
    events: List[Tuple[int, str, str, dict]] = field(default_factory=list)
    days: np.ndarray = field(default_factory=lambda: np.array([]))
    close: np.ndarray = field(default_factory=lambda: np.array([]))
    volume: np.ndarray = field(default_factory=lambda: np.array([]))
    turnover: np.ndarray = field(default_factory=lambda: np.array([]))
    amplitude: np.ndarray = field(default_factory=lambda: np.array([]))
    active_agents: np.ndarray = field(default_factory=lambda: np.array([]))
    trade_count: int = 0
    agent_events_by_day: Dict[int, Dict[str, int]] = field(default_factory=dict)


def load_experiment_run(db_path: str) -> Optional[ExperimentRun]:
    if not os.path.isfile(db_path):
        return None
    conn = sqlite3.connect(db_path)
    try:
        tables = {
            r[0] for r in conn.execute("SELECT name FROM sqlite_master WHERE type='table'").fetchall()
        }
        if "simulation_meta" not in tables or "market_daily" not in tables:
            return None

        meta_cols = [r[1] for r in conn.execute("PRAGMA table_info(simulation_meta)").fetchall()]
        meta_row = conn.execute("SELECT * FROM simulation_meta LIMIT 1").fetchone()
        if not meta_row:
            return None
        meta = dict(zip(meta_cols, meta_row))
        cfg = json.loads(meta["config_json"]) if meta.get("config_json") else {}

        filename = os.path.basename(db_path)
        stem = os.path.splitext(filename)[0]
        sim_name = str(cfg.get("simulationName") or stem)

        md = conn.execute(
            "SELECT day, close, volume, turnover, amplitude, active_agents FROM market_daily ORDER BY day ASC"
        ).fetchall()
        if not md:
            return None

        events = []
        if "event_log" in tables:
            for d, etype, src, pjson in conn.execute(
                "SELECT day, event_type, source, parameters_json FROM event_log ORDER BY day ASC"
            ).fetchall():
                try:
                    p = json.loads(pjson) if pjson else {}
                except Exception:
                    p = {}
                events.append((int(d), str(etype), str(src), p))

        tr_count = 0
        if "trade_record" in tables:
            tr_count = int(conn.execute("SELECT COUNT(*) FROM trade_record").fetchone()[0])

        ae_by_day: Dict[int, Dict[str, int]] = {}
        if "agent_event" in tables:
            for d, etype, cnt in conn.execute(
                "SELECT day, event_type, COUNT(*) FROM agent_event GROUP BY day, event_type"
            ).fetchall():
                ae_by_day.setdefault(int(d), {})[str(etype)] = int(cnt)

        return ExperimentRun(
            db_path=db_path,
            filename=filename,
            name=sim_name,
            seed=int(meta.get("seed") or cfg.get("seed") or 0),
            simulation_days=len(md),
            num_agents=int(meta.get("num_agents") or 0),
            num_stocks=int(meta.get("num_stocks") or 0),
            price_limit_ratio=float(cfg.get("priceLimitRatio") or 0.1),
            events=events,
            days=np.array([r[0] for r in md], dtype=int),
            close=np.array([float(r[1]) for r in md], dtype=float),
            volume=np.array([float(r[2] or 0.0) for r in md], dtype=float),
            turnover=np.array([float(r[3] or 0.0) for r in md], dtype=float),
            amplitude=np.array([float(r[4] or 0.0) for r in md], dtype=float),
            active_agents=np.array([int(r[5] or 0) for r in md], dtype=int),
            trade_count=tr_count,
            agent_events_by_day=ae_by_day,
        )
    finally:
        conn.close()


def _detect_event_day(run: ExperimentRun, fallback: int = 30) -> int:
    if run.events:
        return int(run.events[0][0])
    m = re.search(r"Day(\d+)", run.name, re.IGNORECASE)
    return int(m.group(1)) if m else fallback


def _policy_label(run: ExperimentRun) -> str:
    for _, etype, _, p in run.events:
        if "POLICY" in etype and "value" in p:
            pct = float(p["value"]) * 100.0
            return f"{pct:.0f}% Price Limit (Day 30)"
    m = re.search(r"LimitTo(\d+)", run.name, re.IGNORECASE)
    if m:
        return f"{m.group(1)}% Price Limit (Day 30)"
    return f"{run.price_limit_ratio*100:.0f}% Baseline Limit"


def _policy_sort_key(run: ExperimentRun) -> float:
    for _, etype, _, p in run.events:
        if "POLICY" in etype and "value" in p:
            return float(p["value"])
    m = re.search(r"LimitTo(\d+)", run.name, re.IGNORECASE)
    if m:
        return float(m.group(1)) / 100.0
    return run.price_limit_ratio


# =============================================================================
# Experiment Plotters
# =============================================================================
def plot_reproducibility(base: ExperimentRun, test: ExperimentRun, out_dir: str, fmt: str) -> List[str]:
    n = min(len(base.days), len(test.days))
    days = base.days[:n]
    c1, c2 = base.close[:n], test.close[:n]
    v1, v2 = base.volume[:n], test.volume[:n]
    diff_c = np.abs(c1 - c2)
    diff_v = np.abs(v1 - v2)
    max_dc = float(np.max(diff_c))
    max_dv = float(np.max(diff_v))

    fig, (ax1, ax2) = plt.subplots(1, 2, figsize=(13.5, 5.2))
    fig.suptitle("Deterministic Reproducibility", fontsize=15, fontweight="bold", y=1.01)

    # Panel A: Trajectory overlap
    style_axis(ax1)
    ax1.plot(days, c1, color=PALETTE["navy"], linewidth=2.6, alpha=0.85, label="Seed 1024 Run A")
    ax1.plot(days, c2, color=PALETTE["crimson"], linewidth=1.5, linestyle="--", label="Seed 1024 Run B")
    ax1.set_title("Market Index Trajectories")
    ax1.set_xlabel("Trading Day")
    ax1.set_ylabel("Market Composite Index")
    ax1.yaxis.set_major_formatter(ticker.FuncFormatter(lambda x, _: f"{x:,.0f}"))
    ax1.legend(loc="lower right")

    # Panel B: Daily Residual Difference
    style_axis(ax2)
    ax2.plot(days, diff_c, color=PALETTE["teal"], linewidth=2.2, label="$|\\Delta\\mathrm{Close}|$ (Max: %.2e)" % max_dc)
    ax2.scatter(days[::30], diff_c[::30], color=PALETTE["teal"], s=28, zorder=4)
    ax2.set_title("Pointwise Deviation")
    ax2.set_xlabel("Trading Day")
    ax2.set_ylabel("Absolute Residual")
    ax2.set_ylim(-0.05, 0.15 if max_dc == 0 else max_dc * 1.4)
    ax2.legend(loc="upper right")

    fig.tight_layout()
    return save_figure(fig, os.path.join(out_dir, "validation_01_reproducibility"), fmt)


def plot_shock_validation(base: ExperimentRun, shock: ExperimentRun, out_dir: str, fmt: str) -> List[str]:
    n = min(len(base.days), len(shock.days))
    ev_day = _detect_event_day(shock, 30)
    days = base.days[:n]
    cb, cs = base.close[:n], shock.close[:n]
    delta = cs - cb
    delta_pct = (delta / cb) * 100.0

    min_idx = int(np.argmin(delta))
    trough_day = int(days[min_idx])
    trough_diff = float(delta[min_idx])
    trough_pct = float(delta_pct[min_idx])

    pre_diff = float(np.max(np.abs(delta[days <= ev_day])))
    base_liq = sum(base.agent_events_by_day.get(d, {}).get("FORCED_LIQUIDATION", 0) for d in range(1, n + 1))
    shk_liq = sum(shock.agent_events_by_day.get(d, {}).get("FORCED_LIQUIDATION", 0) for d in range(1, n + 1))

    fig, (ax1, ax2) = plt.subplots(1, 2, figsize=(13.5, 5.2))
    fig.suptitle("Exogenous Shock Response", fontsize=15, fontweight="bold", y=1.01)

    # Panel A: Overlaid Index Trajectories
    style_axis(ax1)
    ax1.plot(days, cb, color=PALETTE["navy"], linewidth=2.2, label="Baseline")
    ax1.plot(days, cs, color=PALETTE["crimson"], linewidth=2.2, label="Day 30 Crash")
    ax1.fill_between(days, cb, cs, where=(days > ev_day), color=PALETTE["crimson"], alpha=0.14, label="Impact Gap")
    ax1.axvline(ev_day, color=PALETTE["slate"], linestyle="--", linewidth=1.3)

    ax1.annotate(
        f"D{trough_day}: {trough_diff:,.0f} ({trough_pct:.1f}%)",
        xy=(trough_day, cs[min_idx]), xytext=(trough_day + 10, cs[min_idx] - 220),
        arrowprops=dict(arrowstyle="->", color=PALETTE["crimson"], lw=1.4),
        fontsize=9, fontweight="bold", color=PALETTE["crimson"],
    )

    ax1.set_title("Market Index Response")
    ax1.set_xlabel("Trading Day")
    ax1.set_ylabel("Market Composite Index")
    ax1.yaxis.set_major_formatter(ticker.FuncFormatter(lambda x, _: f"{x:,.0f}"))
    ax1.set_ylim(min(np.min(cb), np.min(cs)) * 0.86, max(np.max(cb), np.max(cs)) * 1.12)
    ax1.legend(loc="lower right")

    # Panel B: Counterfactual Gap
    style_axis(ax2)
    ax2.axhline(0.0, color=PALETTE["slate"], linewidth=1.0)
    ax2.plot(days, delta, color=PALETTE["crimson"], linewidth=2.2, label="$\\Delta\\mathrm{Close}$")
    ax2.fill_between(days, 0.0, delta, where=(delta < 0), color=PALETTE["crimson"], alpha=0.18)
    ax2.axvline(ev_day, color=PALETTE["slate"], linestyle="--", linewidth=1.3)
    ax2.scatter([trough_day], [trough_diff], color=PALETTE["crimson"], s=65, zorder=5)

    ax2.set_title("Counterfactual Index Spread")
    ax2.set_xlabel("Trading Day")
    ax2.set_ylabel("$\\Delta\\mathrm{Close}$ (Points)")
    ax2.yaxis.set_major_formatter(ticker.FuncFormatter(lambda x, _: f"{x:,.0f}"))
    ax2.set_ylim(trough_diff * 1.25, max(200.0, np.max(delta) * 1.25))
    ax2.legend(loc="upper right")

    fig.tight_layout()
    return save_figure(fig, os.path.join(out_dir, "validation_02_shock_validation"), fmt)


def plot_policy_comparison(runs: List[ExperimentRun], out_dir: str, fmt: str) -> List[str]:
    runs = sorted(runs, key=_policy_sort_key)
    n = min(len(r.days) for r in runs)
    days = runs[0].days[:n]
    ev_day = max((_detect_event_day(r, 30) for r in runs if r.events), default=30)

    color_map = [PALETTE["teal"], PALETTE["navy"], PALETTE["crimson"], PALETTE["amber"]]

    fig, (ax1, ax2) = plt.subplots(1, 2, figsize=(13.5, 5.2))
    fig.suptitle("Price Limit Policy", fontsize=15, fontweight="bold", y=1.01)

    # Panel A: Overlaid Index Trajectories
    style_axis(ax1)
    max_y = 0.0
    min_y = 1e12
    for idx, r in enumerate(runs):
        c = r.close[:n]
        max_y = max(max_y, float(np.max(c)))
        min_y = min(min_y, float(np.min(c)))
        ax1.plot(days, c, color=color_map[idx % len(color_map)], linewidth=2.1, label=_policy_label(r))

    ax1.axvline(ev_day, color=PALETTE["slate"], linestyle="--", linewidth=1.3)
    ax1.set_title("Post-Policy Trajectories")
    ax1.set_xlabel("Trading Day")
    ax1.set_ylabel("Market Composite Index")
    ax1.yaxis.set_major_formatter(ticker.FuncFormatter(lambda x, _: f"{x:,.0f}"))
    ax1.set_ylim(min_y * 0.92, max_y * 1.12)
    ax1.legend(loc="lower right")

    # Panel B: Post-Day 30 Volatility vs Liquidity Trade-off
    style_axis(ax2)
    labels = []
    ret_vols = []
    max_amps = []
    mean_vols_m = []

    for r in runs:
        mask = r.days[:n] > ev_day
        post_c = r.close[:n][mask]
        post_amp = r.amplitude[:n][mask] * 100.0
        post_vol = r.volume[:n][mask] / 1e6
        log_r = np.diff(np.log(post_c)) * 100.0
        ret_vols.append(float(np.std(log_r, ddof=1)))
        max_amps.append(float(np.max(post_amp)))
        mean_vols_m.append(float(np.mean(post_vol)))
        pct = _policy_sort_key(r) * 100.0
        labels.append(f"{pct:.0f}% Limit")

    x = np.arange(len(runs))
    w = 0.28
    b1 = ax2.bar(x - w / 2, ret_vols, width=w, color=PALETTE["navy"], alpha=0.88, label="Daily Return Vol (%)")
    b2 = ax2.bar(x + w / 2, max_amps, width=w, color=PALETTE["amber"], alpha=0.88, label="Max Amplitude (%)")
    for b, val in zip(b1, ret_vols):
        ax2.annotate(f"{val:.2f}%", (b.get_x() + b.get_width() / 2, val), xytext=(0, 4),
                     textcoords="offset points", ha="center", va="bottom", fontsize=8.8, fontweight="bold", color=PALETTE["navy"])
    for b, val in zip(b2, max_amps):
        ax2.annotate(f"{val:.1f}%", (b.get_x() + b.get_width() / 2, val), xytext=(0, 4),
                     textcoords="offset points", ha="center", va="bottom", fontsize=8.8, fontweight="bold", color="#9A6305")

    ax2_r = ax2.twinx()
    ax2_r.spines["top"].set_visible(False)
    l_liq = ax2_r.plot(x, mean_vols_m, marker="D", markersize=8, linewidth=2.3, color=PALETTE["crimson"], label="Mean Volume (M)")
    for xi, mv in zip(x, mean_vols_m):
        ax2_r.annotate(f"{mv:.2f}M", (xi, mv), xytext=(0, 9), textcoords="offset points",
                       ha="center", va="bottom", fontsize=9.2, fontweight="bold", color=PALETTE["crimson"])

    ax2.set_title("Liquidity Volatility Trade-Off")
    ax2.set_xlabel("Price Limit Regime")
    ax2.set_ylabel("Volatility / Amplitude (%)", color=PALETTE["navy"])
    ax2.set_xticks(x)
    ax2.set_xticklabels(labels)
    ax2.set_ylim(0, max(max_amps) * 1.45)
    ax2_r.set_ylabel("Mean Daily Volume (M)", color=PALETTE["crimson"])
    ax2_r.tick_params(axis="y", labelcolor=PALETTE["crimson"])
    ax2_r.set_ylim(0, max(mean_vols_m) * 1.24)
    ax2.legend([b1, b2] + l_liq, [b1.get_label(), b2.get_label(), l_liq[0].get_label()], loc="upper left")

    fig.tight_layout()
    return save_figure(fig, os.path.join(out_dir, "validation_03_policy_comparison"), fmt)


def plot_multi_seed(runs: List[ExperimentRun], out_dir: str, fmt: str) -> List[str]:
    runs = sorted(runs, key=lambda r: r.seed)
    n = min(len(r.days) for r in runs)
    days = runs[0].days[:n]
    mat = np.vstack([r.close[:n] for r in runs])
    mean_c = np.mean(mat, axis=0)
    std_c = np.std(mat, axis=0, ddof=1)

    seeds = [str(r.seed) for r in runs]
    vols = []
    mdds = []
    for r in runs:
        c = r.close[:n]
        lr = np.diff(np.log(c)) * 100.0
        vols.append(float(np.std(lr, ddof=1)))
        pk = np.maximum.accumulate(c)
        mdds.append(float(-np.min((c - pk) / pk) * 100.0))

    fig, (ax1, ax2) = plt.subplots(1, 2, figsize=(13.5, 5.2))
    fig.suptitle("Multi-Seed Robustness", fontsize=15, fontweight="bold", y=1.01)

    # Panel A: 5 Seed Trajectories + Mean ± 1 SD Band
    style_axis(ax1)
    for idx, r in enumerate(runs):
        ax1.plot(days, r.close[:n], color=MULTI_COLORS[idx % len(MULTI_COLORS)], linewidth=1.45, alpha=0.82, label=f"Seed {r.seed}")
    ax1.fill_between(days, mean_c - std_c, mean_c + std_c, color=PALETTE["slate"], alpha=0.14, label="Mean $\\pm 1\\sigma$")
    ax1.plot(days, mean_c, color="#111111", linewidth=2.4, linestyle="--", label="Mean")
    ax1.set_title("Sample Trajectories")
    ax1.set_xlabel("Trading Day")
    ax1.set_ylabel("Market Composite Index")
    ax1.yaxis.set_major_formatter(ticker.FuncFormatter(lambda x, _: f"{x:,.0f}"))
    ax1.set_ylim(np.min(mat) * 0.90, np.max(mat) * 1.12)
    ax1.legend(loc="upper left", ncol=2, fontsize=8.8)

    # Panel B: Cross-Seed Stylized Stability
    style_axis(ax2)
    x = np.arange(len(runs))
    w = 0.36
    b1 = ax2.bar(x - w / 2, mdds, width=w, color=PALETTE["sky"], edgecolor=PALETTE["navy"], alpha=0.88, label="Max Drawdown (%)")
    for b, v in zip(b1, mdds):
        ax2.annotate(f"{v:.1f}%", (b.get_x() + b.get_width() / 2, v * 0.72),
                     ha="center", va="center", fontsize=8.8, fontweight="bold", color="white")

    ax2_r = ax2.twinx()
    ax2_r.spines["top"].set_visible(False)
    l_v = ax2_r.plot(x, vols, marker="o", markersize=8, linewidth=2.3, color=PALETTE["crimson"], label="Return Volatility (%)")
    mean_vol = float(np.mean(vols))
    sd_vol = float(np.std(vols, ddof=1)) if len(vols) > 1 else 0.0
    ax2_r.axhline(mean_vol, color=PALETTE["crimson"], linestyle=":", linewidth=1.4, label=f"Mean: {mean_vol:.2f}% $\\pm$ {sd_vol:.2f}%")
    for xi, v in zip(x, vols):
        ax2_r.annotate(f"{v:.2f}%", (xi, v), xytext=(0, 9), textcoords="offset points",
                       ha="center", va="bottom", fontsize=9.0, fontweight="bold", color=PALETTE["crimson"])

    ax2.set_title("Cross-Seed Volatility Invariance")
    ax2.set_xlabel("Random Seed")
    ax2.set_ylabel("Max Drawdown (%)", color=PALETTE["navy"])
    ax2.set_xticks(x)
    ax2.set_xticklabels([f"{s}" for s in seeds])
    ax2.set_ylim(0, max(mdds) * 1.32)
    ax2_r.set_ylabel("Daily Return Volatility (%)", color=PALETTE["crimson"])
    ax2_r.tick_params(axis="y", labelcolor=PALETTE["crimson"])
    ax2_r.set_ylim(0, max(vols) * 1.24)
    ax2.legend([b1] + l_v + [ax2_r.get_lines()[1]],
               [b1.get_label(), l_v[0].get_label(), ax2_r.get_lines()[1].get_label()],
               loc="lower left")

    fig.tight_layout()
    return save_figure(fig, os.path.join(out_dir, "validation_04_multi_seed_robustness"), fmt)


# =============================================================================
# Grouping, Reporting & CLI
# =============================================================================
def discover_db_paths(inputs: Sequence[str]) -> List[str]:
    paths: List[str] = []
    if not inputs:
        for base in ("output", ".", os.path.join("..", "output")):
            if os.path.isdir(base):
                hits = sorted(glob.glob(os.path.join(base, "Baseline*.db")))
                if hits:
                    paths.extend(hits)
                    break
    else:
        for item in inputs:
            if os.path.isdir(item):
                hits = sorted(glob.glob(os.path.join(item, "Baseline*.db")))
                paths.extend(hits if hits else sorted(glob.glob(os.path.join(item, "*.db"))))
            else:
                matched = sorted(glob.glob(item))
                if matched:
                    paths.extend(matched)
                elif os.path.isfile(item):
                    paths.append(item)

    seen = set()
    unique: List[str] = []
    for p in paths:
        ap = os.path.abspath(p)
        if ap.lower().endswith(".db") and ap not in seen and os.path.isfile(ap):
            seen.add(ap)
            unique.append(ap)
    return unique


def export_summary(runs: List[ExperimentRun], out_dir: str) -> Tuple[str, str]:
    csv_path = os.path.join(out_dir, "validation_summary.csv")
    md_path = os.path.join(out_dir, "validation_report.md")
    fields = [
        "name", "seed", "days", "price_limit_ratio", "events", "close_start",
        "close_end", "close_min", "close_max", "daily_vol_pct", "max_drawdown_pct",
        "mean_daily_vol_shares", "trades",
    ]
    with open(csv_path, "w", newline="", encoding="utf-8") as f:
        w = csv.DictWriter(f, fieldnames=fields)
        w.writeheader()
        for r in runs:
            lr = np.diff(np.log(r.close)) * 100.0 if len(r.close) > 1 else np.array([0.0])
            pk = np.maximum.accumulate(r.close)
            mdd = float(-np.min((r.close - pk) / pk) * 100.0)
            w.writerow({
                "name": r.name,
                "seed": r.seed,
                "days": r.simulation_days,
                "price_limit_ratio": r.price_limit_ratio,
                "events": len(r.events),
                "close_start": round(float(r.close[0]), 2),
                "close_end": round(float(r.close[-1]), 2),
                "close_min": round(float(np.min(r.close)), 2),
                "close_max": round(float(np.max(r.close)), 2),
                "daily_vol_pct": round(float(np.std(lr, ddof=1)), 3),
                "max_drawdown_pct": round(mdd, 2),
                "mean_daily_vol_shares": round(float(np.mean(r.volume)), 0),
                "trades": r.trade_count,
            })

    with open(md_path, "w", encoding="utf-8") as f:
        f.write("# Validation Experiments Summary\n\n")
        f.write("| Run | Seed | Days | Price Limit | Events | Close End | Daily Vol (%) | Max DD (%) | Mean Volume |\n")
        f.write("|---|---:|---:|---:|---:|---:|---:|---:|---:|\n")
        for r in runs:
            lr = np.diff(np.log(r.close)) * 100.0 if len(r.close) > 1 else np.array([0.0])
            pk = np.maximum.accumulate(r.close)
            mdd = float(-np.min((r.close - pk) / pk) * 100.0)
            f.write(
                f"| {r.name} | {r.seed} | {r.simulation_days} | {r.price_limit_ratio*100:.0f}% | "
                f"{len(r.events)} | {r.close[-1]:,.1f} | {np.std(lr, ddof=1):.2f} | "
                f"{mdd:.1f} | {np.mean(r.volume):,.0f} |\n"
            )
    return csv_path, md_path


def main() -> int:
    parser = argparse.ArgumentParser(
        description="Generate English academic slide plots for reproducibility, shock, policy, and multi-seed validation."
    )
    parser.add_argument(
        "inputs", nargs="*",
        help=".db files, globs (e.g. output/Baseline*.db), or directories. Omit to auto-discover Baseline*.db.",
    )
    parser.add_argument("--out-dir", default=None, help="Output directory (default: Analyze/validation_plots).")
    parser.add_argument("--format", choices=("png", "pdf", "both"), default="both", help="Output figure format.")
    parser.add_argument(
        "--mode", choices=("auto", "repro", "shock", "policy", "multiseed"), default="auto",
        help="Force a single comparison plot type or 'auto' to generate all detected validations.",
    )
    parser.add_argument("--baseline", default=None, help="Optional filename/path substring to select baseline DB.")
    args = parser.parse_args()

    db_paths = discover_db_paths(args.inputs)
    if not db_paths:
        print("Error: No matching SQLite .db files found.")
        return 1

    script_dir = os.path.dirname(os.path.abspath(__file__))
    out_dir = args.out_dir or os.path.join(script_dir, "validation_plots")
    os.makedirs(out_dir, exist_ok=True)
    configure_matplotlib_for_slides()

    runs: List[ExperimentRun] = []
    for p in db_paths:
        r = load_experiment_run(p)
        if r is not None:
            runs.append(r)
            print(f"  Loaded {r.filename:38s} | seed={r.seed} | days={r.simulation_days:3d} | events={len(r.events)}")

    if not runs:
        print("Error: No valid simulation databases loaded.")
        return 1

    if args.mode != "auto":
        generated = []
        if args.mode == "repro" and len(runs) >= 2:
            generated.extend(plot_reproducibility(runs[0], runs[1], out_dir, args.format))
        elif args.mode == "shock" and len(runs) >= 2:
            generated.extend(plot_shock_validation(runs[0], runs[1], out_dir, args.format))
        elif args.mode == "policy" and len(runs) >= 2:
            generated.extend(plot_policy_comparison(runs, out_dir, args.format))
        elif args.mode == "multiseed" and len(runs) >= 2:
            generated.extend(plot_multi_seed(runs, out_dir, args.format))
        else:
            print("Error: Need at least 2 compatible databases for the chosen mode.")
            return 1
        export_summary(runs, out_dir)
        for g in generated:
            print("Generated:", g)
        return 0

    # Auto-classify runs into the 4 experiments
    baseline: Optional[ExperimentRun] = None
    if args.baseline:
        for r in runs:
            if args.baseline.lower() in r.db_path.lower():
                baseline = r
                break
    if baseline is None:
        # Prefer explicit BaselineSeedXXXX (without Test/Shock/Policy) and longest clean same-seed base
        zero_ev = [r for r in runs if len(r.events) == 0 and "multiple" not in r.name.lower() and "seedtest" not in r.name.lower()]
        if zero_ev:
            baseline = sorted(zero_ev, key=lambda r: (-r.simulation_days, len(r.name)))[0]

    generated: List[str] = []
    if baseline is not None:
        same_seed = [r for r in runs if r.db_path != baseline.db_path and r.seed == baseline.seed]
        repro_cands = [r for r in same_seed if len(r.events) == 0]
        shock_cands = [
            r for r in same_seed
            if any("SHOCK" in e[1] for e in r.events) or "shock" in r.name.lower()
        ]
        policy_cands = [
            r for r in same_seed
            if any("POLICY" in e[1] for e in r.events) or "policy" in r.name.lower()
        ]

        if repro_cands:
            generated.extend(plot_reproducibility(baseline, repro_cands[0], out_dir, args.format))
        for sc in shock_cands:
            generated.extend(plot_shock_validation(baseline, sc, out_dir, args.format))
        if policy_cands:
            generated.extend(plot_policy_comparison([baseline] + policy_cands, out_dir, args.format))

    multi_cands = [
        r for r in runs
        if ("multiple" in r.name.lower() or (baseline is not None and r.seed != baseline.seed and len(r.events) == 0))
    ]
    if len(multi_cands) >= 2:
        generated.extend(plot_multi_seed(multi_cands, out_dir, args.format))

    csv_path, md_path = export_summary(runs, out_dir)
    print("\nGenerated artifacts:")
    for f in generated:
        print(f"  {f}")
    print(f"  {csv_path}")
    print(f"  {md_path}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
