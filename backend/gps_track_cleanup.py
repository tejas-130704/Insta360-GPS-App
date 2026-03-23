#!/usr/bin/env python3
"""
One-off GPS post-processing utility.

Reads uploaded tracks from the existing database, removes GPS spikes/outliers,
smooths the remaining path, and writes cleaned points back to Cloud SQL.

Usage examples:
  # Preview changes without writing anything
  python gps_track_cleanup.py --dry-run

  # Process all recordings with GPS tracks and update DB in-place
  python gps_track_cleanup.py

  # Process only specific recording IDs
  python gps_track_cleanup.py --recording-ids 101,102,145
"""

from __future__ import annotations

import argparse
import json
import math
import os
from dataclasses import dataclass
from pathlib import Path
from typing import Any

from sqlalchemy import create_engine, text


EARTH_RADIUS_M = 6371000.0


@dataclass
class GpsPoint:
    latitude: float
    longitude: float
    captured_at_epoch_ms: int


def load_env_file_if_present() -> None:
    """
    Lightweight .env loader to avoid extra dependency.
    Existing environment variables are not overwritten.
    """
    env_path = Path(__file__).resolve().parent / ".env"
    if not env_path.exists():
        return

    for raw_line in env_path.read_text(encoding="utf-8").splitlines():
        line = raw_line.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        key, value = line.split("=", 1)
        key = key.strip()
        value = value.strip().strip('"').strip("'")
        if key and key not in os.environ:
            os.environ[key] = value


def haversine_m(lat1: float, lon1: float, lat2: float, lon2: float) -> float:
    phi1 = math.radians(lat1)
    phi2 = math.radians(lat2)
    dphi = math.radians(lat2 - lat1)
    dlambda = math.radians(lon2 - lon1)
    a = math.sin(dphi / 2) ** 2 + math.cos(phi1) * math.cos(phi2) * math.sin(dlambda / 2) ** 2
    return 2 * EARTH_RADIUS_M * math.atan2(math.sqrt(a), math.sqrt(1 - a))


def median(values: list[float]) -> float:
    if not values:
        return 0.0
    sorted_vals = sorted(values)
    n = len(sorted_vals)
    mid = n // 2
    if n % 2 == 0:
        return (sorted_vals[mid - 1] + sorted_vals[mid]) / 2.0
    return sorted_vals[mid]


def mad(values: list[float], med: float) -> float:
    return median([abs(v - med) for v in values])


def parse_track_json(track_json: str | None) -> list[GpsPoint]:
    if not track_json:
        return []
    try:
        payload = json.loads(track_json)
    except Exception:
        return []
    if not isinstance(payload, list):
        return []

    points: list[GpsPoint] = []
    for p in payload:
        if not isinstance(p, dict):
            continue
        lat = p.get("latitude")
        lon = p.get("longitude")
        ts = p.get("capturedAtEpochMs")
        if lat is None or lon is None or ts is None:
            continue
        try:
            points.append(
                GpsPoint(
                    latitude=float(lat),
                    longitude=float(lon),
                    captured_at_epoch_ms=int(ts),
                )
            )
        except (TypeError, ValueError):
            continue
    return points


def points_to_track_json(points: list[GpsPoint]) -> str:
    payload: list[dict[str, Any]] = [
        {
            "latitude": p.latitude,
            "longitude": p.longitude,
            "capturedAtEpochMs": p.captured_at_epoch_ms,
        }
        for p in points
    ]
    return json.dumps(payload, ensure_ascii=True, separators=(",", ":"))


def dedupe_and_sort(points: list[GpsPoint]) -> list[GpsPoint]:
    filtered = [
        p
        for p in points
        if -90.0 <= p.latitude <= 90.0
        and -180.0 <= p.longitude <= 180.0
        and p.captured_at_epoch_ms > 0
    ]
    filtered.sort(key=lambda p: p.captured_at_epoch_ms)

    deduped: list[GpsPoint] = []
    for p in filtered:
        if deduped and p.captured_at_epoch_ms == deduped[-1].captured_at_epoch_ms:
            # Keep latest sample for identical timestamp.
            deduped[-1] = p
        else:
            deduped.append(p)
    return deduped


def compute_segment_speeds(points: list[GpsPoint]) -> list[float]:
    speeds: list[float] = []
    for i in range(1, len(points)):
        a = points[i - 1]
        b = points[i]
        dt_s = max((b.captured_at_epoch_ms - a.captured_at_epoch_ms) / 1000.0, 1e-3)
        dist_m = haversine_m(a.latitude, a.longitude, b.latitude, b.longitude)
        speeds.append(dist_m / dt_s)
    return speeds


def is_spike_candidate(prev_p: GpsPoint, cur_p: GpsPoint, next_p: GpsPoint, speed_cap_mps: float) -> bool:
    dt1 = max((cur_p.captured_at_epoch_ms - prev_p.captured_at_epoch_ms) / 1000.0, 1e-3)
    dt2 = max((next_p.captured_at_epoch_ms - cur_p.captured_at_epoch_ms) / 1000.0, 1e-3)
    d1 = haversine_m(prev_p.latitude, prev_p.longitude, cur_p.latitude, cur_p.longitude)
    d2 = haversine_m(cur_p.latitude, cur_p.longitude, next_p.latitude, next_p.longitude)
    d_direct = haversine_m(prev_p.latitude, prev_p.longitude, next_p.latitude, next_p.longitude)
    s1 = d1 / dt1
    s2 = d2 / dt2

    # If the route via current point is much longer than direct route and local speeds are high,
    # this is a classic "jump out and back" GPS spike.
    detour = (d1 + d2) - d_direct
    detour_ratio = d_direct / max(d1 + d2, 1e-6)
    high_speed = s1 > speed_cap_mps or s2 > speed_cap_mps
    very_high_speed = s1 > (1.5 * speed_cap_mps) and s2 > (1.5 * speed_cap_mps)
    large_detour = detour > 25.0 and detour_ratio < 0.35

    return (high_speed and large_detour) or very_high_speed


def remove_spikes(points: list[GpsPoint], base_speed_cap_mps: float) -> tuple[list[GpsPoint], int, float]:
    if len(points) <= 2:
        return points, 0, base_speed_cap_mps

    speeds = compute_segment_speeds(points)
    med_speed = median(speeds)
    sigma_robust = 1.4826 * mad(speeds, med_speed)
    adaptive_cap = med_speed + 6.0 * sigma_robust
    speed_cap = max(base_speed_cap_mps, adaptive_cap)
    speed_cap = min(speed_cap, 60.0)

    working = points[:]
    removed = 0
    changed = True

    # Iterate because removing one spike often exposes adjacent spikes.
    while changed and len(working) > 2:
        changed = False
        keep = [True] * len(working)
        for i in range(1, len(working) - 1):
            if is_spike_candidate(working[i - 1], working[i], working[i + 1], speed_cap):
                keep[i] = False
                changed = True
                removed += 1
        if changed:
            working = [p for idx, p in enumerate(working) if keep[idx]]

    return working, removed, speed_cap


def moving_average_smooth(points: list[GpsPoint], window: int) -> list[GpsPoint]:
    if len(points) <= 2 or window <= 1:
        return points
    radius = window // 2
    smoothed: list[GpsPoint] = []

    for i, p in enumerate(points):
        if i == 0 or i == len(points) - 1:
            smoothed.append(p)
            continue
        left = max(0, i - radius)
        right = min(len(points), i + radius + 1)
        neighborhood = points[left:right]
        lat = sum(n.latitude for n in neighborhood) / len(neighborhood)
        lon = sum(n.longitude for n in neighborhood) / len(neighborhood)
        smoothed.append(
            GpsPoint(
                latitude=lat,
                longitude=lon,
                captured_at_epoch_ms=p.captured_at_epoch_ms,
            )
        )

    return smoothed


def clean_track(
    raw_points: list[GpsPoint],
    max_speed_mps: float,
    smooth_window: int,
    apply_smoothing: bool,
) -> tuple[list[GpsPoint], dict[str, Any]]:
    points = dedupe_and_sort(raw_points)
    if not points:
        return [], {"input_count": 0, "removed_spikes": 0, "speed_cap_mps": max_speed_mps}

    de_spiked, removed_spikes, speed_cap = remove_spikes(points, max_speed_mps)
    cleaned = moving_average_smooth(de_spiked, smooth_window) if apply_smoothing else de_spiked

    stats = {
        "input_count": len(points),
        "output_count": len(cleaned),
        "removed_spikes": removed_spikes,
        "speed_cap_mps": round(speed_cap, 3),
    }
    return cleaned, stats


def fetch_points_for_recording(conn, recording_id: int, gps_track_json: str | None) -> list[GpsPoint]:
    rows = conn.execute(
        text(
            """
            SELECT latitude, longitude, captured_at_epoch_ms
            FROM recording_gps_points
            WHERE recording_id = :recording_id
            ORDER BY captured_at_epoch_ms ASC
            """
        ),
        {"recording_id": recording_id},
    ).fetchall()

    if rows:
        points: list[GpsPoint] = []
        for row in rows:
            points.append(
                GpsPoint(
                    latitude=float(row[0]),
                    longitude=float(row[1]),
                    captured_at_epoch_ms=int(row[2]),
                )
            )
        return points
    return parse_track_json(gps_track_json)


def update_recording_points(conn, recording_id: int, cleaned: list[GpsPoint]) -> None:
    track_json = points_to_track_json(cleaned)
    start_lat = cleaned[0].latitude if cleaned else None
    start_lon = cleaned[0].longitude if cleaned else None

    conn.execute(
        text(
            """
            UPDATE recordings
            SET gps_track_json = :track_json,
                gps_latitude = COALESCE(:start_lat, gps_latitude),
                gps_longitude = COALESCE(:start_lon, gps_longitude)
            WHERE id = :recording_id
            """
        ),
        {
            "recording_id": recording_id,
            "track_json": track_json,
            "start_lat": start_lat,
            "start_lon": start_lon,
        },
    )

    conn.execute(
        text("DELETE FROM recording_gps_points WHERE recording_id = :recording_id"),
        {"recording_id": recording_id},
    )

    if not cleaned:
        return

    values = [
        {
            "recording_id": recording_id,
            "latitude": p.latitude,
            "longitude": p.longitude,
            "captured_at_epoch_ms": p.captured_at_epoch_ms,
        }
        for p in cleaned
    ]
    conn.execute(
        text(
            """
            INSERT INTO recording_gps_points
                (recording_id, latitude, longitude, captured_at_epoch_ms)
            VALUES
                (:recording_id, :latitude, :longitude, :captured_at_epoch_ms)
            """
        ),
        values,
    )


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description="Clean GPS outliers in-place on remote DB.")
    parser.add_argument(
        "--recording-ids",
        type=str,
        default="",
        help="Comma-separated recording IDs to process. Default: all with GPS data.",
    )
    parser.add_argument(
        "--max-speed-mps",
        type=float,
        default=22.0,
        help="Baseline max plausible speed (m/s) for spike detection. Default: 22.",
    )
    parser.add_argument(
        "--smooth-window",
        type=int,
        default=5,
        help="Moving-average window size (odd integer >= 3). Default: 5.",
    )
    parser.add_argument(
        "--no-smoothing",
        action="store_true",
        help="Only remove outliers; do not smooth path.",
    )
    parser.add_argument(
        "--dry-run",
        action="store_true",
        help="Analyze and print stats only; do not write changes.",
    )
    parser.add_argument(
        "--limit",
        type=int,
        default=0,
        help="Optional limit on number of recordings processed.",
    )
    return parser.parse_args()


def main() -> None:
    args = parse_args()
    load_env_file_if_present()

    database_url = os.getenv("DATABASE_URL", "").strip()
    if not database_url:
        raise RuntimeError("DATABASE_URL is missing. Export it or set it in backend/.env.")

    smooth_window = args.smooth_window
    if smooth_window < 3:
        smooth_window = 3
    if smooth_window % 2 == 0:
        smooth_window += 1

    only_ids: set[int] = set()
    if args.recording_ids.strip():
        for token in args.recording_ids.split(","):
            token = token.strip()
            if token:
                only_ids.add(int(token))

    engine = create_engine(database_url, pool_pre_ping=True)
    where_clauses = ["(gps_track_json IS NOT NULL OR EXISTS (SELECT 1 FROM recording_gps_points p WHERE p.recording_id = recordings.id))"]
    params: dict[str, Any] = {}

    if only_ids:
        # IDs are parsed as ints, so interpolating this list is safe.
        ids_csv = ",".join(str(x) for x in sorted(only_ids))
        where_clauses.append(f"id IN ({ids_csv})")

    where_sql = " AND ".join(where_clauses)
    base_query = f"""
        SELECT id, gps_track_json
        FROM recordings
        WHERE {where_sql}
        ORDER BY id ASC
    """
    if args.limit and args.limit > 0:
        base_query += " LIMIT :limit"
        params["limit"] = args.limit

    total = 0
    changed = 0
    total_input = 0
    total_output = 0
    total_removed_spikes = 0

    with engine.begin() as conn:
        recordings = conn.execute(text(base_query), params).fetchall()
        print(f"Found {len(recordings)} recordings to inspect")

        for row in recordings:
            recording_id = int(row[0])
            gps_track_json = row[1]

            raw_points = fetch_points_for_recording(conn, recording_id, gps_track_json)
            cleaned, stats = clean_track(
                raw_points=raw_points,
                max_speed_mps=args.max_speed_mps,
                smooth_window=smooth_window,
                apply_smoothing=(not args.no_smoothing),
            )

            total += 1
            total_input += int(stats.get("input_count", 0))
            total_output += int(stats.get("output_count", 0))
            total_removed_spikes += int(stats.get("removed_spikes", 0))

            input_count = int(stats.get("input_count", 0))
            output_count = int(stats.get("output_count", 0))
            modified = points_to_track_json(dedupe_and_sort(raw_points)) != points_to_track_json(cleaned)

            if modified:
                changed += 1
                if not args.dry_run:
                    update_recording_points(conn, recording_id, cleaned)

            print(
                f"recording={recording_id} input={input_count} output={output_count} "
                f"removed_spikes={stats['removed_spikes']} speed_cap={stats['speed_cap_mps']} "
                f"modified={modified}"
            )

    if args.dry_run:
        print("\nDry run complete. No DB updates were applied.")
    else:
        print("\nUpdate complete. Cleaned tracks were written to DB.")

    print(
        f"Processed={total} changed={changed} total_points_in={total_input} "
        f"total_points_out={total_output} total_spikes_removed={total_removed_spikes}"
    )


if __name__ == "__main__":
    main()
