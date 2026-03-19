#!/usr/bin/env python3
"""
Filter GPS spikes/outliers for existing surveys in the backend database.
Pipeline: speed spike replacement -> iterative outlier removal -> optional median smoothing.
Set DRY_RUN=1 to preview without writing.
"""

import math
import os
import sys
from pathlib import Path

from sqlalchemy import delete

BACKEND_DIR = Path(__file__).resolve().parent.parent
if str(BACKEND_DIR) not in sys.path:
    sys.path.insert(0, str(BACKEND_DIR))

from app import Recording, RecordingGpsPoint, SessionLocal

MAX_SPEED_KMH = 40.0   # Points implying faster movement are treated as spikes (ground survey)
MAX_OFF_PATH_M = 10.0  # If a point is more than this (m) from the midpoint of prev/next, treat as outlier and remove it
MEDIAN_WINDOW = 5      # 0 = no median smoothing; 3 or 5 = smoother track
DRY_RUN = os.getenv("DRY_RUN", "").lower() in ("1", "true", "yes")
Point = tuple[float, float, int]


def load_dotenv_if_present() -> None:
    env_path = BACKEND_DIR / ".env"
    if not env_path.exists():
        return

    for line in env_path.read_text().splitlines():
        line = line.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        k, _, v = line.partition("=")
        os.environ.setdefault(k.strip(), v.strip().strip('"').strip("'"))


def haversine_m(lat1: float, lon1: float, lat2: float, lon2: float) -> float:
    R = 6_371_000
    phi1, phi2 = math.radians(lat1), math.radians(lat2)
    dphi = math.radians(lat2 - lat1)
    dlam = math.radians(lon2 - lon1)
    a = math.sin(dphi / 2) ** 2 + math.cos(phi1) * math.cos(phi2) * math.sin(dlam / 2) ** 2
    c = 2 * math.atan2(math.sqrt(a), math.sqrt(1 - a))
    return R * c


def speed_filter_replace_with_average(points: list[Point], max_kmh: float) -> list[Point]:
    n = len(points)
    if n < 2:
        return list(points)

    max_ms = max_kmh * 1000 / 3600
    is_spike = [False] * n
    for i in range(1, n):
        plat, plon, pts_ms = points[i - 1]
        lat, lon, ts_ms = points[i]
        dt_s = (ts_ms - pts_ms) / 1000.0
        if dt_s > 0 and haversine_m(plat, plon, lat, lon) / dt_s > max_ms:
            is_spike[i] = True

    result: list[Point] = []
    for i in range(n):
        lat, lon, ts_ms = points[i]
        if is_spike[i]:
            if i < n - 1:
                lat = (points[i - 1][0] + points[i + 1][0]) / 2
                lon = (points[i - 1][1] + points[i + 1][1]) / 2
            else:
                lat, lon = points[i - 1][0], points[i - 1][1]
        result.append((lat, lon, ts_ms))
    return result


def outlier_filter_by_distance_to_path(points: list[Point], max_off_path_m: float, max_iterations: int = 10) -> list[Point]:
    """Iteratively remove interior points that are too far from midpoint(prev,next)."""
    current = list(points)
    for _ in range(max_iterations):
        next_ = _outlier_filter_one_pass(current, max_off_path_m)
        if next_ == current:
            break
        current = next_
    return current


def _outlier_filter_one_pass(points: list[Point], max_off_path_m: float) -> list[Point]:
    n = len(points)
    if n < 3:
        return list(points)

    result: list[Point] = [points[0]]
    for i in range(1, n - 1):
        lat, lon, ts_ms = points[i]
        prev_lat, prev_lon = points[i - 1][0], points[i - 1][1]
        next_lat, next_lon = points[i + 1][0], points[i + 1][1]
        mid_lat = (prev_lat + next_lat) / 2
        mid_lon = (prev_lon + next_lon) / 2
        dist_m = haversine_m(lat, lon, mid_lat, mid_lon)
        if dist_m <= max_off_path_m:
            result.append((lat, lon, ts_ms))
    result.append(points[-1])
    return result


def median_smooth(points: list[Point], window: int) -> list[Point]:
    if window < 2 or len(points) < window:
        return points

    n = len(points)
    half = window // 2
    out: list[Point] = []
    for i in range(n):
        start = max(0, i - half)
        end = min(n, i + half + 1)
        window_points = points[start:end]
        lats = sorted(p[0] for p in window_points)
        lons = sorted(p[1] for p in window_points)
        ts = points[i][2]
        mid = len(window_points) // 2
        out.append((lats[mid], lons[mid], ts))
    return out


def count_changes(original: list[Point], filtered: list[Point]) -> int:
    coord_changes = sum(1 for src, dst in zip(original, filtered) if (src[0], src[1]) != (dst[0], dst[1]))
    return coord_changes + abs(len(original) - len(filtered))


def run():
    load_dotenv_if_present()
    print("GPS spike filter script")
    print(f"  MAX_SPEED_KMH={MAX_SPEED_KMH}, MAX_OFF_PATH_M={MAX_OFF_PATH_M}, MEDIAN_WINDOW={MEDIAN_WINDOW}, DRY_RUN={DRY_RUN}")
    db = SessionLocal()
    try:
        recording_ids = [r.recording_id for r in db.query(RecordingGpsPoint.recording_id).distinct().all()]
        if not recording_ids:
            print("No recordings with GPS points found.")
            return

        print(f"Found {len(recording_ids)} recording(s) with GPS points.")
        updated = 0
        first_updated_rid = None
        for rid in recording_ids:
            rows = db.query(RecordingGpsPoint).filter(RecordingGpsPoint.recording_id == rid).order_by(
                RecordingGpsPoint.captured_at_epoch_ms
            ).all()
            points = [(r.latitude, r.longitude, r.captured_at_epoch_ms) for r in rows]
            original_count = len(points)
            filtered = speed_filter_replace_with_average(points, MAX_SPEED_KMH)
            filtered = outlier_filter_by_distance_to_path(filtered, MAX_OFF_PATH_M)
            if MEDIAN_WINDOW >= 2:
                filtered = median_smooth(filtered, MEDIAN_WINDOW)

            n_changed = count_changes(points, filtered)
            if n_changed == 0:
                continue

            updated += 1
            if first_updated_rid is None:
                first_updated_rid = rid
            removed_count = max(0, original_count - len(filtered))
            print(f"  Recording {rid}: {original_count} points, {n_changed} changed, {removed_count} removed")
            if DRY_RUN:
                continue

            db.execute(delete(RecordingGpsPoint).where(RecordingGpsPoint.recording_id == rid))
            for lat, lon, ts_ms in filtered:
                db.add(RecordingGpsPoint(recording_id=rid, latitude=lat, longitude=lon, captured_at_epoch_ms=ts_ms))
            rec = db.get(Recording, rid)
            if rec and filtered:
                rec.gps_latitude = filtered[0][0]
                rec.gps_longitude = filtered[0][1]

        if not DRY_RUN and updated:
            db.flush()
            db.commit()
            print(f"Committed updates for {updated} recording(s).")
            if first_updated_rid is not None:
                db.expire_all()
                check = db.query(RecordingGpsPoint).filter(
                    RecordingGpsPoint.recording_id == first_updated_rid
                ).order_by(RecordingGpsPoint.captured_at_epoch_ms).limit(3).all()
                if check:
                    print(f"  Verified recording {first_updated_rid} in DB: first point lat={check[0].latitude:.6f} lon={check[0].longitude:.6f}")
        elif DRY_RUN and updated:
            print(f"DRY_RUN: would update {updated} recording(s).")
        else:
            print("No recordings needed updates.")

    finally:
        db.close()


if __name__ == "__main__":
    run()
