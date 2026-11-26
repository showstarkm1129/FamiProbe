"""FamiProbe の CSV を読み、:00 / :30 ごとに応答時間の「山」の大きさを点数化する。

使い方:
    python tools/analyze.py logs/probe-20261105.csv --event 10:00
    python tools/analyze.py logs/*.csv --event "2026-11-05 10:00" --metric total_ms

--event には自分で確かめた配布時刻（:00 か :30）を渡す。省略すると CSV 内の印（mark）の直前の
:00 / :30 を配布時刻とみなす。

スマホ側の回線状態（Wi-Fi / モバイルの切替、電波の省電力状態）でも応答時間は大きく動くので、
各対象の値から同じ瞬間の基準（既定は control = google）の値を引いた「差」で比べる。
出力:
    - 各対象・各境界の点数表（配布時刻の境界が1位で2位と差があれば、検出に使える見込みがある）
    - 同じフォルダに <最初のCSV名>.png のグラフ（上段: 生の値、下段: 基準との差）
"""

from __future__ import annotations

import argparse
import sys
from pathlib import Path

import matplotlib

matplotlib.use("Agg")
import matplotlib.dates as mdates
import matplotlib.pyplot as plt
import pandas as pd

BEFORE = pd.Timedelta(minutes=8)  # 境界の前 8分〜1分 を比較の基準にする
GAP = pd.Timedelta(minutes=1)
AFTER = pd.Timedelta(minutes=8)  # 境界から 8分後まで を山の候補にする
FAIL_WEIGHT = 3.0  # 失敗1件の加点（z 値の単位）


def load(paths: list[Path]) -> pd.DataFrame:
    df = pd.concat([pd.read_csv(p, dtype={"note": str, "label": str}) for p in paths], ignore_index=True)
    df["t"] = pd.to_datetime(df["time"])
    return df.sort_values("t").reset_index(drop=True)


def parse_events(raw: list[str], df: pd.DataFrame) -> list[pd.Timestamp]:
    day = df["t"].dt.normalize().iloc[0]
    events = [pd.Timestamp(e) if "-" in e else day + pd.Timedelta(e + ":00") for e in raw]
    if not events:
        # 印を押した時刻の直前の :00 / :30 を配布時刻とみなす
        events = [t.floor("30min") for t in df.loc[df["type"] == "mark", "t"]]
    return sorted(set(events))


def with_diff(df: pd.DataFrame, metric: str, baseline: str | None) -> pd.DataFrame:
    """probe 行に、同じ計測回の基準との差 diff 列を付ける（基準が無ければ生の値）"""
    probes = df[df["type"] == "probe"].copy()
    probes["failed"] = probes[metric].isna()
    if baseline and baseline in set(probes["label"]):
        base = probes[probes["label"] == baseline].set_index("epoch_ms")[metric]
        probes["base"] = probes["epoch_ms"].map(base)
        probes["diff"] = probes[metric] - probes["base"]
    else:
        probes["base"] = float("nan")
        probes["diff"] = probes[metric]
    return probes


def mad(s: pd.Series) -> float:
    """外れ値に強いばらつき（正規分布の標準偏差に揃えた MAD）"""
    s = s.dropna()
    return float(1.4826 * (s - s.median()).abs().median()) if not s.empty else 0.0


def score(probes: pd.DataFrame, baseline: str | None) -> pd.DataFrame:
    if probes.empty:
        return pd.DataFrame()
    first = probes["t"].min().ceil("30min")
    last = probes["t"].max().floor("30min")
    base_rows = probes[probes["label"] == baseline] if baseline else probes.iloc[0:0]
    base_day_mad = mad(base_rows["base"]) if not base_rows.empty else 0.0
    rows = []
    for label, g in probes.groupby("label"):
        if label == baseline:
            continue
        # その日全体の差のばらつき（MAD）で割って z 値にし、対象ごとの揺れの大きさの違いをならす
        spread = max(1.0, mad(g["diff"]))
        for b in pd.date_range(first, last, freq="30min"):
            win = (g["t"] >= b - BEFORE) & (g["t"] < b + AFTER)
            before = g[(g["t"] >= b - BEFORE) & (g["t"] < b - GAP)]
            after = g[(g["t"] >= b) & (g["t"] < b + AFTER)]
            if after.empty or before.empty:
                continue
            # 回線が不安定だと、同時に投げた2本の通信でも遅れ方がばらばらになり差が両方向に大きく振れる。
            # その時間帯の基準側の揺れでも割って、回線のせいの山を割り引く
            local_noise = mad(g.loc[win, "base"]) if baseline else 0.0
            noise = max(spread, local_noise)
            base = before["diff"].median()
            # 短い山も拾いたいので中央値ではなく上位4分の1の値で見る
            p75 = after["diff"].quantile(0.75)
            extra_fail = max(0, int(after["failed"].sum()) - int(before["failed"].sum()))
            z = (p75 - base) / noise if pd.notna(p75) and pd.notna(base) else 0.0
            nets = set(before["network"]) | set(after["network"])
            flags = []
            if len(nets) > 1:
                flags.append("回線切替")
            if baseline and local_noise > 3 * max(base_day_mad, 1.0):
                flags.append("回線不安定")
            rows.append(dict(
                label=label, boundary=b, before_ms=base, p75_shift_ms=p75 - base,
                med_shift_ms=after["diff"].median() - base, noise_ms=noise,
                fails=int(after["failed"].sum()), z=z, score=z + FAIL_WEIGHT * extra_fail,
                net="/".join(sorted(nets)) + ("  ※" + "・".join(flags) if flags else ""),
            ))
    return pd.DataFrame(rows)


def report(table: pd.DataFrame, events: list[pd.Timestamp], baseline: str | None) -> None:
    if table.empty:
        print("比べられる計測データがありません（基準以外の対象が無いか、:00/:30 の前後のデータが足りません）")
        return
    print(f"比較の基準: {baseline or 'なし（生の値）'}。値は「対象 − 基準」の差（ms）")
    pd.set_option("display.width", 200)
    for label, g in table.groupby("label"):
        g = g.sort_values("score", ascending=False).reset_index(drop=True)
        g["rank"] = g.index + 1
        print(f"\n=== {label}  （境界 {len(g)} 件、点数の高い順に上位10件）")
        show = g.head(10).copy()
        show["event"] = show["boundary"].isin(events).map({True: "<= 配布", False: ""})
        show["boundary"] = show["boundary"].dt.strftime("%m/%d %H:%M")
        print(show[["rank", "boundary", "before_ms", "p75_shift_ms", "med_shift_ms", "noise_ms", "fails", "score", "net", "event"]]
              .to_string(index=False, float_format=lambda v: f"{v:.1f}"))
        for e in events:
            hit = g[g["boundary"] == e]
            if hit.empty:
                print(f"  配布 {e:%m/%d %H:%M}: 前後のデータが足りず点数なし")
                continue
            rank = int(hit["rank"].iloc[0])
            s = hit["score"].iloc[0]
            others = g[g["boundary"] != e]["score"]
            second = others.max() if not others.empty else float("nan")
            if rank == 1 and s >= 3 and s >= 1.5 * max(second, 0.1):
                verdict = "見分けられる"
            elif rank <= 3 and s >= 3:
                verdict = "上位だが紛らわしい"
            else:
                verdict = "見分けられない"
            print(f"  配布 {e:%m/%d %H:%M}: {rank}位 / 点数 {s:.1f}（他の最高 {second:.1f}）→ {verdict}")


def plot(df: pd.DataFrame, probes: pd.DataFrame, metric: str, baseline: str | None,
         events: list[pd.Timestamp], out: Path) -> None:
    labels = [l for l in probes["label"].dropna().unique()]
    fig, axes = plt.subplots(2, 1, figsize=(16, 8), sharex=True)
    raw, diff = axes
    for label in labels:
        g = probes[probes["label"] == label]
        raw.plot(g["t"], g[metric], ".-", ms=2, lw=0.6, label=label)
        if label != baseline:
            diff.plot(g["t"], g["diff"], ".-", ms=2, lw=0.6, label=label)
        fail = g[g["failed"]]
        if not fail.empty:
            raw.plot(fail["t"], [probes[metric].max()] * len(fail), "x", color="black")
    raw.set_yscale("log")
    raw.set_ylabel(metric)
    diff.set_ylabel(f"{metric} − {baseline}" if baseline else metric)
    diff.axhline(0, color="gray", lw=0.8)
    for ax in axes:
        for t in df.loc[df["type"] == "mark", "t"]:
            ax.axvline(t, color="red", lw=1)
        for e in events:
            ax.axvspan(e, e + AFTER, color="orange", alpha=0.25)
        ax.grid(True, which="both", alpha=0.3)
        ax.legend(loc="upper left", fontsize=8)
    diff.xaxis.set_major_formatter(mdates.DateFormatter("%H:%M"))
    diff.xaxis.set_major_locator(mdates.MinuteLocator(byminute=[0, 30]))
    plt.setp(diff.get_xticklabels(), rotation=90)
    fig.suptitle("上: 生の値（対数） / 下: 基準との差 / 赤線 = 印 / 橙 = 配布時刻から8分")
    fig.tight_layout()
    fig.savefig(out, dpi=110)
    print(f"\nグラフ: {out}")


def main() -> None:
    # Git Bash などでも文字化けしないよう UTF-8 で出す
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8")
    plt.rcParams["font.family"] = ["Yu Gothic", "Meiryo", "sans-serif"]
    ap = argparse.ArgumentParser()
    ap.add_argument("csv", nargs="+", type=Path)
    ap.add_argument("--event", action="append", default=[], help="確認した配布時刻。HH:MM か 'YYYY-MM-DD HH:MM'。複数可")
    ap.add_argument("--metric", default="ttfb_ms", choices=["ttfb_ms", "total_ms", "connect_ms", "tls_ms", "dns_ms"])
    ap.add_argument("--baseline", default="control", help="差を取る基準の対象ラベル。'' で生の値")
    a = ap.parse_args()

    df = load(a.csv)
    events = parse_events(a.event, df)
    baseline = a.baseline or None
    if baseline and baseline not in set(df.loc[df["type"] == "probe", "label"]):
        print(f"基準 {baseline} の計測が無いので生の値で比べます")
        baseline = None
    print("配布時刻として扱う:", ", ".join(f"{e:%m/%d %H:%M}" for e in events) or "なし")
    probes = with_diff(df, a.metric, baseline)
    report(score(probes, baseline), events, baseline)
    plot(df, probes, a.metric, baseline, events, a.csv[0].with_suffix(".png"))


if __name__ == "__main__":
    main()
