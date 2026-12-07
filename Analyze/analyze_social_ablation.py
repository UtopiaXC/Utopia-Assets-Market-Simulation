#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Mechanism Ablation Analysis Script (Social Network & Trend Factor)
==================================================================
Supports both:
  - Pairwise ablation (2 .db files): e.g. Social+NoTrend vs Pure Fundamental,
    or Baseline vs NoSocial. Output prefix defaults to pairwise stem/prefix.
  - Full 2x2 Factorial comparison (3+ .db files): overlays all combinations
    (Baseline, NoSocial, NoTrend, NoSocialNoTrend) to compare which factor
    drives market volatility, drawdowns, liquidity, and forced liquidations.

Usage:
  python Analyze/analyze_social_ablation.py output/BaselineNoTrendSeed1024.db output/BaselineNoSocialNoTrendSeed1024.db --prefix notrend_vs_purefund
  python Analyze/analyze_social_ablation.py output/BaselineSeed1024.db output/BaselineNoSocialSeed1024.db output/BaselineNoTrendSeed1024.db output/BaselineNoSocialNoTrendSeed1024.db
"""

from __future__ import annotations

import argparse
import csv
import glob
import json
import os
import sqlite3
from dataclasses import dataclass
from typing import Dict, List, Sequence, Tuple

import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt
import matplotlib.ticker as ticker
import numpy as np


PALETTE = {
    "navy": "#1B4F72",
    "crimson": "#C0392B",
    "teal": "#117A65",
    "amber": "#D68910",
    "purple": "#6C3483",
    "slate": "#34495E",
    "gray": "#7F8C8D",
}

FACTOR_COLORS = [PALETTE["navy"], PALETTE["crimson"], PALETTE["teal"], PALETTE["amber"]]


def configure_matplotlib() -> None:
    plt.rcParams.update({
        "font.family": "sans-serif",
        "font.sans-serif": ["Arial", "DejaVu Sans", "Helvetica", "sans-serif"],
        "mathtext.default": "regular",
        "axes.unicode_minus": False,
        "figure.facecolor": "white",
        "axes.facecolor": "white",
        "axes.edgecolor": "#2C3E50",
        "axes.linewidth": 1.0,
        "axes.titlesize": 12.5,
        "axes.titleweight": "bold",
        "axes.labelsize": 10.8,
        "axes.labelweight": "bold",
        "xtick.labelsize": 9.8,
        "ytick.labelsize": 9.8,
        "legend.fontsize": 9.0,
        "legend.frameon": True,
        "legend.framealpha": 0.94,
        "legend.edgecolor": "#D5D8DC",
        "grid.color": "#D5D8DC",
        "grid.linestyle": "--",
        "grid.linewidth": 0.65,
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


@dataclass
class AblationRun:
    db_path: str
    name: str
    short_label: str
    seed: int
    social_weight_sum: float
    trend_weight_sum: float
    days: np.ndarray
    close: np.ndarray
    volume: np.ndarray
    active_agents: np.ndarray
    forced_liq_daily: np.ndarray
    bankrupt_daily: np.ndarray


def _make_short_label(name: str, soc_sum: float, trd_sum: float, wi_s: float, wi_t: float) -> str:
    if soc_sum > 0 and trd_sum > 0:
        return "Baseline (Social + Trend)"
    if soc_sum == 0 and trd_sum > 0:
        return "Trend Only (No Social)"
    if soc_sum > 0 and trd_sum == 0:
        return f"Social Only (w={wi_s:.1f})"
    if soc_sum == 0 and trd_sum == 0:
        return "Pure Fundamental"
    return name


def load_run(db_path: str) -> AblationRun:
    if not os.path.isfile(db_path):
        raise FileNotFoundError(f"Database file not found: {db_path}")
    conn = sqlite3.connect(db_path)
    try:
        meta_cols = [r[1] for r in conn.execute("PRAGMA table_info(simulation_meta)").fetchall()]
        meta_row = conn.execute("SELECT * FROM simulation_meta LIMIT 1").fetchone()
        meta = dict(zip(meta_cols, meta_row)) if meta_row else {}
        cfg = json.loads(meta["config_json"]) if meta.get("config_json") else {}

        name = str(cfg.get("simulationName") or os.path.splitext(os.path.basename(db_path))[0])
        seed = int(meta.get("seed") or cfg.get("seed") or 0)

        wi_s = float(cfg.get("valSocialWeightInst", 0.1))
        wr_s = float(cfg.get("valSocialWeightRetail", 0.25))
        wn_s = float(cfg.get("valSocialWeightNoise", 0.3))
        wi_t = float(cfg.get("valTrendWeightInst", 0.1))
        wr_t = float(cfg.get("valTrendWeightRetail", 0.25))
        wn_t = float(cfg.get("valTrendWeightNoise", 0.6))
        soc_sum = wi_s + wr_s + wn_s
        trd_sum = wi_t + wr_t + wn_t
        short_label = _make_short_label(name, soc_sum, trd_sum, wi_s, wi_t)

        md = conn.execute(
            "SELECT day, close, volume, active_agents FROM market_daily ORDER BY day ASC"
        ).fetchall()
        days = np.array([int(r[0]) for r in md], dtype=int)
        close = np.array([float(r[1]) for r in md], dtype=float)
        volume = np.array([float(r[2] or 0.0) for r in md], dtype=float)
        active = np.array([int(r[3] or 0) for r in md], dtype=int)

        fl_map: Dict[int, int] = {}
        bk_map: Dict[int, int] = {}
        tables = {r[0] for r in conn.execute("SELECT name FROM sqlite_master WHERE type='table'").fetchall()}
        if "agent_event" in tables:
            for d, etype, cnt in conn.execute(
                "SELECT day, event_type, COUNT(*) FROM agent_event WHERE event_type IN ('FORCED_LIQUIDATION','BANKRUPTCY') GROUP BY day, event_type"
            ).fetchall():
                if etype == "FORCED_LIQUIDATION":
                    fl_map[int(d)] = int(cnt)
                elif etype == "BANKRUPTCY":
                    bk_map[int(d)] = int(cnt)

        return AblationRun(
            db_path=db_path,
            name=name,
            short_label=short_label,
            seed=seed,
            social_weight_sum=soc_sum,
            trend_weight_sum=trd_sum,
            days=days,
            close=close,
            volume=volume,
            active_agents=active,
            forced_liq_daily=np.array([fl_map.get(int(d), 0) for d in days], dtype=int),
            bankrupt_daily=np.array([bk_map.get(int(d), 0) for d in days], dtype=int),
        )
    finally:
        conn.close()


def _rolling_vol_pct(close: np.ndarray, window: int = 20) -> np.ndarray:
    lr = np.diff(np.log(close)) * 100.0
    m = len(lr)
    out = np.zeros(m, dtype=float)
    for i in range(m):
        lo = max(0, i - window + 1)
        seg = lr[lo : i + 1]
        out[i] = float(np.std(seg, ddof=1)) if len(seg) > 1 else abs(float(seg[0]))
    return out


def _max_drawdown_pct(close: np.ndarray) -> float:
    peak = np.maximum.accumulate(close)
    return float(-np.min((close - peak) / peak) * 100.0)


def _compute_stats(run: AblationRun, n: int) -> dict:
    c = run.close[:n]
    v = run.volume[:n]
    a = run.active_agents[:n]
    fl = int(np.sum(run.forced_liq_daily[:n]))
    bk = int(np.sum(run.bankrupt_daily[:n]))
    lr = np.diff(np.log(c)) * 100.0
    return {
        "name": run.name,
        "label": run.short_label,
        "social_sum": run.social_weight_sum,
        "trend_sum": run.trend_weight_sum,
        "close_start": float(c[0]),
        "close_end": float(c[-1]),
        "close_min": float(np.min(c)),
        "close_max": float(np.max(c)),
        "vol_pct": float(np.std(lr, ddof=1)),
        "max_drawdown_pct": _max_drawdown_pct(c),
        "mean_volume": float(np.mean(v)),
        "max_volume": float(np.max(v)),
        "min_active": int(np.min(a)),
        "end_active": int(a[-1]),
        "bankruptcies": bk,
        "forced_liquidations": fl,
    }


def plot_pairwise(r_a: AblationRun, r_b: AblationRun, out_dir: str, prefix: str, fmt: str) -> Tuple[List[str], List[dict]]:
    # Order consistently: Social ON first, Social OFF second
    if r_a.social_weight_sum >= r_b.social_weight_sum:
        run1, run2 = r_a, r_b
    else:
        run1, run2 = r_b, r_a

    n = min(len(run1.days), len(run2.days))
    days = run1.days[:n]
    c1, c2 = run1.close[:n], run2.close[:n]
    v1, v2 = run1.volume[:n] / 1e6, run2.volume[:n] / 1e6
    b_roll, s_roll = _rolling_vol_pct(c1, 20)[4:], _rolling_vol_pct(c2, 20)[4:]
    r_days = days[5:]
    fl1 = np.cumsum(run1.forced_liq_daily[:n])
    fl2 = np.cumsum(run2.forced_liq_daily[:n])

    s1 = _compute_stats(run1, n)
    s2 = _compute_stats(run2, n)

    title = "Pure Social Effect" if (run1.trend_weight_sum == 0 and run2.trend_weight_sum == 0) else "Social Network Ablation"

    fig, axes = plt.subplots(2, 2, figsize=(13.5, 8.2))
    fig.suptitle(title, fontsize=15, fontweight="bold", y=0.995)

    # 1. Market Index Trajectory
    ax = axes[0, 0]
    style_axis(ax)
    ax.plot(days, c1, color=PALETTE["navy"], linewidth=2.1, label=run1.short_label)
    ax.plot(days, c2, color=PALETTE["crimson"], linewidth=2.0, label=run2.short_label)
    ax.set_title("Market Index Trajectory")
    ax.set_xlabel("Trading Day")
    ax.set_ylabel("Market Composite Index")
    ax.yaxis.set_major_formatter(ticker.FuncFormatter(lambda x, _: f"{x:,.0f}"))
    ax.set_ylim(min(np.min(c1), np.min(c2)) * 0.90, max(np.max(c1), np.max(c2)) * 1.12)
    ax.legend(loc="lower right")

    # 2. 20-Day Rolling Volatility
    ax = axes[0, 1]
    style_axis(ax)
    ax.plot(r_days, b_roll, color=PALETTE["navy"], linewidth=2.1, label=f"{run1.short_label} ({s1['vol_pct']:.2f}%)")
    ax.plot(r_days, s_roll, color=PALETTE["crimson"], linewidth=2.0, label=f"{run2.short_label} ({s2['vol_pct']:.2f}%)")
    ax.set_title("Rolling Volatility")
    ax.set_xlabel("Trading Day")
    ax.set_ylabel("20-Day Volatility (%)")
    ax.set_ylim(0, max(float(np.max(b_roll)), float(np.max(s_roll))) * 1.24)
    ax.legend(loc="upper right")

    # 3. Daily Trading Volume
    ax = axes[1, 0]
    style_axis(ax)
    ax.plot(days, v1, color=PALETTE["navy"], linewidth=1.7, alpha=0.88, label=f"{run1.short_label} ({s1['mean_volume']/1e6:.2f}M)")
    ax.plot(days, v2, color=PALETTE["crimson"], linewidth=1.7, alpha=0.82, label=f"{run2.short_label} ({s2['mean_volume']/1e6:.2f}M)")
    ax.set_title("Daily Trading Volume")
    ax.set_xlabel("Trading Day")
    ax.set_ylabel("Volume (Millions)")
    ax.set_ylim(0, max(float(np.max(v1)), float(np.max(v2))) * 1.22)
    ax.legend(loc="upper right")

    # 4. Cumulative Forced Liquidations
    ax = axes[1, 1]
    style_axis(ax)
    ax.plot(days, fl1, color=PALETTE["navy"], linewidth=2.2, label=f"{run1.short_label} ({int(fl1[-1]):,})")
    ax.plot(days, fl2, color=PALETTE["crimson"], linewidth=2.2, label=f"{run2.short_label} ({int(fl2[-1]):,})")
    ax.set_title("Cumulative Forced Liquidations")
    ax.set_xlabel("Trading Day")
    ax.set_ylabel("Cumulative Events")
    ax.set_ylim(0, max(float(fl1[-1]), float(fl2[-1]), 10.0) * 1.22)
    ax.legend(loc="upper left")

    fig.tight_layout(rect=[0, 0, 1, 0.96])
    saved = save_figure(fig, os.path.join(out_dir, prefix), fmt)
    return saved, [s1, s2]


def plot_factorial(runs: List[AblationRun], out_dir: str, prefix: str, fmt: str) -> Tuple[List[str], List[dict]]:
    # Sort from highest volatility mechanism down or canonical order:
    # NoSocial+Trend, Baseline(Social+Trend), PureFundamental, SocialOnly
    n = min(len(r.days) for r in runs)
    stats_list = [_compute_stats(r, n) for r in runs]
    paired = sorted(zip(runs, stats_list), key=lambda pair: -pair[1]["vol_pct"])
    runs_ord = [p[0] for p in paired]
    stats_ord = [p[1] for p in paired]
    days = runs_ord[0].days[:n]

    fig, axes = plt.subplots(2, 2, figsize=(13.5, 8.2))
    fig.suptitle("Factor Volatility Comparison", fontsize=15, fontweight="bold", y=0.995)

    # 1. Index Trajectories
    ax = axes[0, 0]
    style_axis(ax)
    lo, hi = 1e12, 0.0
    for idx, r in enumerate(runs_ord):
        c = r.close[:n]
        lo, hi = min(lo, float(np.min(c))), max(hi, float(np.max(c)))
        ax.plot(days, c, color=FACTOR_COLORS[idx % len(FACTOR_COLORS)], linewidth=1.9, label=r.short_label)
    ax.set_title("Market Index Trajectories")
    ax.set_xlabel("Trading Day")
    ax.set_ylabel("Market Composite Index")
    ax.yaxis.set_major_formatter(ticker.FuncFormatter(lambda x, _: f"{x:,.0f}"))
    ax.set_ylim(lo * 0.85, hi * 1.12)
    ax.legend(loc="lower right", ncol=2, fontsize=8.3)

    # 2. Rolling Volatility Comparison
    ax = axes[0, 1]
    style_axis(ax)
    max_rv = 0.0
    for idx, r in enumerate(runs_ord):
        rv = _rolling_vol_pct(r.close[:n], 20)[4:]
        max_rv = max(max_rv, float(np.max(rv)))
        ax.plot(days[5:], rv, color=FACTOR_COLORS[idx % len(FACTOR_COLORS)], linewidth=1.9, label=r.short_label)
    ax.set_title("Rolling Volatility")
    ax.set_xlabel("Trading Day")
    ax.set_ylabel("20-Day Volatility (%)")
    ax.set_ylim(0, max_rv * 1.18)
    ax.legend(loc="upper right", ncol=2, fontsize=8.3)

    # 3. Return Volatility & Max Drawdown Ranking
    ax = axes[1, 0]
    style_axis(ax)
    x = np.arange(len(runs_ord))
    vols = [s["vol_pct"] for s in stats_ord]
    mdds = [s["max_drawdown_pct"] for s in stats_ord]
    short_ticks = [s["label"].replace(" (Social + Trend)", "\n(Social+Trend)").replace(" (No Social)", "\n(No Social)") for s in stats_ord]

    b1 = ax.bar(x - 0.18, vols, width=0.35, color=PALETTE["crimson"], alpha=0.88, label="Daily Volatility (%)")
    for b, val in zip(b1, vols):
        ax.annotate(f"{val:.2f}%", (b.get_x() + b.get_width() / 2, val), xytext=(0, 4),
                    textcoords="offset points", ha="center", va="bottom", fontsize=8.8, fontweight="bold", color=PALETTE["crimson"])

    ax_r = ax.twinx()
    ax_r.spines["top"].set_visible(False)
    b2 = ax_r.bar(x + 0.18, mdds, width=0.35, color=PALETTE["navy"], alpha=0.84, label="Max Drawdown (%)")
    for b, val in zip(b2, mdds):
        ax_r.annotate(f"{val:.1f}%", (b.get_x() + b.get_width() / 2, val), xytext=(0, 4),
                      textcoords="offset points", ha="center", va="bottom", fontsize=8.8, fontweight="bold", color=PALETTE["navy"])

    ax.set_title("Volatility Magnitude")
    ax.set_xticks(x)
    ax.set_xticklabels(short_ticks, fontsize=8.8)
    ax.set_ylabel("Daily Return Volatility (%)", color=PALETTE["crimson"])
    ax.tick_params(axis="y", labelcolor=PALETTE["crimson"])
    ax.set_ylim(0, max(vols) * 1.32)
    ax_r.set_ylabel("Max Drawdown (%)", color=PALETTE["navy"])
    ax_r.tick_params(axis="y", labelcolor=PALETTE["navy"])
    ax_r.set_ylim(0, max(mdds) * 1.28)
    ax.legend([b1, b2], [b1.get_label(), b2.get_label()], loc="upper right")

    # 4. Mean Volume & Forced Liquidations
    ax = axes[1, 1]
    style_axis(ax)
    mvols = [s["mean_volume"] / 1e6 for s in stats_ord]
    fls = [s["forced_liquidations"] for s in stats_ord]

    bv = ax.bar(x - 0.18, mvols, width=0.35, color=PALETTE["teal"], alpha=0.86, label="Mean Daily Volume (M)")
    for b, val in zip(bv, mvols):
        ax.annotate(f"{val:.2f}M", (b.get_x() + b.get_width() / 2, val), xytext=(0, 4),
                    textcoords="offset points", ha="center", va="bottom", fontsize=8.8, fontweight="bold", color=PALETTE["teal"])

    ax_r2 = ax.twinx()
    ax_r2.spines["top"].set_visible(False)
    bf = ax_r2.bar(x + 0.18, fls, width=0.35, color=PALETTE["amber"], alpha=0.86, label="Forced Liquidations")
    for b, val in zip(bf, fls):
        ax_r2.annotate(f"{int(val):,}", (b.get_x() + b.get_width() / 2, val), xytext=(0, 4),
                       textcoords="offset points", ha="center", va="bottom", fontsize=8.8, fontweight="bold", color="#9A6305")

    ax.set_title("Turnover Stress Comparison")
    ax.set_xticks(x)
    ax.set_xticklabels(short_ticks, fontsize=8.8)
    ax.set_ylabel("Mean Daily Volume (M)", color=PALETTE["teal"])
    ax.tick_params(axis="y", labelcolor=PALETTE["teal"])
    ax.set_ylim(0, max(mvols) * 1.32)
    ax_r2.set_ylabel("Forced Liquidations", color="#9A6305")
    ax_r2.tick_params(axis="y", labelcolor="#9A6305")
    ax_r2.set_ylim(0, max(fls) * 1.26)
    ax.legend([bv, bf], [bv.get_label(), bf.get_label()], loc="upper right")

    fig.tight_layout(rect=[0, 0, 1, 0.96])
    saved = save_figure(fig, os.path.join(out_dir, prefix), fmt)
    return saved, stats_ord


def export_report(stats: List[dict], n_days: int, seed: int, out_dir: str, prefix: str) -> Tuple[str, str]:
    csv_path = os.path.join(out_dir, f"{prefix}_summary.csv")
    md_path = os.path.join(out_dir, f"{prefix}_report.md")
    fields = [
        "label", "name", "aligned_days", "close_end", "close_min", "close_max",
        "daily_vol_pct", "max_drawdown_pct", "mean_volume", "max_volume",
        "min_active", "end_active", "bankruptcies", "forced_liquidations",
    ]
    with open(csv_path, "w", newline="", encoding="utf-8") as f:
        w = csv.DictWriter(f, fieldnames=fields)
        w.writeheader()
        for d in stats:
            w.writerow({
                "label": d["label"],
                "name": d["name"],
                "aligned_days": n_days,
                "close_end": round(d["close_end"], 2),
                "close_min": round(d["close_min"], 2),
                "close_max": round(d["close_max"], 2),
                "daily_vol_pct": round(d["vol_pct"], 3),
                "max_drawdown_pct": round(d["max_drawdown_pct"], 2),
                "mean_volume": round(d["mean_volume"], 0),
                "max_volume": round(d["max_volume"], 0),
                "min_active": d["min_active"],
                "end_active": d["end_active"],
                "bankruptcies": d["bankruptcies"],
                "forced_liquidations": d["forced_liquidations"],
            })

    with open(md_path, "w", encoding="utf-8") as f:
        f.write(f"# Ablation Summary (Seed {seed}, Aligned Days 1-{n_days})\n\n")
        f.write("| Regime | Run | End Close | Volatility (%) | Max DD (%) | Mean Volume | Bankrupt | Liquidations |\n")
        f.write("|---|---|---:|---:|---:|---:|---:|---:|\n")
        for d in stats:
            f.write(
                f"| {d['label']} | {d['name']} | {d['close_end']:,.2f} | {d['vol_pct']:.3f}% | "
                f"{d['max_drawdown_pct']:.1f}% | {d['mean_volume']:,.0f} | {d['bankruptcies']} | {d['forced_liquidations']:,} |\n"
            )
    return csv_path, md_path


def discover_inputs(inputs: Sequence[str]) -> List[str]:
    files: List[str] = []
    if not inputs:
        for base_dir in ("output", ".", os.path.join("..", "output")):
            b = os.path.join(base_dir, "BaselineSeed1024.db")
            n = os.path.join(base_dir, "BaselineNoSocialSeed1024.db")
            if os.path.isfile(b) and os.path.isfile(n):
                return [b, n]
    else:
        for item in inputs:
            matched = sorted(glob.glob(item))
            if matched:
                files.extend(matched)
            elif os.path.isfile(item):
                files.append(item)
    return files


def main() -> int:
    parser = argparse.ArgumentParser(description="Analyze Social/Trend ablation (2 runs pairwise or 3-4 runs factorial).")
    parser.add_argument("inputs", nargs="*", help="Two or more SQLite .db paths.")
    parser.add_argument("--out-dir", default="Analyze/social_ablation_plots", help="Output directory.")
    parser.add_argument("--prefix", default=None, help="Output filename base.")
    parser.add_argument("--format", choices=("png", "pdf", "both"), default="both", help="Output format.")
    args = parser.parse_args()

    paths = discover_inputs(args.inputs)
    if len(paths) < 2:
        print("Error: Provide at least two .db files.")
        return 1

    runs = [load_run(p) for p in paths]
    os.makedirs(args.out_dir, exist_ok=True)
    configure_matplotlib()

    n_days = min(len(r.days) for r in runs)
    if len(runs) == 2:
        prefix = args.prefix or "social_ablation_comparison"
        saved, stats = plot_pairwise(runs[0], runs[1], args.out_dir, prefix, args.format)
    else:
        prefix = args.prefix or "factor_ablation_4way"
        saved, stats = plot_factorial(runs, args.out_dir, prefix, args.format)

    csv_path, md_path = export_report(stats, n_days, runs[0].seed, args.out_dir, prefix)
    print(f"Aligned {n_days} days (Seed {runs[0].seed}):")
    for s in stats:
        print(f"  {s['label']:26s} | vol={s['vol_pct']:.3f}% | mdd={s['max_drawdown_pct']:.1f}% | mean_vol={s['mean_volume']:,.0f} | bk={s['bankruptcies']} | fl={s['forced_liquidations']}")
    print("Generated artifacts:")
    for f in saved + [csv_path, md_path]:
        print(" ", os.path.abspath(f))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
