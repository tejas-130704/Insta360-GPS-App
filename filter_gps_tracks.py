#!/usr/bin/env python3
"""
Filter GPS spikes/outliers from survey metadata files.

Input format expected:
- Each file is JSON.
- Top-level value is a list of survey records.
- Each record may contain `gpsTrackJson` as a JSON string containing a list of points:
  {"latitude": ..., "longitude": ..., "capturedAtEpochMs": ...}

Output:
- Writes cleaned files to a separate output directory.
- Replaces `gpsTrackJson` with a cleaned version.
- Adds per-record stats in `gpsTrackFilterStats`.
- Writes an aggregate `filter_report.json`.
"""

from __future__ import annotations

import argparse
import json
import math
from dataclasses import dataclass
from pathlib import Path
from statistics import median
from typing import Any, Dict, List, Sequence, Tuple

EARTH_RADIUS_M = 6_371_000.0


@dataclass(frozen=True)
class TrackPoint:
    latitude: float
    longitude: float
    captured_at_ms: int


@dataclass
class FilterConfig:
    max_iterations: int = 6
    hard_max_speed_mps: float = 50.0
    min_spike_leg_m: float = 20.0
    reconnect_max_m: float = 35.0
    triangle_ratio_threshold: float = 2.8
    min_turn_angle_deg: float = 120.0
    max_line_deviation_m: float = 22.0
    min_time_gap_ms: int = 250
    micro_spike_line_dev_m: float = 6.0
    micro_small_move_m: float = 1.2
    smooth_window: int = 5
    smooth_shift_cap_m: float = 4.0


def haversine_m(lat1: float, lon1: float, lat2: float, lon2: float) -> float:
    lat1_r = math.radians(lat1)
    lat2_r = math.radians(lat2)
    d_lat = lat2_r - lat1_r
    d_lon = math.radians(lon2 - lon1)

    a = (
        math.sin(d_lat / 2.0) ** 2
        + math.cos(lat1_r) * math.cos(lat2_r) * math.sin(d_lon / 2.0) ** 2
    )
    c = 2.0 * math.atan2(math.sqrt(a), math.sqrt(1.0 - a))
    return EARTH_RADIUS_M * c


def to_local_xy_m(lat: float, lon: float, ref_lat: float, ref_lon: float) -> Tuple[float, float]:
    x = math.radians(lon - ref_lon) * EARTH_RADIUS_M * math.cos(math.radians(ref_lat))
    y = math.radians(lat - ref_lat) * EARTH_RADIUS_M
    return x, y


def point_to_segment_distance_m(a: TrackPoint, p: TrackPoint, b: TrackPoint) -> float:
    ax, ay = to_local_xy_m(a.latitude, a.longitude, p.latitude, p.longitude)
    bx, by = to_local_xy_m(b.latitude, b.longitude, p.latitude, p.longitude)
    px, py = 0.0, 0.0

    abx, aby = bx - ax, by - ay
    ab2 = abx * abx + aby * aby
    if ab2 == 0.0:
        return math.hypot(px - ax, py - ay)

    t = ((px - ax) * abx + (py - ay) * aby) / ab2
    t = max(0.0, min(1.0, t))
    proj_x = ax + t * abx
    proj_y = ay + t * aby
    return math.hypot(px - proj_x, py - proj_y)


def turn_angle_deg(prev_p: TrackPoint, p: TrackPoint, next_p: TrackPoint) -> float:
    v1x, v1y = to_local_xy_m(prev_p.latitude, prev_p.longitude, p.latitude, p.longitude)
    v2x, v2y = to_local_xy_m(next_p.latitude, next_p.longitude, p.latitude, p.longitude)
    n1 = math.hypot(v1x, v1y)
    n2 = math.hypot(v2x, v2y)
    if n1 == 0.0 or n2 == 0.0:
        return 0.0
    dot = max(-1.0, min(1.0, (v1x * v2x + v1y * v2y) / (n1 * n2)))
    return math.degrees(math.acos(dot))


def safe_quantile(values: Sequence[float], q: float) -> float:
    if not values:
        return 0.0
    ordered = sorted(values)
    if len(ordered) == 1:
        return ordered[0]
    pos = (len(ordered) - 1) * q
    left = int(math.floor(pos))
    right = int(math.ceil(pos))
    if left == right:
        return ordered[left]
    weight = pos - left
    return ordered[left] * (1.0 - weight) + ordered[right] * weight


def robust_speed_limit(speeds: Sequence[float], hard_max_speed_mps: float) -> float:
    valid = [s for s in speeds if math.isfinite(s) and s >= 0.0]
    if not valid:
        return min(hard_max_speed_mps, 15.0)

    med = median(valid)
    mad = median([abs(s - med) for s in valid]) if len(valid) > 1 else 0.0
    robust_sigma = 1.4826 * mad
    p95 = safe_quantile(valid, 0.95)

    dynamic = max(15.0, med + 6.0 * robust_sigma, p95 * 1.5)
    return min(dynamic, hard_max_speed_mps)


def total_distance_m(points: Sequence[TrackPoint]) -> float:
    if len(points) < 2:
        return 0.0
    total = 0.0
    for i in range(1, len(points)):
        total += haversine_m(
            points[i - 1].latitude,
            points[i - 1].longitude,
            points[i].latitude,
            points[i].longitude,
        )
    return total


def segment_speeds(points: Sequence[TrackPoint], min_dt_ms: int = 250) -> List[float]:
    speeds: List[float] = []
    for i in range(1, len(points)):
        dt_ms = points[i].captured_at_ms - points[i - 1].captured_at_ms
        if dt_ms <= 0 or dt_ms < min_dt_ms:
            continue
        dist = haversine_m(
            points[i - 1].latitude,
            points[i - 1].longitude,
            points[i].latitude,
            points[i].longitude,
        )
        speeds.append(dist / (dt_ms / 1000.0))
    return speeds


def parse_track_points(raw_track: Any) -> List[TrackPoint]:
    if raw_track is None:
        return []

    payload: Any
    if isinstance(raw_track, str):
        if not raw_track.strip():
            return []
        payload = json.loads(raw_track)
    elif isinstance(raw_track, list):
        payload = raw_track
    else:
        return []

    points: List[TrackPoint] = []
    synthetic_ms = 0
    for obj in payload:
        if not isinstance(obj, dict):
            continue
        lat = obj.get("latitude")
        lon = obj.get("longitude")
        ts = obj.get("capturedAtEpochMs")
        try:
            lat_f = float(lat)
            lon_f = float(lon)
        except (TypeError, ValueError):
            continue
        if not (-90.0 <= lat_f <= 90.0 and -180.0 <= lon_f <= 180.0):
            continue
        try:
            ts_i = int(ts)
        except (TypeError, ValueError):
            ts_i = synthetic_ms
        synthetic_ms = ts_i + 1000
        points.append(TrackPoint(latitude=lat_f, longitude=lon_f, captured_at_ms=ts_i))

    points.sort(key=lambda p: p.captured_at_ms)

    deduped: List[TrackPoint] = []
    for p in points:
        if not deduped:
            deduped.append(p)
            continue
        prev = deduped[-1]
        if (
            p.captured_at_ms == prev.captured_at_ms
            and p.latitude == prev.latitude
            and p.longitude == prev.longitude
        ):
            continue
        deduped.append(p)
    return deduped


def serialise_track_points(points: Sequence[TrackPoint]) -> str:
    payload = [
        {
            "latitude": round(p.latitude, 8),
            "longitude": round(p.longitude, 8),
            "capturedAtEpochMs": p.captured_at_ms,
        }
        for p in points
    ]
    return json.dumps(payload, separators=(",", ":"))


def detect_spike_indices(points: Sequence[TrackPoint], cfg: FilterConfig) -> Tuple[List[int], float]:
    if len(points) < 3:
        return [], cfg.hard_max_speed_mps

    speeds = segment_speeds(points, min_dt_ms=cfg.min_time_gap_ms)
    speed_limit = robust_speed_limit(speeds, cfg.hard_max_speed_mps)
    bad_indices: List[int] = []

    for i in range(1, len(points) - 1):
        a = points[i - 1]
        b = points[i]
        c = points[i + 1]

        d1 = haversine_m(a.latitude, a.longitude, b.latitude, b.longitude)
        d2 = haversine_m(b.latitude, b.longitude, c.latitude, c.longitude)
        d_ac = haversine_m(a.latitude, a.longitude, c.latitude, c.longitude)

        dt1_ms = b.captured_at_ms - a.captured_at_ms
        dt2_ms = c.captured_at_ms - b.captured_at_ms
        dt_ac_ms = c.captured_at_ms - a.captured_at_ms
        if dt1_ms <= 0 or dt2_ms <= 0 or dt_ac_ms <= 0:
            continue

        s1 = d1 / (dt1_ms / 1000.0)
        s2 = d2 / (dt2_ms / 1000.0)
        s_ac = d_ac / (dt_ac_ms / 1000.0)

        reconnect = d_ac <= cfg.reconnect_max_m
        leg_big_enough = max(d1, d2) >= cfg.min_spike_leg_m
        triangle_ratio = (d1 + d2) / max(d_ac, 1.0)
        angle = turn_angle_deg(a, b, c)
        line_dev = point_to_segment_distance_m(a, b, c)

        strong_return_spike = (
            reconnect
            and leg_big_enough
            and triangle_ratio >= cfg.triangle_ratio_threshold
            and angle >= cfg.min_turn_angle_deg
            and (s1 >= speed_limit * 0.7 or s2 >= speed_limit * 0.7)
        )
        symmetric_high_speed_spike = (
            reconnect
            and s1 >= speed_limit * 1.4
            and s2 >= speed_limit * 1.4
            and s_ac < speed_limit * 0.8
        )
        line_deviation_spike = (
            reconnect
            and line_dev >= cfg.max_line_deviation_m
            and triangle_ratio >= cfg.triangle_ratio_threshold * 0.85
            and (s1 >= speed_limit or s2 >= speed_limit)
        )
        micro_interval_spike = (
            min(dt1_ms, dt2_ms) < cfg.min_time_gap_ms
            and line_dev >= cfg.micro_spike_line_dev_m
            and d_ac <= cfg.reconnect_max_m * 1.5
            and max(d1, d2) >= cfg.min_spike_leg_m * 0.35
            and triangle_ratio >= 1.4
        )
        micro_interval_duplicate = (
            min(dt1_ms, dt2_ms) < cfg.min_time_gap_ms
            and max(d1, d2) <= cfg.micro_small_move_m
            and d_ac <= cfg.micro_small_move_m * 1.5
        )

        if (
            strong_return_spike
            or symmetric_high_speed_spike
            or line_deviation_spike
            or micro_interval_spike
            or micro_interval_duplicate
        ):
            bad_indices.append(i)

    return bad_indices, speed_limit


def smooth_track(points: Sequence[TrackPoint], cfg: FilterConfig) -> List[TrackPoint]:
    if cfg.smooth_window < 3 or cfg.smooth_window % 2 == 0:
        return list(points)
    if len(points) < cfg.smooth_window:
        return list(points)

    radius = cfg.smooth_window // 2
    out = list(points)

    for i in range(radius, len(points) - radius):
        window = points[i - radius : i + radius + 1]
        med_lat = median([p.latitude for p in window])
        med_lon = median([p.longitude for p in window])
        shift = haversine_m(points[i].latitude, points[i].longitude, med_lat, med_lon)
        if shift <= cfg.smooth_shift_cap_m:
            out[i] = TrackPoint(med_lat, med_lon, points[i].captured_at_ms)
    return out


def remove_edge_spikes(points: List[TrackPoint], cfg: FilterConfig, speed_limit: float) -> Tuple[List[TrackPoint], int]:
    removed = 0
    changed = True

    while changed and len(points) >= 3:
        changed = False

        p0, p1, p2 = points[0], points[1], points[2]
        dt01 = p1.captured_at_ms - p0.captured_at_ms
        dt12 = p2.captured_at_ms - p1.captured_at_ms
        if dt01 > 0 and dt12 > 0:
            d01 = haversine_m(p0.latitude, p0.longitude, p1.latitude, p1.longitude)
            d12 = haversine_m(p1.latitude, p1.longitude, p2.latitude, p2.longitude)
            s01 = d01 / (dt01 / 1000.0)
            start_outlier = (
                d01 >= cfg.min_spike_leg_m
                and s01 >= max(35.0, speed_limit * 1.5)
                and d12 <= d01 * 0.35
            )
            if start_outlier:
                points = points[1:]
                removed += 1
                changed = True
                continue

        p_last3, p_last2, p_last1 = points[-3], points[-2], points[-1]
        dt21 = p_last1.captured_at_ms - p_last2.captured_at_ms
        dt32 = p_last2.captured_at_ms - p_last3.captured_at_ms
        if dt21 > 0 and dt32 > 0:
            d21 = haversine_m(p_last2.latitude, p_last2.longitude, p_last1.latitude, p_last1.longitude)
            d32 = haversine_m(p_last3.latitude, p_last3.longitude, p_last2.latitude, p_last2.longitude)
            s21 = d21 / (dt21 / 1000.0)
            end_outlier = (
                d21 >= cfg.min_spike_leg_m
                and s21 >= max(35.0, speed_limit * 1.5)
                and d32 <= d21 * 0.35
            )
            if end_outlier:
                points = points[:-1]
                removed += 1
                changed = True

    return points, removed


def remove_spikes(points: Sequence[TrackPoint], cfg: FilterConfig) -> Tuple[List[TrackPoint], int, float]:
    filtered = list(points)
    removed = 0
    speed_limit_used = cfg.hard_max_speed_mps

    for _ in range(cfg.max_iterations):
        bad_indices, speed_limit = detect_spike_indices(filtered, cfg)
        speed_limit_used = speed_limit
        round_removed = 0

        if bad_indices:
            bad_set = set(bad_indices)
            if len(bad_set) < len(filtered) - 2:
                filtered = [p for idx, p in enumerate(filtered) if idx not in bad_set]
                removed += len(bad_set)
                round_removed += len(bad_set)

        filtered, edge_removed = remove_edge_spikes(filtered, cfg, speed_limit)
        removed += edge_removed
        round_removed += edge_removed

        if round_removed == 0:
            break

    filtered = smooth_track(filtered, cfg)
    return filtered, removed, speed_limit_used


def clean_track(raw_track: Any, cfg: FilterConfig) -> Tuple[str, Dict[str, Any]]:
    original_points = parse_track_points(raw_track)
    if len(original_points) < 3:
        serialised = serialise_track_points(original_points)
        stats = {
            "originalPointCount": len(original_points),
            "filteredPointCount": len(original_points),
            "removedPointCount": 0,
            "distanceBeforeMeters": round(total_distance_m(original_points), 2),
            "distanceAfterMeters": round(total_distance_m(original_points), 2),
            "maxSpeedBeforeMps": round(
                max(segment_speeds(original_points, min_dt_ms=cfg.min_time_gap_ms), default=0.0),
                3,
            ),
            "maxSpeedAfterMps": round(
                max(segment_speeds(original_points, min_dt_ms=cfg.min_time_gap_ms), default=0.0),
                3,
            ),
            "derivedSpeedLimitMps": None,
        }
        return serialised, stats

    before_dist = total_distance_m(original_points)
    before_speed_max = max(segment_speeds(original_points, min_dt_ms=cfg.min_time_gap_ms), default=0.0)

    filtered_points, removed_count, speed_limit_used = remove_spikes(original_points, cfg)
    after_dist = total_distance_m(filtered_points)
    after_speed_max = max(segment_speeds(filtered_points, min_dt_ms=cfg.min_time_gap_ms), default=0.0)

    serialised = serialise_track_points(filtered_points)
    stats = {
        "originalPointCount": len(original_points),
        "filteredPointCount": len(filtered_points),
        "removedPointCount": removed_count,
        "distanceBeforeMeters": round(before_dist, 2),
        "distanceAfterMeters": round(after_dist, 2),
        "maxSpeedBeforeMps": round(before_speed_max, 3),
        "maxSpeedAfterMps": round(after_speed_max, 3),
        "derivedSpeedLimitMps": round(speed_limit_used, 3),
    }
    return serialised, stats


def process_file(input_path: Path, output_path: Path, cfg: FilterConfig) -> Dict[str, Any]:
    with input_path.open("r", encoding="utf-8") as f:
        payload = json.load(f)

    if not isinstance(payload, list):
        # Some API snapshots contain informational objects like {"detail":"No recordings found"}.
        # Preserve them unchanged so batch processing can continue.
        with output_path.open("w", encoding="utf-8") as f:
            json.dump(payload, f, ensure_ascii=False)
        return {
            "file": input_path.name,
            "records": 0,
            "originalPoints": 0,
            "filteredPoints": 0,
            "removedPoints": 0,
        }

    cleaned_records: List[Dict[str, Any]] = []
    file_removed = 0
    file_original_points = 0
    file_filtered_points = 0

    for record in payload:
        if not isinstance(record, dict):
            cleaned_records.append(record)
            continue

        updated = dict(record)
        cleaned_track, stats = clean_track(record.get("gpsTrackJson"), cfg)
        updated["gpsTrackJson"] = cleaned_track
        updated["gpsTrackFilterStats"] = stats
        cleaned_records.append(updated)

        file_removed += int(stats["removedPointCount"])
        file_original_points += int(stats["originalPointCount"])
        file_filtered_points += int(stats["filteredPointCount"])

    with output_path.open("w", encoding="utf-8") as f:
        json.dump(cleaned_records, f, ensure_ascii=False)

    return {
        "file": input_path.name,
        "records": len(payload),
        "originalPoints": file_original_points,
        "filteredPoints": file_filtered_points,
        "removedPoints": file_removed,
    }


def build_arg_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(description="GPS spike and outlier cleaner for survey metadata files.")
    parser.add_argument("--input-dir", default="raw", help="Directory containing raw survey metadata JSON files.")
    parser.add_argument(
        "--output-dir",
        default="filtered",
        help="Directory where cleaned files and report will be written.",
    )
    parser.add_argument("--pattern", default="*.json", help="Input file pattern inside input directory.")
    parser.add_argument("--max-files", type=int, default=None, help="Process at most N files.")
    parser.add_argument("--hard-max-speed-mps", type=float, default=50.0, help="Absolute max plausible speed.")
    parser.add_argument("--min-spike-leg-m", type=float, default=20.0, help="Min leg length for spike detection.")
    parser.add_argument("--reconnect-max-m", type=float, default=35.0, help="Max A->C distance for return spikes.")
    parser.add_argument("--triangle-ratio-threshold", type=float, default=2.8, help="(AB+BC)/AC ratio threshold.")
    parser.add_argument("--min-turn-angle-deg", type=float, default=120.0, help="Min turn angle at spike point.")
    parser.add_argument("--max-line-deviation-m", type=float, default=22.0, help="Max line deviation threshold.")
    parser.add_argument(
        "--min-time-gap-ms",
        type=int,
        default=250,
        help="Segments shorter than this are treated as micro-interval samples.",
    )
    parser.add_argument(
        "--micro-spike-line-dev-m",
        type=float,
        default=6.0,
        help="Lateral deviation threshold for micro-interval spike removal.",
    )
    parser.add_argument(
        "--micro-small-move-m",
        type=float,
        default=1.2,
        help="Distance threshold for collapsing micro-interval near-duplicate points.",
    )
    parser.add_argument("--max-iterations", type=int, default=6, help="Max iterative removal rounds.")
    parser.add_argument("--smooth-window", type=int, default=5, help="Odd window size for median smoothing.")
    parser.add_argument(
        "--smooth-shift-cap-m",
        type=float,
        default=4.0,
        help="Max point shift allowed during smoothing.",
    )
    return parser


def main() -> None:
    parser = build_arg_parser()
    args = parser.parse_args()

    input_dir = Path(args.input_dir)
    output_dir = Path(args.output_dir)
    output_dir.mkdir(parents=True, exist_ok=True)

    cfg = FilterConfig(
        max_iterations=args.max_iterations,
        hard_max_speed_mps=args.hard_max_speed_mps,
        min_spike_leg_m=args.min_spike_leg_m,
        reconnect_max_m=args.reconnect_max_m,
        triangle_ratio_threshold=args.triangle_ratio_threshold,
        min_turn_angle_deg=args.min_turn_angle_deg,
        max_line_deviation_m=args.max_line_deviation_m,
        min_time_gap_ms=args.min_time_gap_ms,
        micro_spike_line_dev_m=args.micro_spike_line_dev_m,
        micro_small_move_m=args.micro_small_move_m,
        smooth_window=args.smooth_window,
        smooth_shift_cap_m=args.smooth_shift_cap_m,
    )

    files = sorted(input_dir.glob(args.pattern))
    if args.max_files is not None:
        files = files[: args.max_files]

    if not files:
        raise SystemExit(f"No files matched {args.pattern!r} in {input_dir}.")

    report_files: List[Dict[str, Any]] = []
    total_records = 0
    total_original_points = 0
    total_filtered_points = 0
    total_removed_points = 0

    for input_path in files:
        out_path = output_dir / input_path.name
        file_report = process_file(input_path, out_path, cfg)
        report_files.append(file_report)
        total_records += file_report["records"]
        total_original_points += file_report["originalPoints"]
        total_filtered_points += file_report["filteredPoints"]
        total_removed_points += file_report["removedPoints"]
        print(
            f"{input_path.name}: removed {file_report['removedPoints']} spikes "
            f"({file_report['originalPoints']} -> {file_report['filteredPoints']} points)"
        )

    aggregate = {
        "inputDirectory": str(input_dir),
        "outputDirectory": str(output_dir),
        "filesProcessed": len(report_files),
        "recordsProcessed": total_records,
        "originalPoints": total_original_points,
        "filteredPoints": total_filtered_points,
        "removedPoints": total_removed_points,
        "removedPercent": round(
            (100.0 * total_removed_points / total_original_points) if total_original_points else 0.0,
            3,
        ),
        "config": {
            "maxIterations": cfg.max_iterations,
            "hardMaxSpeedMps": cfg.hard_max_speed_mps,
            "minSpikeLegM": cfg.min_spike_leg_m,
            "reconnectMaxM": cfg.reconnect_max_m,
            "triangleRatioThreshold": cfg.triangle_ratio_threshold,
            "minTurnAngleDeg": cfg.min_turn_angle_deg,
            "maxLineDeviationM": cfg.max_line_deviation_m,
            "minTimeGapMs": cfg.min_time_gap_ms,
            "microSpikeLineDevM": cfg.micro_spike_line_dev_m,
            "microSmallMoveM": cfg.micro_small_move_m,
            "smoothWindow": cfg.smooth_window,
            "smoothShiftCapM": cfg.smooth_shift_cap_m,
        },
        "files": report_files,
    }

    report_path = output_dir / "filter_report.json"
    with report_path.open("w", encoding="utf-8") as f:
        json.dump(aggregate, f, indent=2, ensure_ascii=False)
    print(f"Report written to {report_path}")


if __name__ == "__main__":
    main()
