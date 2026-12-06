#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Empirical Stylized Facts Validation for Utopia Assets Market Simulation
=======================================================================
Generates English, academic-slide-ready 2x2 four-panel figures matching
the four validation modules in StylizedFactsService.java / Validation.vue:

  1. Leptokurtic Returns   (Q-Q Plot, Density vs Gaussian, Log-Log Tail CCDF, Outlier Timeline)
  2. Volatility Clustering (Raw ACF, Nonlinear ACF, 20d Rolling Volatility, ARCH Lag-1 Phase Space)
  3. Leverage Effect       (Lead-Lag L(tau), News Impact Curve, Post-Shock Trajectory, Normalized Leverage)
  4. Mean Reversion        (Price vs Fundamental, OU Phase Space, Deviation ACF, Mispricing Convergence)

Usage:
  python Analyze/plot_validation.py output/BaselineSeed1024.db
  python Analyze/plot_validation.py [path_to_db] [-s STOCK_ID] [--warmup 0] [-o Analyze/figures]
"""

from __future__ import annotations

import argparse
import glob
import json
import math
import os
import sqlite3
from typing import Dict, List, Optional, Tuple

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
        "legend.fontsize": 9.2,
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


# =============================================================================
# Statistical Helpers (matching StylizedFactsService.java)
# =============================================================================
def probit(p: float) -> float:
    if p <= 0.0:
        return -10.0
    if p >= 1.0:
        return 10.0
    a = (
        -3.969683028665376e01, 2.209460984245205e02,
        -2.759285104469687e02, 1.383577518672690e02,
        -3.066479806614716e01, 2.506628277459239e00,
    )
    b = (
        -5.447609879822406e01, 1.615858368580409e02,
        -1.556989798598866e02, 6.680131188771972e01,
        -1.328068155288572e01,
    )
    c = (
        -7.784894002430293e-03, -3.223964580411365e-01,
        -2.400758277161838e00, -2.549732539343734e00,
        4.374664141464968e00, 2.938163982698783e00,
    )
    d = (
        7.784695709041462e-03, 3.224671290700398e-01,
        2.445134137142996e00, 3.754408661907416e00,
    )
    p_low = 0.02425
    p_high = 1.0 - p_low
    if p < p_low:
        q = math.sqrt(-2.0 * math.log(p))
        return (((((c[0] * q + c[1]) * q + c[2]) * q + c[3]) * q + c[4]) * q + c[5]) / (
            (((d[0] * q + d[1]) * q + d[2]) * q + d[3]) * q + 1.0
        )
    if p > p_high:
        q = math.sqrt(-2.0 * math.log(1.0 - p))
        return -(((((c[0] * q + c[1]) * q + c[2]) * q + c[3]) * q + c[4]) * q + c[5]) / (
            (((d[0] * q + d[1]) * q + d[2]) * q + d[3]) * q + 1.0
        )
    q = p - 0.5
    r = q * q
    return (((((a[0] * r + a[1]) * r + a[2]) * r + a[3]) * r + a[4]) * r + a[5]) * q / (
        (((((b[0] * r + b[1]) * r + b[2]) * r + b[3]) * r + b[4]) * r + 1.0)
    )


def normal_cdf(z: float) -> float:
    return 0.5 * (1.0 + math.erf(z / math.sqrt(2.0)))


def chi_square_survival(x: float, df: int) -> float:
    if x <= 0.0:
        return 1.0
    if df == 2:
        return math.exp(-x / 2.0)
    a = df / 2.0
    z = x / 2.0
    if z < a + 1.0:
        s = 1.0 / a
        term = s
        for n in range(1, 200):
            term *= z / (a + n)
            s += term
            if abs(term) < abs(s) * 1e-15:
                break
        return max(0.0, 1.0 - s * math.exp(-z + a * math.log(z) - math.lgamma(a)))
    tiny = 1e-30
    b = z + 1.0 - a
    c = 1.0 / tiny
    d = 1.0 / b
    h = d
    for i in range(1, 200):
        an = -i * (i - a)
        b += 2.0
        d = an * d + b
        if abs(d) < tiny:
            d = tiny
        c = b + an / c
        if abs(c) < tiny:
            c = tiny
        d = 1.0 / d
        delta = d * c
        h *= delta
        if abs(delta - 1.0) < 1e-15:
            break
    return max(0.0, math.exp(-z + a * math.log(z) - math.lgamma(a)) * h)


def compute_sample_acf(series: np.ndarray, nlags: int) -> np.ndarray:
    n = len(series)
    mean = float(np.mean(series))
    var = max(1e-14, float(np.mean((series - mean) ** 2)))
    out = []
    for k in range(1, nlags + 1):
        if k >= n:
            out.append(0.0)
        else:
            cov = float(np.sum((series[k:] - mean) * (series[:-k] - mean))) / n
            out.append(cov / var)
    return np.array(out, dtype=float)


def fit_side_nic(z_arr: np.ndarray, y_arr: np.ndarray, z_start: float, z_end: float) -> Tuple[np.ndarray, np.ndarray]:
    if len(z_arr) < 6 or z_end <= z_start:
        return np.array([]), np.array([])
    X = np.column_stack([np.ones(len(z_arr)), z_arr, z_arr ** 2])
    beta = np.linalg.lstsq(X, y_arr, rcond=None)[0]
    zs = np.linspace(z_start, z_end, 40)
    ys = np.maximum(0.0, beta[0] + beta[1] * zs + beta[2] * (zs ** 2))
    return zs, ys


# =============================================================================
# Data Loader
# =============================================================================
def _compute_stock_fundamental(st_row, eps: Optional[float], net_assets: Optional[float], cfg: dict, sectors: dict) -> float:
    _, _, sec_id, _, init_na, init_eps, growth = st_row
    bps = float(net_assets) if net_assets is not None else float(init_na or 0.0)
    ep = float(eps) if eps is not None else float(init_eps or 0.0)
    pb_val = bps * float(cfg.get("pbMultiplier", 2.0))
    pe_val = ep * float(cfg.get("peMultiplier", 15.0)) if ep > 0.0 else 0.0
    base_val = (pb_val + pe_val) / 2.0 if pe_val > 0.0 else pb_val
    g_mult = 1.0 + max(-0.90, float(growth or 0.0))
    sec_name = (sectors.get(sec_id, "") or "").upper()
    bonus_map = {
        "TECH": float(cfg.get("sectorBonusTech", 1.2)),
        "HEALTHCARE": float(cfg.get("sectorBonusHealthcare", 1.15)),
        "CONSUMER": float(cfg.get("sectorBonusConsumer", 1.05)),
        "FINANCE": float(cfg.get("sectorBonusFinance", 0.95)),
        "INDUSTRY": float(cfg.get("sectorBonusIndustry", 1.0)),
        "ENERGY": float(cfg.get("sectorBonusEnergy", 0.9)),
    }
    return max(0.01, base_val * g_mult * bonus_map.get(sec_name, 1.0))


def load_series(db_path: str, stock_id: Optional[int] = None, warmup: int = 0) -> Tuple[np.ndarray, np.ndarray, np.ndarray]:
    if not os.path.isfile(db_path):
        raise FileNotFoundError(f"Database file not found: {db_path}")
    conn = sqlite3.connect(db_path)
    try:
        meta_cols = [r[1] for r in conn.execute("PRAGMA table_info(simulation_meta)").fetchall()]
        meta_row = conn.execute("SELECT * FROM simulation_meta LIMIT 1").fetchone()
        cfg = {}
        if meta_row:
            meta = dict(zip(meta_cols, meta_row))
            if meta.get("config_json"):
                cfg = json.loads(meta["config_json"])

        stocks = {
            r[0]: r
            for r in conn.execute(
                "SELECT id, stock_code, sector_id, liquid_shares, initial_net_assets, initial_eps, earnings_growth FROM stock"
            ).fetchall()
        }
        sectors = {r[0]: r[1] for r in conn.execute("SELECT id, name FROM sector").fetchall()}

        if stock_id is not None and stock_id >= 0:
            st = stocks.get(stock_id)
            rows = conn.execute(
                "SELECT day, close, eps, net_assets FROM stock_daily WHERE stock_id = ? AND close > 0 ORDER BY day ASC",
                (stock_id,),
            ).fetchall()
            days = np.array([r[0] for r in rows], dtype=int)
            prices = np.array([float(r[1]) for r in rows], dtype=float)
            funds = np.array(
                [_compute_stock_fundamental(st, r[2], r[3], cfg, sectors) if st else float(r[1]) for r in rows],
                dtype=float,
            )
        else:
            cap_ratio: Dict[int, List[float]] = {}
            for d, sid, close, eps, na in conn.execute(
                "SELECT day, stock_id, close, eps, net_assets FROM stock_daily WHERE close > 0"
            ).fetchall():
                st = stocks.get(sid)
                if not st:
                    continue
                liq = float(st[3]) if (st[3] and st[3] > 0) else 1.0
                fv = _compute_stock_fundamental(st, eps, na, cfg, sectors)
                pair = cap_ratio.setdefault(int(d), [0.0, 0.0])
                pair[0] += float(close) * liq
                pair[1] += fv * liq

            md_rows = conn.execute(
                "SELECT day, close FROM market_daily WHERE close > 0 ORDER BY day ASC"
            ).fetchall()
            days = np.array([r[0] for r in md_rows], dtype=int)
            prices = np.array([float(r[1]) for r in md_rows], dtype=float)
            funds = np.array(
                [
                    float(r[1]) * (cap_ratio[int(r[0])][1] / cap_ratio[int(r[0])][0])
                    if int(r[0]) in cap_ratio and cap_ratio[int(r[0])][0] > 0
                    else float(r[1])
                    for r in md_rows
                ],
                dtype=float,
            )

        if warmup > 0 and len(days) > warmup + 6:
            days = days[warmup:]
            prices = prices[warmup:]
            funds = funds[warmup:]
        return days, prices, funds
    finally:
        conn.close()


# =============================================================================
# Four Stylized Fact Plots (2x2 Layout, Clean Titles, MathText, Minimal Text)
# =============================================================================
def plot_fat_tails(days: np.ndarray, returns: np.ndarray, out_base: str, fmt: str) -> List[str]:
    n = len(returns)
    mean_r = float(np.mean(returns))
    std_r = max(1e-12, float(np.std(returns, ddof=0)))
    std_returns = (returns - mean_r) / std_r
    skew = float(np.mean(std_returns ** 3))
    ekurt = float(np.mean(std_returns ** 4) - 3.0)
    jb = (n / 6.0) * (skew ** 2 + (ekurt ** 2) / 4.0)
    jb_p = math.exp(-jb / 2.0)

    sorted_std = np.sort(std_returns)
    theo_q = np.array([probit((i + 0.5) / n) for i in range(n)], dtype=float)
    min_q = float(min(theo_q[0], sorted_std[0]))
    max_q = float(max(theo_q[-1], sorted_std[-1]))

    fig, axes = plt.subplots(2, 2, figsize=(13.5, 8.2))
    fig.suptitle("Leptokurtic Returns", fontsize=15, fontweight="bold", y=0.995)

    # 1. Normal Q-Q Plot
    ax = axes[0, 0]
    style_axis(ax)
    ax.scatter(theo_q, sorted_std, color=PALETTE["navy"], s=16, alpha=0.72, edgecolors="none", label="Sample Quantiles")
    ax.plot([min_q, max_q], [min_q, max_q], color=PALETTE["crimson"], linestyle="--", linewidth=1.8, label="Gaussian Reference")
    ax.set_title("Normal Q-Q Plot")
    ax.set_xlabel("Theoretical Quantile (z)")
    ax.set_ylabel("Standardized Sample Quantile")
    ax.legend(loc="upper left")

    # 2. Return Density vs Gaussian PDF
    ax = axes[0, 1]
    style_axis(ax)
    ret_pct = returns * 100.0
    mean_pct, std_pct = mean_r * 100.0, std_r * 100.0
    bins = np.linspace(float(np.min(ret_pct)), float(np.max(ret_pct)), 34)
    ax.hist(ret_pct, bins=bins, density=True, color=PALETTE["sky"], alpha=0.68,
            edgecolor=PALETTE["navy"], linewidth=0.7, label="Sample Density")
    xs = np.linspace(float(np.min(ret_pct)), float(np.max(ret_pct)), 200)
    norm_pdf = (1.0 / (std_pct * math.sqrt(2.0 * math.pi))) * np.exp(-0.5 * ((xs - mean_pct) / std_pct) ** 2)
    ax.plot(xs, norm_pdf, color=PALETTE["crimson"], linewidth=2.1, label="Gaussian Fit")
    ax.set_title("Return Distribution")
    ax.set_xlabel("Daily Log Return (%)")
    ax.set_ylabel("Probability Density")
    ax.legend(loc="upper left")

    # 3. Log-Log Tail CCDF
    ax = axes[1, 0]
    style_axis(ax)
    abs_sorted = np.sort(np.abs(returns))
    step = max(1, n // 70)
    ccdf_x, ccdf_emp, ccdf_norm = [], [], []
    for i in range(0, n, step):
        xv = float(abs_sorted[i])
        if xv <= 1e-6:
            continue
        ccdf_x.append(xv * 100.0)
        ccdf_emp.append(float(n - i) / n)
        ccdf_norm.append(max(1e-8, 2.0 * (1.0 - normal_cdf(xv / std_r))))
    ax.loglog(ccdf_x, ccdf_emp, color=PALETTE["navy"], linewidth=2.2, marker="o", markersize=3.5, label="Empirical CCDF")
    ax.loglog(ccdf_x, ccdf_norm, color=PALETTE["crimson"], linewidth=2.0, linestyle="--", label="Gaussian CCDF")
    ax.set_title("Tail CCDF Log-Log Scale")
    ax.set_xlabel(r"Return Magnitude $|R|$ (%)")
    ax.set_ylabel(r"$P(|R| > x)$")
    ax.set_ylim(1e-4, 1.3)
    ax.legend(loc="lower left")

    # 4. Daily Returns & >3 sigma Outliers
    ax = axes[1, 1]
    style_axis(ax)
    ret_days = days[1:]
    th = 3.0 * std_pct
    out_mask = np.abs(ret_pct - mean_pct) > th
    ax.axhline(0.0, color="#2C3E50", linewidth=0.8)
    ax.axhline(th, color=PALETTE["crimson"], linestyle="--", linewidth=1.2, label=r"$\pm 3\sigma$ Threshold")
    ax.axhline(-th, color=PALETTE["crimson"], linestyle="--", linewidth=1.2)
    ax.scatter(ret_days[~out_mask], ret_pct[~out_mask], s=10, color=PALETTE["sky"], alpha=0.65, edgecolors="none", label="Regular Returns")
    ax.scatter(ret_days[out_mask], ret_pct[out_mask], s=28, color=PALETTE["crimson"], zorder=4, label=f"Outliers ({int(np.sum(out_mask))})")
    ax.set_title("Daily Log Returns")
    ax.set_xlabel("Trading Day")
    ax.set_ylabel("Log Return (%)")
    ax.set_ylim(float(np.min(ret_pct)) * 1.12, float(np.max(ret_pct)) * 1.32)
    ax.legend(loc="upper right", ncol=3, fontsize=8.2)

    fig.tight_layout(rect=[0, 0, 1, 0.96])
    saved = save_figure(fig, f"{out_base}_01_fat_tails", fmt)
    print(f"[1/4] Fat Tails: ExcessKurt={ekurt:.4f}, Skew={skew:.4f}, JB={jb:.2f}, p={jb_p:.2e}, Outliers={int(np.sum(out_mask))}")
    return saved


def plot_volatility_clustering(days: np.ndarray, returns: np.ndarray, out_base: str, fmt: str) -> List[str]:
    n = len(returns)
    nlags = min(40, max(5, n // 4))
    abs_r = np.abs(returns)
    sq_r = returns ** 2
    raw_acf = compute_sample_acf(returns, nlags)
    abs_acf = compute_sample_acf(abs_r, nlags)
    sq_acf = compute_sample_acf(sq_r, nlags)
    lags = np.arange(1, nlags + 1)
    ci = 1.96 / math.sqrt(n)

    mean_r = float(np.mean(returns))
    e2 = (returns - mean_r) ** 2
    p_lags = min(5, max(1, n // 15))
    m = n - p_lags
    X = np.ones((m, p_lags + 1))
    for j in range(1, p_lags + 1):
        X[:, j] = e2[p_lags - j : n - j]
    y = e2[p_lags:]
    beta = np.linalg.lstsq(X, y, rcond=None)[0]
    rss = float(np.sum((y - X @ beta) ** 2))
    tss = float(np.sum((y - np.mean(y)) ** 2))
    lm_stat = m * max(0.0, min(1.0, 1.0 - rss / max(tss, 1e-18)))
    lm_p = chi_square_survival(lm_stat, p_lags)

    win = min(20, max(5, n // 20))
    roll_vol = np.array(
        [math.sqrt(float(np.mean((returns[max(0, i - win + 1) : i + 1] - mean_r) ** 2))) * 100.0 for i in range(n)]
    )
    ret_days = days[1:]

    # Lag-1 ARCH regression
    x_arch = e2[:-1]
    y_arch = e2[1:]
    slope, intercept = np.polyfit(x_arch, y_arch, 1)
    xs_arch = np.linspace(0.0, float(np.max(x_arch)), 60)
    ys_arch = np.maximum(0.0, intercept + slope * xs_arch)

    fig, axes = plt.subplots(2, 2, figsize=(13.5, 8.2))
    fig.suptitle("Volatility Clustering", fontsize=15, fontweight="bold", y=0.995)

    # 1. ACF of Raw Returns
    ax = axes[0, 0]
    style_axis(ax)
    ax.axhline(0.0, color="#2C3E50", linewidth=0.8)
    ax.axhline(ci, color=PALETTE["gray"], linestyle=":", linewidth=1.3, label="95% Bartlett Band")
    ax.axhline(-ci, color=PALETTE["gray"], linestyle=":", linewidth=1.3)
    bar_cols = [PALETTE["crimson"] if abs(v) > ci else PALETTE["sky"] for v in raw_acf]
    ax.bar(lags, raw_acf, width=0.62, color=bar_cols, alpha=0.82, label=r"$R_t$ ACF")
    ax.set_title("Raw Return Autocorrelation")
    ax.set_xlabel("Lag k")
    ax.set_ylabel("Autocorrelation")
    ax.set_ylim(min(-0.42, float(np.min(raw_acf)) * 1.18), max(0.58, float(np.max(raw_acf)) * 1.18))
    ax.legend(loc="upper right")

    # 2. ACF of |R_t| and R_t^2
    ax = axes[0, 1]
    style_axis(ax)
    ax.axhline(0.0, color="#2C3E50", linewidth=0.8)
    ax.axhline(ci, color=PALETTE["gray"], linestyle=":", linewidth=1.3, label="95% Bartlett Band")
    ax.plot(lags, abs_acf, marker="o", markersize=4.0, linewidth=2.1, color=PALETTE["teal"], label=r"$|R_t|$ ACF")
    ax.plot(lags, sq_acf, marker="s", markersize=3.8, linewidth=1.8, linestyle="--", color=PALETTE["amber"], label=r"$R_t^2$ ACF")
    ax.set_title("Nonlinear Return Autocorrelation")
    ax.set_xlabel("Lag k")
    ax.set_ylabel("Autocorrelation")
    ax.set_ylim(min(-0.18, float(np.min(abs_acf)) * 1.15), max(0.38, float(np.max(abs_acf)) * 1.25))
    ax.legend(loc="upper right")

    # 3. Conditional Volatility Timeline
    ax = axes[1, 0]
    style_axis(ax)
    ax.bar(ret_days, abs_r * 100.0, width=1.0, color=PALETTE["gray"], alpha=0.38, label=r"Daily $|R_t|$")
    ax.plot(ret_days, roll_vol, color=PALETTE["teal"], linewidth=2.1, label=f"{win}-Day Rolling Vol")
    ax.set_title("Volatility Timeline")
    ax.set_xlabel("Trading Day")
    ax.set_ylabel("Volatility (%)")
    ax.set_ylim(0, max(float(np.max(abs_r * 100.0)), float(np.max(roll_vol))) * 1.16)
    ax.legend(loc="upper right")

    # 4. ARCH Lag-1 Phase Plot
    ax = axes[1, 1]
    style_axis(ax)
    ax.scatter(x_arch * 1e4, y_arch * 1e4, s=14, alpha=0.55, color=PALETTE["amber"], edgecolors="none", label="Squared Residuals")
    ax.plot(xs_arch * 1e4, ys_arch * 1e4, color=PALETTE["crimson"], linestyle="--", linewidth=2.0, label="OLS Fit")
    ax.set_title("ARCH Lag-1 Phase Space")
    ax.set_xlabel(r"$e_{t-1}^2 \times 10^{-4}$")
    ax.set_ylabel(r"$e_t^2 \times 10^{-4}$")
    ax.legend(loc="upper left")

    fig.tight_layout(rect=[0, 0, 1, 0.96])
    saved = save_figure(fig, f"{out_base}_02_volatility_clustering", fmt)
    print(f"[2/4] Volatility Clustering: |R| ACF(1)={abs_acf[0]:.3f}, R^2 ACF(1)={sq_acf[0]:.3f}, ARCH-LM={lm_stat:.2f} (p={lm_p:.2e})")
    return saved


def plot_leverage_effect(returns: np.ndarray, out_base: str, fmt: str) -> List[str]:
    n = len(returns)
    mean_r = float(np.mean(returns))
    cen_r = returns - mean_r
    var_r = max(1e-14, float(np.mean(cen_r ** 2)))
    std_r = math.sqrt(var_r)
    abs_r = np.abs(returns)
    mean_abs = float(np.mean(abs_r))
    std_abs = max(1e-12, float(np.std(abs_r, ddof=0)))
    ci = 1.96 / math.sqrt(n)

    min_tau = -min(10, max(2, n // 8))
    max_tau = min(20, max(4, n // 4))
    taus = np.arange(min_tau, max_tau + 1)
    corrs, bouchaud = [], []
    denom_norm = var_r * var_r
    for tau in taus:
        st_t = max(0, -int(tau))
        en_t = min(n - 1, n - 1 - int(tau))
        cnt = en_t - st_t + 1
        cov = float(np.sum(cen_r[st_t : en_t + 1] * (abs_r[st_t + int(tau) : en_t + int(tau) + 1] - mean_abs))) / cnt
        bn = float(np.sum(cen_r[st_t : en_t + 1] * (cen_r[st_t + int(tau) : en_t + int(tau) + 1] ** 2))) / cnt
        corrs.append(cov / (std_r * std_abs))
        bouchaud.append(bn / max(1e-18, denom_norm))
    corrs_arr = np.array(corrs, dtype=float)
    bouchaud_arr = np.array(bouchaud, dtype=float)

    lag1_corr = float(corrs_arr[list(taus).index(1)])
    fwd_mask = (taus >= 1) & (taus <= 15)
    min_fwd_idx = int(np.argmin(corrs_arr[fwd_mask]))
    min_fwd_tau = int(taus[fwd_mask][min_fwd_idx])
    min_fwd_corr = float(corrs_arr[fwd_mask][min_fwd_idx])

    # Asymmetric GJR projection
    reg_obs = n - 2
    X = np.ones((reg_obs, 4))
    y = cen_r[2:] ** 2
    e1 = cen_r[1:-1] ** 2
    e2 = cen_r[:-2] ** 2
    ind = (returns[1:-1] < 0.0).astype(float)
    X[:, 1] = e1
    X[:, 2] = e1 * ind
    X[:, 3] = e2
    beta = np.linalg.lstsq(X, y, rcond=None)[0]
    resid = y - X @ beta
    res_var = float(np.sum(resid ** 2)) / max(1, reg_obs - 4)
    cov_mat = res_var * np.linalg.pinv(X.T @ X)
    gamma = float(beta[2])
    gamma_se = math.sqrt(max(1e-24, float(cov_mat[2, 2])))
    gamma_p = 1.0 - normal_cdf(gamma / gamma_se)

    # News Impact Curve (NIC)
    z_lag = np.clip(cen_r[:-1] / std_r, -5.0, 5.0)
    y_nic = abs_r[1:] * 100.0
    neg_mask = z_lag < 0.0
    pos_mask = z_lag >= 0.0
    neg_zx, neg_zy = fit_side_nic(z_lag[neg_mask], y_nic[neg_mask], max(-4.5, float(np.min(z_lag))), 0.0)
    pos_zx, pos_zy = fit_side_nic(z_lag[pos_mask], y_nic[pos_mask], 0.0, min(4.5, float(np.max(z_lag))))

    # Post-shock profile
    horizons = np.arange(1, min(10, max(5, n // 10)) + 1)
    drop_th = mean_r - 1.5 * std_r
    rise_th = mean_r + 1.5 * std_r
    drop_prof, drop_cnt = np.zeros(len(horizons)), np.zeros(len(horizons))
    rise_prof, rise_cnt = np.zeros(len(horizons)), np.zeros(len(horizons))
    for t in range(n - 1):
        if returns[t] < drop_th:
            for idx, j in enumerate(horizons):
                if t + j < n:
                    drop_prof[idx] += abs_r[t + j] * 100.0
                    drop_cnt[idx] += 1
        elif returns[t] > rise_th:
            for idx, j in enumerate(horizons):
                if t + j < n:
                    rise_prof[idx] += abs_r[t + j] * 100.0
                    rise_cnt[idx] += 1
    drop_avg = np.where(drop_cnt > 0, drop_prof / np.maximum(drop_cnt, 1), 0.0)
    rise_avg = np.where(rise_cnt > 0, rise_prof / np.maximum(rise_cnt, 1), 0.0)
    asym_ratio = float(np.mean(drop_avg[:5]) / max(float(np.mean(rise_avg[:5])), 1e-9))

    fig, axes = plt.subplots(2, 2, figsize=(13.5, 8.2))
    fig.suptitle("Leverage Effect", fontsize=15, fontweight="bold", y=0.995)

    # 1. Lead-Lag Cross-Correlation L(tau)
    ax = axes[0, 0]
    style_axis(ax)
    ax.axhline(0.0, color="#2C3E50", linewidth=0.8)
    ax.axvline(0.0, color=PALETTE["slate"], linestyle="--", linewidth=1.0, alpha=0.8)
    ax.axhline(ci, color=PALETTE["gray"], linestyle=":", linewidth=1.2, label="95% CI")
    ax.axhline(-ci, color=PALETTE["gray"], linestyle=":", linewidth=1.2)
    bar_colors = [PALETTE["crimson"] if (t >= 1 and v < -ci) else PALETTE["navy"] for t, v in zip(taus, corrs_arr)]
    ax.bar(taus, corrs_arr, color=bar_colors, alpha=0.84, width=0.72, label=r"$L(\tau)$")
    ax.set_title("Lead-Lag Correlation")
    ax.set_xlabel(r"Lag Horizon $\tau$")
    ax.set_ylabel(r"$\mathrm{Corr}(R_t, |R_{t+\tau}|)$")
    ax.set_ylim(min(-0.30, float(np.min(corrs_arr)) * 1.25), max(0.45, float(np.max(corrs_arr)) * 1.22))
    ax.legend(loc="upper right")

    # 2. News Impact Curve
    ax = axes[0, 1]
    style_axis(ax)
    ax.axvline(0.0, color=PALETTE["gray"], linestyle=":", linewidth=1.1)
    ax.scatter(z_lag, y_nic, s=13, alpha=0.45, color=PALETTE["sky"], edgecolors="none", label=r"Realized $|R_t|$")
    if len(neg_zx) > 0:
        ax.plot(neg_zx, neg_zy, color=PALETTE["crimson"], linewidth=2.3, label="Negative Shock Fit")
    if len(pos_zx) > 0:
        ax.plot(pos_zx, pos_zy, color=PALETTE["teal"], linewidth=2.3, label="Positive Shock Fit")
    ax.set_title("News Impact Curve")
    ax.set_xlabel(r"Standardized Shock $z_{t-1}$")
    ax.set_ylabel(r"Next-Day $|R_t|$ (%)")
    ax.set_ylim(0, float(np.max(y_nic)) * 1.15)
    ax.legend(loc="upper right")

    # 3. Post-Shock Volatility Profile
    ax = axes[1, 0]
    style_axis(ax)
    ax.plot(horizons, drop_avg, marker="o", markersize=6.5, linewidth=2.2, color=PALETTE["crimson"], label=r"After $-1.5\sigma$ Drop")
    ax.plot(horizons, rise_avg, marker="s", markersize=6.0, linewidth=2.0, linestyle="--", color=PALETTE["teal"], label=r"After $+1.5\sigma$ Rise")
    ax.fill_between(horizons, rise_avg, drop_avg, where=(drop_avg >= rise_avg), color=PALETTE["crimson"], alpha=0.14)
    ax.set_title("Post-Shock Volatility")
    ax.set_xlabel("Days After Shock (j)")
    ax.set_ylabel(r"Mean $|R_{t+j}|$ (%)")
    ax.set_xticks(horizons)
    ax.set_ylim(0, max(float(np.max(drop_avg)), float(np.max(rise_avg))) * 1.24)
    ax.legend(loc="upper right")

    # 4. Bouchaud Normalized Leverage
    ax = axes[1, 1]
    style_axis(ax)
    ax.axhline(0.0, color="#2C3E50", linewidth=0.9)
    ax.axvline(0.0, color=PALETTE["slate"], linestyle="--", linewidth=1.0, alpha=0.8)
    ax.plot(taus, bouchaud_arr, marker="o", markersize=4.5, linewidth=2.0, color=PALETTE["amber"], label="Normalized Leverage")
    ax.set_title("Normalized Leverage Function")
    ax.set_xlabel(r"Lag Horizon $\tau$")
    ax.set_ylabel("Normalized Leverage")
    ax.legend(loc="upper right")

    fig.tight_layout(rect=[0, 0, 1, 0.96])
    saved = save_figure(fig, f"{out_base}_03_leverage_effect", fmt)
    print(f"[3/4] Leverage Effect: L(1)={lag1_corr:.4f}, MinL({min_fwd_tau})={min_fwd_corr:.4f}, GJR_gamma={gamma:.4f} (p={gamma_p:.3f}), Drop/Rise={asym_ratio:.2f}x")
    return saved


def plot_mean_reversion(days: np.ndarray, prices: np.ndarray, funds: np.ndarray, out_base: str, fmt: str) -> List[str]:
    dev = (prices - funds) / np.maximum(funds, 1e-9)
    m = len(dev)
    mean_d = float(np.mean(dev))
    std_d = float(np.std(dev, ddof=0))

    dD = np.diff(dev)
    prev_d = dev[:-1]
    reg_obs = m - 1
    X = np.column_stack([np.ones(reg_obs), prev_d])
    beta = np.linalg.lstsq(X, dD, rcond=None)[0]
    alpha, gamma = float(beta[0]), float(beta[1])
    resid = dD - X @ beta
    res_var = float(np.sum(resid ** 2)) / max(1, reg_obs - 2)
    cov_mat = res_var * np.linalg.inv(X.T @ X)
    adf_t = gamma / math.sqrt(max(1e-24, float(cov_mat[1, 1])))
    phi = 1.0 + gamma
    half_life = (-math.log(2.0) / math.log(phi)) if 0.0 < phi < 1.0 else -1.0

    tlen = max(10.0, float(reg_obs))
    cv5 = -2.8615 - 2.8903 / tlen - 4.234 / (tlen ** 2)

    # Deviation ACF vs Theoretical OU phi^k
    max_lag = min(20, max(5, m // 4))
    acf_lags = np.arange(1, max_lag + 1)
    dev_acf = compute_sample_acf(dev, max_lag)
    theo_acf = np.array([phi ** k if 0.0 < phi < 1.5 else 0.0 for k in acf_lags], dtype=float)
    acf_ci = 1.96 / math.sqrt(m)

    # Extreme Mispricing Convergence Profile (+0..+20 days)
    max_h = min(20, max(10, m // 10))
    ev_horizons = np.arange(0, max_h + 1)
    over_th = mean_d + max(0.03, std_d)
    under_th = mean_d - max(0.03, std_d)
    over_sum, over_cnt = np.zeros(max_h + 1), np.zeros(max_h + 1)
    under_sum, under_cnt = np.zeros(max_h + 1), np.zeros(max_h + 1)
    h_ref = min(10, max_h)
    init_abs, fut_abs = 0.0, 0.0
    for t in range(m):
        if dev[t] > over_th:
            for h in range(min(max_h + 1, m - t)):
                over_sum[h] += dev[t + h] * 100.0
                over_cnt[h] += 1
        elif dev[t] < under_th:
            for h in range(min(max_h + 1, m - t)):
                under_sum[h] += dev[t + h] * 100.0
                under_cnt[h] += 1
        if (dev[t] > over_th or dev[t] < under_th) and t + h_ref < m:
            init_abs += abs(dev[t])
            fut_abs += abs(dev[t + h_ref])
    over_prof = np.where(over_cnt > 0, over_sum / np.maximum(over_cnt, 1), 0.0)
    under_prof = np.where(under_cnt > 0, under_sum / np.maximum(under_cnt, 1), 0.0)
    conv_ratio = (1.0 - fut_abs / init_abs) * 100.0 if init_abs > 1e-12 else 0.0

    fig, axes = plt.subplots(2, 2, figsize=(13.5, 8.2))
    fig.suptitle("Mean Reversion", fontsize=15, fontweight="bold", y=0.995)

    # 1. Market Index vs Fundamental Anchor
    ax = axes[0, 0]
    style_axis(ax)
    l_p = ax.plot(days, prices, color=PALETTE["navy"], linewidth=1.6, label=r"Market Index $P_t$", zorder=4)
    l_f = ax.plot(days, funds, color=PALETTE["amber"], linewidth=1.8, linestyle="--", label=r"Fundamental Value $F_t$", zorder=3)
    ax_r = ax.twinx()
    ax_r.spines["top"].set_visible(False)
    dev_pct = dev * 100.0
    l_d = ax_r.fill_between(days, 0.0, dev_pct, color=PALETTE["teal"], alpha=0.20, label=r"Deviation $D_t$ (%)")
    ax_r.axhline(0.0, color=PALETTE["gray"], linestyle=":", linewidth=0.9)
    ax.set_title("Fundamental Anchor")
    ax.set_xlabel("Trading Day")
    ax.set_ylabel(r"Index Level $P_t$, $F_t$", color=PALETTE["navy"])
    ax.yaxis.set_major_formatter(ticker.FuncFormatter(lambda x, _: f"{x:,.0f}"))
    p_lo, p_hi = float(min(np.min(prices), np.min(funds))), float(max(np.max(prices), np.max(funds)))
    ax.set_ylim(p_lo * 0.90, p_hi * 1.12)
    ax_r.set_ylabel(r"Deviation $D_t$ (%)", color=PALETTE["teal"])
    ax_r.tick_params(axis="y", labelcolor=PALETTE["teal"])
    max_abs_d = float(np.max(np.abs(dev_pct)))
    ax_r.set_ylim(-max_abs_d * 1.45, max_abs_d * 2.2)
    ax.legend(l_p + l_f + [l_d], [r"$P_t$", r"$F_t$", r"$D_t$ (%)"], loc="upper left", ncol=3, fontsize=8.8)

    # 2. OU / Dickey-Fuller Phase Space
    ax = axes[0, 1]
    style_axis(ax)
    ax.axhline(0.0, color=PALETTE["gray"], linestyle=":", linewidth=1.0)
    ax.axvline(0.0, color=PALETTE["gray"], linestyle=":", linewidth=1.0)
    ax.scatter(prev_d * 100.0, dD * 100.0, s=15, alpha=0.48, color=PALETTE["sky"], edgecolors="none", label="Daily Transition")
    xs_d = np.linspace(float(np.min(prev_d)), float(np.max(prev_d)), 80)
    ys_d = alpha + gamma * xs_d
    ax.plot(xs_d * 100.0, ys_d * 100.0, color=PALETTE["crimson"], linewidth=2.2, label=rf"OU Fit ($\gamma={gamma:.3f}$)")
    ax.set_title("Reversion Phase Space")
    ax.set_xlabel(r"Lagged Deviation $D_{t-1}$ (%)")
    ax.set_ylabel(r"Daily Change $\Delta D_t$ (%)")
    ax.legend(loc="lower left")

    # 3. Deviation Autocorrelation Decay vs Theoretical OU
    ax = axes[1, 0]
    style_axis(ax)
    ax.axhline(0.0, color="#2C3E50", linewidth=0.8)
    ax.axhline(acf_ci, color=PALETTE["gray"], linestyle=":", linewidth=1.2, label="95% CI")
    ax.axhline(-acf_ci, color=PALETTE["gray"], linestyle=":", linewidth=1.2)
    b_acf = ax.bar(acf_lags, dev_acf, width=0.58, color=PALETTE["sky"], alpha=0.80, label="Empirical ACF")
    l_ou = ax.plot(acf_lags, theo_acf, marker="o", markersize=4.5, linewidth=2.1, color=PALETTE["amber"], label=rf"Theoretical OU ($\phi={phi:.3f}$)")
    ax.set_title("Mispricing Autocorrelation Decay")
    ax.set_xlabel("Lag k (Days)")
    ax.set_ylabel("Autocorrelation")
    ax.set_xticks(range(2, int(max_lag) + 1, 2))
    ax.set_ylim(min(-0.22, float(np.min(dev_acf)) * 1.25), 1.05)
    ax.legend(loc="upper right")

    # 4. Extreme Mispricing Convergence Path
    ax = axes[1, 1]
    style_axis(ax)
    ax.axhline(0.0, color=PALETTE["gray"], linestyle="--", linewidth=1.1)
    ax.plot(ev_horizons, over_prof, marker="o", markersize=4.5, linewidth=2.2, color=PALETTE["crimson"], label="After Overvaluation")
    ax.plot(ev_horizons, under_prof, marker="s", markersize=4.5, linewidth=2.2, color=PALETTE["teal"], label="After Undervaluation")
    ax.set_title("Mispricing Convergence Path")
    ax.set_xlabel("Days After Peak (h)")
    ax.set_ylabel(r"Mean $D_{t+h}$ (%)")
    ax.legend(loc="lower right")

    fig.tight_layout(rect=[0, 0, 1, 0.96])
    saved = save_figure(fig, f"{out_base}_04_mean_reversion", fmt)
    print(f"[4/4] Mean Reversion: ADF_t={adf_t:.3f} (5% CV={cv5:.3f}), phi={phi:.4f}, HalfLife={half_life:.2f}d, {h_ref}d_Conv={conv_ratio:.1f}%")
    return saved


def main() -> int:
    parser = argparse.ArgumentParser(
        description="Generate 4 English stylized-fact 4-panel figures (Fat Tails, Volatility Clustering, Leverage Effect, Mean Reversion)."
    )
    parser.add_argument("db_path", nargs="?", default="output/BaselineSeed1024.db", help="Path to SQLite simulation .db file.")
    parser.add_argument("--db", dest="db_flag", default=None, help="Alternative flag for database path.")
    parser.add_argument("-s", "--stock-id", type=int, default=None, help="Specific stock ID (default: Market Composite Index).")
    parser.add_argument("--warmup", type=int, default=0, help="Warmup days to skip from start (default: 0).")
    parser.add_argument("-o", "--out-dir", default="Analyze/figures", help="Output directory (default: Analyze/figures).")
    parser.add_argument("--prefix", default=None, help="Output filename prefix (default: DB stem).")
    parser.add_argument("--format", choices=("png", "pdf", "both"), default="both", help="Output format (default: both).")
    args = parser.parse_args()

    target_db = args.db_flag or args.db_path
    if not os.path.isfile(target_db):
        cands = sorted(glob.glob(os.path.join("output", "*.db")) + glob.glob("*.db"))
        if cands:
            target_db = cands[0]
        else:
            print(f"Error: Database not found: {target_db}")
            return 1

    os.makedirs(args.out_dir, exist_ok=True)
    configure_matplotlib()

    days, prices, funds = load_series(target_db, stock_id=args.stock_id, warmup=args.warmup)
    if len(prices) < 10:
        print(f"Error: Insufficient observations ({len(prices)}) in {target_db}")
        return 1

    returns = np.diff(np.log(prices))
    prefix = args.prefix or os.path.splitext(os.path.basename(target_db))[0]
    out_base = os.path.join(args.out_dir, prefix)

    print(f"Running 4 Empirical Stylized Facts on {target_db} ({len(prices)} days)...")
    saved: List[str] = []
    saved.extend(plot_fat_tails(days, returns, out_base, args.format))
    saved.extend(plot_volatility_clustering(days, returns, out_base, args.format))
    saved.extend(plot_leverage_effect(returns, out_base, args.format))
    saved.extend(plot_mean_reversion(days, prices, funds, out_base, args.format))

    print("\nGenerated artifacts:")
    for s in saved:
        print(f"  {os.path.abspath(s)}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
