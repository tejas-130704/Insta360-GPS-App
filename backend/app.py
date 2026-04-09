import hashlib
import json
import logging
import os
from contextlib import asynccontextmanager
from datetime import datetime, timedelta, timezone
from pathlib import Path
from typing import Any, Iterable, Optional
from uuid import uuid4

import bcrypt
from fastapi import Depends, FastAPI, Header, HTTPException, Request, UploadFile
from fastapi.middleware.cors import CORSMiddleware
from fastapi.security import HTTPAuthorizationCredentials, HTTPBearer
from fastapi.responses import JSONResponse
from jose import JWTError, jwt
from jose.exceptions import ExpiredSignatureError
from fastapi.exceptions import RequestValidationError
from pydantic import BaseModel, ConfigDict, EmailStr
from sqlalchemy import BigInteger, Boolean, DateTime, Float, ForeignKey, Integer, String, Text, create_engine, func, insert, or_, text
from sqlalchemy.orm import DeclarativeBase, Mapped, Session, mapped_column, relationship, sessionmaker


UTC = timezone.utc
SECRET_KEY = os.getenv("SECRET_KEY", "change-me-in-production")
ALGORITHM = "HS256"
TOKEN_EXPIRE_HOURS = int(os.getenv("TOKEN_EXPIRE_HOURS", "48"))
CORS_ORIGINS = os.getenv("CORS_ORIGINS", "*")
RUNNING_ON_CLOUD_RUN = bool((os.getenv("K_SERVICE") or "").strip())
_DATABASE_URL_FROM_ENV = (os.getenv("DATABASE_URL") or "").strip()
if _DATABASE_URL_FROM_ENV:
    DATABASE_URL = _DATABASE_URL_FROM_ENV
else:
    if RUNNING_ON_CLOUD_RUN:
        raise RuntimeError("DATABASE_URL must be configured on Cloud Run; refusing SQLite fallback.")
    DATABASE_URL = f"sqlite:///{Path(__file__).resolve().parent / 'survey360.db'}"
STORE_METADATA_FILES = os.getenv("STORE_METADATA_FILES", "true").lower() == "true"
PROCESSING_API_KEY = os.getenv("PROCESSING_API_KEY", "")
MAX_MULTIPART_PART_SIZE_MB = int(os.getenv("MAX_MULTIPART_PART_SIZE_MB", "128"))
MAX_MULTIPART_PART_SIZE_BYTES = MAX_MULTIPART_PART_SIZE_MB * 1024 * 1024
# When STORE_METADATA_FILES writes a JSON sidecar, do not embed multi‑MB strings twice (saves peak RSS on small Cloud Run limits).
_METADATA_SIDECAR_MAX_FIELD_CHARS = int(os.getenv("METADATA_SIDECAR_MAX_FIELD_CHARS", "524288"))
_UPLOAD_FILE_CHUNK_BYTES = int(os.getenv("UPLOAD_FILE_CHUNK_BYTES", str(1024 * 1024)))
EXPECTED_DATABASE_NAME = (os.getenv("EXPECTED_DATABASE_NAME") or "").strip()

BASE_DIR = Path(__file__).resolve().parent
STORAGE_DIR = BASE_DIR / "storage"
STORAGE_DIR.mkdir(parents=True, exist_ok=True)

is_sqlite = DATABASE_URL.startswith("sqlite")
if RUNNING_ON_CLOUD_RUN and is_sqlite and os.getenv("ALLOW_SQLITE_IN_CLOUD_RUN", "false").lower() != "true":
    raise RuntimeError("Cloud Run cannot use SQLite for production traffic. Set DATABASE_URL to Cloud SQL/Postgres.")
engine = create_engine(
    DATABASE_URL,
    connect_args={"check_same_thread": False} if is_sqlite else {},
    pool_pre_ping=True,
)
SessionLocal = sessionmaker(bind=engine, autoflush=False, autocommit=False)
auth_scheme = HTTPBearer(auto_error=False)

# bcrypt accepts at most 72 bytes; for longer passwords we pre-hash with SHA256
BCRYPT_MAX_BYTES = 72


def _password_bytes(password: str) -> bytes:
    raw = password.encode("utf-8")
    if len(raw) > BCRYPT_MAX_BYTES:
        raw = hashlib.sha256(raw).hexdigest().encode("utf-8")
    return raw


def hash_password(password: str) -> str:
    return bcrypt.hashpw(_password_bytes(password), bcrypt.gensalt()).decode("utf-8")


def verify_password(plain: str, hashed: str) -> bool:
    return bcrypt.checkpw(_password_bytes(plain), hashed.encode("utf-8"))


class Base(DeclarativeBase):
    pass


class User(Base):
    __tablename__ = "users"
    id: Mapped[int] = mapped_column(Integer, primary_key=True)
    name: Mapped[str] = mapped_column(String(100))
    email: Mapped[str] = mapped_column(String(255), unique=True)
    password_hash: Mapped[str] = mapped_column(String(255))
    recordings: Mapped[list["Recording"]] = relationship(back_populates="user")


class Recording(Base):
    __tablename__ = "recordings"
    id: Mapped[int] = mapped_column(Integer, primary_key=True)
    user_id: Mapped[int] = mapped_column(ForeignKey("users.id"))
    surveyor_name: Mapped[str] = mapped_column(String(100))
    area_name: Mapped[str] = mapped_column(String(100))
    district: Mapped[str] = mapped_column(String(100))
    pin_code: Mapped[str] = mapped_column(String(20))
    state: Mapped[str] = mapped_column(String(100))
    captured_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))
    uploaded_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))
    remote_path: Mapped[str] = mapped_column(String(500))
    has_file: Mapped[bool] = mapped_column(Boolean, default=False)
    recording_logical_name: Mapped[Optional[str]] = mapped_column(String(255), nullable=True)
    camera_file_name: Mapped[Optional[str]] = mapped_column(String(255), nullable=True)
    camera_file_path: Mapped[Optional[str]] = mapped_column(String(1024), nullable=True)
    gps_latitude: Mapped[Optional[float]] = mapped_column(Float, nullable=True)
    gps_longitude: Mapped[Optional[float]] = mapped_column(Float, nullable=True)
    gps_track_json: Mapped[Optional[str]] = mapped_column(Text, nullable=True)
    # Unfiltered GPS samples as received from the device (optional; nullable for older clients).
    gps_track_raw_json: Mapped[Optional[str]] = mapped_column(Text, nullable=True)
    imu_track_json: Mapped[Optional[str]] = mapped_column(Text, nullable=True)
    imu_summary_json: Mapped[Optional[str]] = mapped_column(Text, nullable=True)
    client_upload_id: Mapped[Optional[str]] = mapped_column(String(64), nullable=True, index=True)
    user: Mapped[User] = relationship(back_populates="recordings")


class RecordingGpsPoint(Base):
    """Filtered GPS track (matches `gps_track_json`)."""
    __tablename__ = "recording_gps_points"
    id: Mapped[int] = mapped_column(Integer, primary_key=True)
    recording_id: Mapped[int] = mapped_column(ForeignKey("recordings.id"))
    latitude: Mapped[float] = mapped_column(Float)
    longitude: Mapped[float] = mapped_column(Float)
    captured_at_epoch_ms: Mapped[int] = mapped_column(BigInteger)


class RecordingGpsPointRaw(Base):
    """Raw GPS samples before filtering (matches `gps_track_raw_json`)."""
    __tablename__ = "recording_gps_points_raw"
    id: Mapped[int] = mapped_column(Integer, primary_key=True)
    recording_id: Mapped[int] = mapped_column(ForeignKey("recordings.id"))
    latitude: Mapped[float] = mapped_column(Float)
    longitude: Mapped[float] = mapped_column(Float)
    captured_at_epoch_ms: Mapped[int] = mapped_column(BigInteger)


class RecordingImuSample(Base):
    __tablename__ = "recording_imu_samples"
    id: Mapped[int] = mapped_column(Integer, primary_key=True)
    recording_id: Mapped[int] = mapped_column(ForeignKey("recordings.id"))
    source: Mapped[str] = mapped_column(String(32))
    sensor_type: Mapped[str] = mapped_column(String(32))
    x: Mapped[float] = mapped_column(Float)
    y: Mapped[float] = mapped_column(Float)
    z: Mapped[float] = mapped_column(Float)
    captured_at_epoch_ms: Mapped[int] = mapped_column(BigInteger)


_db_ready = False
_connected_database_name: Optional[str] = None


def _masked_database_url(url: str) -> str:
    try:
        # Hide password in URL logs.
        if "://" in url and "@" in url:
            scheme, rest = url.split("://", 1)
            creds, host_part = rest.split("@", 1)
            if ":" in creds:
                user = creds.split(":", 1)[0]
                return f"{scheme}://{user}:***@{host_part}"
        return url
    except Exception:
        return url


def _resolve_connected_database_name() -> str:
    if is_sqlite:
        return Path(DATABASE_URL.rsplit("/", 1)[-1]).name
    with engine.connect() as conn:
        value = conn.execute(text("SELECT current_database()")).scalar()
    return str(value or "").strip()


def _verify_database_target():
    global _connected_database_name
    db_name = _resolve_connected_database_name()
    _connected_database_name = db_name
    if EXPECTED_DATABASE_NAME and db_name != EXPECTED_DATABASE_NAME:
        raise RuntimeError(
            f"Connected database '{db_name}' does not match EXPECTED_DATABASE_NAME '{EXPECTED_DATABASE_NAME}'."
        )


def _init_db():
    import time

    global _db_ready
    logging.info(
        "DB startup: cloud_run=%s engine=%s url=%s",
        RUNNING_ON_CLOUD_RUN,
        "sqlite" if is_sqlite else "postgres",
        _masked_database_url(DATABASE_URL),
    )
    for attempt in range(5):
        try:
            Base.metadata.create_all(bind=engine)
            _verify_database_target()
            _ensure_runtime_schema()
            _db_ready = True
            logging.info(
                "DB startup complete; schema initialized. connected_database_name=%s expected_database_name=%s",
                _connected_database_name or "",
                EXPECTED_DATABASE_NAME or "",
            )
            return
        except Exception as exc:
            logging.warning("DB init attempt %d/5 failed: %s", attempt + 1, exc)
            if attempt < 4:
                time.sleep(2 ** attempt)
    logging.error("DB init failed after 5 attempts; starting in degraded mode")


def _ensure_runtime_schema():
    with engine.begin() as conn:
        if not is_sqlite:
            # Postgres runtime migration for existing deployments
            conn.execute(
                text(
                    """
                    ALTER TABLE recordings
                    ADD COLUMN IF NOT EXISTS recording_logical_name VARCHAR(255),
                    ADD COLUMN IF NOT EXISTS camera_file_name VARCHAR(255),
                    ADD COLUMN IF NOT EXISTS camera_file_path VARCHAR(1024),
                    ADD COLUMN IF NOT EXISTS gps_latitude DOUBLE PRECISION,
                    ADD COLUMN IF NOT EXISTS gps_longitude DOUBLE PRECISION,
                    ADD COLUMN IF NOT EXISTS gps_track_json TEXT,
                    ADD COLUMN IF NOT EXISTS imu_track_json TEXT,
                    ADD COLUMN IF NOT EXISTS imu_summary_json TEXT,
                    ADD COLUMN IF NOT EXISTS client_upload_id VARCHAR(64),
                    ADD COLUMN IF NOT EXISTS gps_track_raw_json TEXT
                    """
                )
            )
            conn.execute(
                text(
                    """
                    CREATE TABLE IF NOT EXISTS recording_gps_points (
                        id SERIAL PRIMARY KEY,
                        recording_id INTEGER NOT NULL REFERENCES recordings(id),
                        latitude DOUBLE PRECISION NOT NULL,
                        longitude DOUBLE PRECISION NOT NULL,
                        captured_at_epoch_ms BIGINT NOT NULL
                    )
                    """
                )
            )
            conn.execute(
                text(
                    """
                    ALTER TABLE recording_gps_points
                    ALTER COLUMN captured_at_epoch_ms TYPE BIGINT
                    """
                )
            )
            conn.execute(
                text(
                    """
                    CREATE TABLE IF NOT EXISTS recording_imu_samples (
                        id SERIAL PRIMARY KEY,
                        recording_id INTEGER NOT NULL REFERENCES recordings(id),
                        source VARCHAR(32) NOT NULL,
                        sensor_type VARCHAR(32) NOT NULL,
                        x DOUBLE PRECISION NOT NULL,
                        y DOUBLE PRECISION NOT NULL,
                        z DOUBLE PRECISION NOT NULL,
                        captured_at_epoch_ms BIGINT NOT NULL
                    )
                    """
                )
            )
            conn.execute(
                text(
                    """
                    CREATE INDEX IF NOT EXISTS idx_recording_imu_samples_recording_id
                    ON recording_imu_samples(recording_id)
                    """
                )
            )
            conn.execute(
                text(
                    """
                    CREATE INDEX IF NOT EXISTS idx_recording_imu_samples_ts
                    ON recording_imu_samples(captured_at_epoch_ms)
                    """
                )
            )
            conn.execute(
                text(
                    """
                    CREATE INDEX IF NOT EXISTS idx_recordings_client_upload_id
                    ON recordings(client_upload_id)
                    """
                )
            )
            conn.execute(
                text(
                    """
                    CREATE TABLE IF NOT EXISTS recording_gps_points_raw (
                        id SERIAL PRIMARY KEY,
                        recording_id INTEGER NOT NULL REFERENCES recordings(id),
                        latitude DOUBLE PRECISION NOT NULL,
                        longitude DOUBLE PRECISION NOT NULL,
                        captured_at_epoch_ms BIGINT NOT NULL
                    )
                    """
                )
            )
            conn.execute(
                text(
                    """
                    ALTER TABLE recording_gps_points_raw
                    ALTER COLUMN captured_at_epoch_ms TYPE BIGINT
                    """
                )
            )
            conn.execute(
                text(
                    """
                    CREATE INDEX IF NOT EXISTS idx_recording_gps_points_raw_recording_id
                    ON recording_gps_points_raw(recording_id)
                    """
                )
            )
            return

        cols = [row[1] for row in conn.execute(text("PRAGMA table_info(recordings)")).fetchall()]
        alter_statements = []
        if "recording_logical_name" not in cols:
            alter_statements.append("ALTER TABLE recordings ADD COLUMN recording_logical_name VARCHAR(255)")
        if "camera_file_name" not in cols:
            alter_statements.append("ALTER TABLE recordings ADD COLUMN camera_file_name VARCHAR(255)")
        if "camera_file_path" not in cols:
            alter_statements.append("ALTER TABLE recordings ADD COLUMN camera_file_path VARCHAR(1024)")
        if "gps_latitude" not in cols:
            alter_statements.append("ALTER TABLE recordings ADD COLUMN gps_latitude FLOAT")
        if "gps_longitude" not in cols:
            alter_statements.append("ALTER TABLE recordings ADD COLUMN gps_longitude FLOAT")
        if "gps_track_json" not in cols:
            alter_statements.append("ALTER TABLE recordings ADD COLUMN gps_track_json TEXT")
        if "imu_track_json" not in cols:
            alter_statements.append("ALTER TABLE recordings ADD COLUMN imu_track_json TEXT")
        if "imu_summary_json" not in cols:
            alter_statements.append("ALTER TABLE recordings ADD COLUMN imu_summary_json TEXT")
        if "client_upload_id" not in cols:
            alter_statements.append("ALTER TABLE recordings ADD COLUMN client_upload_id VARCHAR(64)")
        if "gps_track_raw_json" not in cols:
            alter_statements.append("ALTER TABLE recordings ADD COLUMN gps_track_raw_json TEXT")
        for stmt in alter_statements:
            conn.execute(text(stmt))

        conn.execute(
            text(
                """
                CREATE TABLE IF NOT EXISTS recording_gps_points (
                    id INTEGER PRIMARY KEY,
                    recording_id INTEGER NOT NULL,
                    latitude FLOAT NOT NULL,
                    longitude FLOAT NOT NULL,
                    captured_at_epoch_ms BIGINT NOT NULL,
                    FOREIGN KEY(recording_id) REFERENCES recordings (id)
                )
                """
            )
        )
        conn.execute(
            text(
                """
                CREATE TABLE IF NOT EXISTS recording_gps_points_raw (
                    id INTEGER PRIMARY KEY,
                    recording_id INTEGER NOT NULL,
                    latitude FLOAT NOT NULL,
                    longitude FLOAT NOT NULL,
                    captured_at_epoch_ms BIGINT NOT NULL,
                    FOREIGN KEY(recording_id) REFERENCES recordings (id)
                )
                """
            )
        )
        conn.execute(
            text(
                """
                CREATE TABLE IF NOT EXISTS recording_imu_samples (
                    id INTEGER PRIMARY KEY,
                    recording_id INTEGER NOT NULL,
                    source VARCHAR(32) NOT NULL,
                    sensor_type VARCHAR(32) NOT NULL,
                    x FLOAT NOT NULL,
                    y FLOAT NOT NULL,
                    z FLOAT NOT NULL,
                    captured_at_epoch_ms BIGINT NOT NULL,
                    FOREIGN KEY(recording_id) REFERENCES recordings (id)
                )
                """
            )
        )


class AuthRequest(BaseModel):
    model_config = ConfigDict(extra="ignore")
    name: Optional[str] = None
    email: str
    password: str


class AuthResponse(BaseModel):
    userId: int
    name: str
    email: EmailStr
    token: str


class UploadResponse(BaseModel):
    recordingId: int
    remotePath: str
    uploadedAt: str
    clientUploadId: str
    databaseEngine: str
    connectedDatabaseName: Optional[str] = None
    databaseTxId: Optional[int] = None


class VerifyUploadResponse(BaseModel):
    found: bool
    recordingId: Optional[int] = None
    userId: Optional[int] = None
    clientUploadId: Optional[str] = None
    uploadedAt: Optional[str] = None
    databaseEngine: str
    connectedDatabaseName: Optional[str] = None
    expectedDatabaseName: Optional[str] = None
    databaseNameMatchesExpected: bool


class ProcessingRecording(BaseModel):
    recordingId: int
    userId: int
    surveyorName: str
    areaName: str
    district: str
    pinCode: str
    state: str
    capturedAt: str
    uploadedAt: str
    remotePath: str
    hasFile: bool
    recordingLogicalName: Optional[str] = None
    cameraFileName: Optional[str] = None
    cameraFilePath: Optional[str] = None
    gpsLatitude: Optional[float] = None
    gpsLongitude: Optional[float] = None
    gpsTrackJson: Optional[str] = None
    gpsTrackRawJson: Optional[str] = None
    imuTrackJson: Optional[str] = None
    imuSummaryJson: Optional[str] = None


def db_session():
    db = SessionLocal()
    try:
        yield db
    finally:
        db.close()


def create_token(user_id: int) -> str:
    payload = {"sub": str(user_id), "exp": datetime.now(UTC) + timedelta(hours=TOKEN_EXPIRE_HOURS)}
    return jwt.encode(payload, SECRET_KEY, algorithm=ALGORITHM)


def get_user_from_token(token: str, db: Session) -> User:
    token = (token or "").strip()
    if not token:
        raise HTTPException(status_code=401, detail="Missing token")
    if token.lower().startswith("bearer "):
        token = token[7:].strip()
    try:
        payload = jwt.decode(token, SECRET_KEY, algorithms=[ALGORITHM])
        user_id = int(payload["sub"])
    except ExpiredSignatureError:
        raise HTTPException(status_code=401, detail="Token expired")
    except (JWTError, ValueError, KeyError):
        raise HTTPException(status_code=401, detail="Invalid token")
    user = db.get(User, user_id)
    if user is None:
        raise HTTPException(status_code=401, detail="User not found")
    return user


def parse_optional_float(value: Optional[str]) -> Optional[float]:
    if value is None or value == "":
        return None
    try:
        return float(value)
    except ValueError:
        return None


def _embed_or_omit_large_json_field(raw: Optional[str], field_name: str) -> Optional[str]:
    """Avoid duplicating huge JSON in metadata sidecar (full copy still lives in DB columns)."""
    if raw is None or raw == "":
        return None
    if len(raw) <= _METADATA_SIDECAR_MAX_FIELD_CHARS:
        return raw
    return f"<omitted {len(raw)} chars; stored in database column {field_name}>"


async def _write_upload_file_in_chunks(upload: UploadFile, dest: Path) -> None:
    """Stream multipart file to disk instead of buffering the entire body in RAM."""
    dest.parent.mkdir(parents=True, exist_ok=True)
    chunk = max(64 * 1024, min(_UPLOAD_FILE_CHUNK_BYTES, 8 * 1024 * 1024))
    with dest.open("wb") as out:
        while True:
            block = await upload.read(chunk)
            if not block:
                break
            out.write(block)


def parse_imu_track(imu_track_json: Optional[str]) -> list[dict[str, Any]]:
    if not imu_track_json:
        return []
    try:
        payload = json.loads(imu_track_json)
    except Exception:
        return []
    if not isinstance(payload, list):
        return []

    samples: list[dict[str, Any]] = []
    for item in payload:
        if not isinstance(item, dict):
            continue
        source = str(item.get("source") or "").strip().upper()
        sensor_type = str(item.get("sensorType") or "").strip().upper()
        x = item.get("x")
        y = item.get("y")
        z = item.get("z")
        ts = item.get("capturedAtEpochMs")
        if not source or not sensor_type:
            continue
        try:
            samples.append(
                {
                    "source": source,
                    "sensor_type": sensor_type,
                    "x": float(x),
                    "y": float(y),
                    "z": float(z),
                    "captured_at_epoch_ms": int(ts),
                }
            )
        except (TypeError, ValueError):
            continue
    return samples


def _persist_gps_points_from_json(
    db: Session,
    recording_id: int,
    gps_json: Optional[str],
    model_cls: type,
) -> None:
    """Parse GPS JSON array and insert rows; upload stays successful if parsing fails."""
    if not gps_json:
        return
    try:
        points = json.loads(gps_json)
        if not isinstance(points, list):
            return
        rows: list[dict[str, Any]] = []
        for p in points:
            if not isinstance(p, dict):
                continue
            lat = p.get("latitude")
            lng = p.get("longitude")
            ts = p.get("capturedAtEpochMs")
            if lat is None or lng is None or ts is None:
                continue
            rows.append(
                {
                    "recording_id": recording_id,
                    "latitude": float(lat),
                    "longitude": float(lng),
                    "captured_at_epoch_ms": int(ts),
                }
            )
        if rows:
            db.execute(insert(model_cls), rows)
            db.commit()
    except Exception:
        db.rollback()


def require_processing_api_key(
    x_processing_api_key: Optional[str] = Header(default=None, alias="X-Processing-API-Key"),
):
    expected = (PROCESSING_API_KEY or "").strip()
    if not expected:
        raise HTTPException(status_code=500, detail="PROCESSING_API_KEY not configured")
    provided = (x_processing_api_key or "").strip()
    if not provided or provided != expected:
        raise HTTPException(status_code=401, detail="Invalid processing API key")
    return True


def _camera_name_variants(name: str) -> set[str]:
    raw = (name or "").strip()
    if not raw:
        return set()
    if raw.lower().endswith(".insv"):
        base = raw[:-5]
        return {raw, base}
    return {raw, f"{raw}.insv"}


def _path_basename(path: str) -> str:
    """Last path segment, accepting / or \\ (device exports vary)."""
    p = (path or "").strip()
    if not p:
        return ""
    p = p.replace("\\", "/")
    return p.rsplit("/", 1)[-1].strip()


def _sql_path_contains_literal(needle: str):
    """Substring match without SQL LIKE wildcard semantics (_ and % are literal)."""
    hay = func.coalesce(Recording.camera_file_path, "")
    if is_sqlite:
        return func.instr(hay, needle) > 0
    return func.strpos(hay, needle) > 0


def _expand_requested_camera_variants(requested: Iterable[str]) -> set[str]:
    """All filename variants for lookup, including basename if a path was passed."""
    variants: set[str] = set()
    for raw in requested:
        s = (raw or "").strip()
        if not s:
            continue
        variants |= _camera_name_variants(s)
        base = _path_basename(s)
        if base and base != s:
            variants |= _camera_name_variants(base)
    return {v for v in variants if v}


def _recording_matches_camera_variants(rec: Recording, variants: set[str]) -> bool:
    """
    Match stored camera_file_name or basename(camera_file_path) against requested variants.
    Comparison is case-insensitive for the .insv basename (camera vendors differ).
    """
    if not variants:
        return False
    expanded_lower = {v.lower() for v in variants}
    for raw in (rec.camera_file_name, rec.camera_file_path):
        if not raw or not str(raw).strip():
            continue
        raw_s = str(raw).strip()
        for piece in (raw_s, _path_basename(raw_s)):
            if not piece:
                continue
            for cand in _camera_name_variants(piece):
                if cand in variants or cand.lower() in expanded_lower:
                    return True
    return False


def _parse_camera_file_names_query(request: Request) -> list[str]:
    """Support ?a=x&a=y (repeated) and comma-separated values in each part."""
    out: list[str] = []
    for part in request.query_params.getlist("camera_file_names"):
        for chunk in (part or "").split(","):
            s = chunk.strip()
            if s:
                out.append(s)
    return out


def _processing_dedupe_key(rec: Recording) -> str:
    """Stable key per logical camera file; scoped by user so different surveys don't merge."""
    name = (rec.camera_file_name or "").strip()
    if name:
        canon = name.lower()
    else:
        canon = _path_basename(rec.camera_file_path or "").lower()
    if not canon:
        return f"{rec.user_id}:id:{rec.id}"
    return f"{rec.user_id}:{canon}"


def _dedupe_recordings_keep_first_per_camera(rows: list[Recording]) -> list[Recording]:
    """
    Rows are expected newest-first. Keep the first row per (user, camera file) so duplicate
    uploads return a single gps_track_json (identical duplicates collapse to one response item).
    """
    seen: set[str] = set()
    out: list[Recording] = []
    for r in rows:
        k = _processing_dedupe_key(r)
        if k in seen:
            continue
        seen.add(k)
        out.append(r)
    return out


@asynccontextmanager
async def lifespan(_app: FastAPI):
    _init_db()
    yield


app = FastAPI(title="Survey 360 API", lifespan=lifespan)
app.add_middleware(
    CORSMiddleware,
    allow_origins=[origin.strip() for origin in CORS_ORIGINS.split(",")] if CORS_ORIGINS != "*" else ["*"],
    allow_credentials=True,
    allow_methods=["*"],
    allow_headers=["*"],
)


@app.exception_handler(RequestValidationError)
def validation_exception_handler(_request, exc: RequestValidationError):
    errors = exc.errors()
    first = errors[0] if errors else {}
    msg = first.get("msg", "Invalid request")
    loc = first.get("loc", ())
    if loc:
        field = loc[-1] if isinstance(loc[-1], str) else ".".join(str(x) for x in loc)
        msg = f"{field}: {msg}"
    return JSONResponse(status_code=400, content={"detail": msg})


@app.get("/health")
def health_check(db: Session = Depends(db_session)):
    db_ok = True
    connected_name = _connected_database_name
    try:
        db.execute(text("SELECT 1"))
        if not connected_name:
            connected_name = _resolve_connected_database_name()
    except Exception:
        db_ok = False
    return {
        "status": "ok" if (db_ok and _db_ready) else "degraded",
        "service": "survey360-backend",
        "database": "ok" if db_ok else "unreachable",
        "database_engine": "sqlite" if is_sqlite else "postgres",
        "connected_database_name": connected_name,
        "expected_database_name": EXPECTED_DATABASE_NAME or None,
        "database_name_matches_expected": (connected_name == EXPECTED_DATABASE_NAME) if EXPECTED_DATABASE_NAME else None,
        "running_on_cloud_run": RUNNING_ON_CLOUD_RUN,
        "schema_initialized": _db_ready,
    }


@app.post("/auth/signup", response_model=AuthResponse)
def signup(request: AuthRequest, db: Session = Depends(db_session)):
    name = (request.name or "").strip()
    if not name:
        raise HTTPException(status_code=400, detail="Name is required")
    email = (request.email or "").strip().lower()
    if not email:
        raise HTTPException(status_code=400, detail="Email is required")
    if not (request.password or "").strip():
        raise HTTPException(status_code=400, detail="Password is required")
    if db.query(User).filter(User.email == email).first():
        raise HTTPException(status_code=400, detail="Email already registered")
    user = User(name=name, email=email, password_hash=hash_password(request.password))
    db.add(user)
    db.commit()
    db.refresh(user)
    return AuthResponse(userId=user.id, name=user.name, email=user.email, token=create_token(user.id))


@app.post("/auth/login", response_model=AuthResponse)
def login(request: AuthRequest, db: Session = Depends(db_session)):
    email = (request.email or "").strip().lower()
    user = db.query(User).filter(User.email == email).first()
    if user is None or not verify_password(request.password, user.password_hash):
        raise HTTPException(status_code=401, detail="Invalid credentials")
    return AuthResponse(userId=user.id, name=user.name, email=user.email, token=create_token(user.id))


@app.post("/recordings/upload", response_model=UploadResponse)
async def upload_recording(
    request: Request,
    db: Session = Depends(db_session),
    credentials: Optional[HTTPAuthorizationCredentials] = Depends(auth_scheme),
):
    payload: dict[str, Any] = {}
    file: Optional[UploadFile] = None
    content_type = (request.headers.get("content-type") or "").lower()
    if "application/json" in content_type:
        try:
            body = await request.json()
        except Exception:
            raise HTTPException(status_code=400, detail="Invalid JSON body")
        if isinstance(body, dict):
            payload = body
    else:
        try:
            form = await request.form(max_part_size=MAX_MULTIPART_PART_SIZE_BYTES)
        except TypeError:
            # Older Starlette versions don't expose max_part_size.
            form = await request.form()
        payload = dict(form)
        maybe_file = payload.get("file")
        if isinstance(maybe_file, UploadFile) or (
            hasattr(maybe_file, "filename") and hasattr(maybe_file, "read")
        ):
            file = maybe_file

    def get_required(name: str) -> str:
        value = payload.get(name)
        if value is None:
            raise HTTPException(status_code=400, detail=f"{name}: Field required")
        return str(value)

    def get_optional(name: str) -> Optional[str]:
        value = payload.get(name)
        if value is None:
            return None
        value_str = str(value)
        return value_str if value_str != "" else None

    token = get_optional("token")
    surveyorName = get_required("surveyorName")
    areaName = get_required("areaName")
    district = get_required("district")
    pinCode = get_required("pinCode")
    state = get_required("state")
    capturedAt = get_required("capturedAt")
    recordingLogicalName = get_optional("recordingLogicalName")
    cameraFileName = get_optional("cameraFileName")
    cameraFilePath = get_optional("cameraFilePath")
    gpsLatitude = get_optional("gpsLatitude")
    gpsLongitude = get_optional("gpsLongitude")
    gpsTrackJson = get_optional("gpsTrackJson")
    gpsTrackRawJson = get_optional("gpsTrackRawJson")
    imuTrackJson = get_optional("imuTrackJson")
    imuSummaryJson = get_optional("imuSummaryJson")
    clientUploadId = get_optional("clientUploadId")
    if clientUploadId is not None and len(clientUploadId) > 64:
        raise HTTPException(status_code=400, detail="clientUploadId must be <= 64 chars")
    if not clientUploadId:
        clientUploadId = uuid4().hex

    # Prefer explicit form token from app; if absent in future, accept Authorization bearer.
    chosen_token = (token or "").strip()
    if not chosen_token and credentials:
        chosen_token = credentials.credentials
    user = get_user_from_token(chosen_token, db)

    try:
        captured_at_dt = datetime.strptime(capturedAt, "%Y-%m-%d %H:%M:%S").replace(tzinfo=UTC)
    except ValueError:
        raise HTTPException(status_code=400, detail="capturedAt format must be YYYY-MM-DD HH:MM:SS")

    uploaded_at = datetime.now(UTC)
    remote_path = f"{user.id}/{areaName}_{int(uploaded_at.timestamp())}"
    file_saved_path = STORAGE_DIR / remote_path
    file_saved_path.parent.mkdir(parents=True, exist_ok=True)

    has_file = False
    if file is not None:
        suffix = Path(file.filename or "recording.insv").suffix or ".insv"
        file_saved_path = file_saved_path.with_suffix(suffix)
        await _write_upload_file_in_chunks(file, file_saved_path)
        has_file = True
    elif STORE_METADATA_FILES:
        file_saved_path = file_saved_path.with_suffix(".metadata")
        file_saved_path.write_text(
            json.dumps(
                {
                    "message": "No binary file attached; metadata-only upload.",
                    "recordingLogicalName": recordingLogicalName,
                    "cameraFileName": cameraFileName,
                    "cameraFilePath": cameraFilePath,
                    "gpsLatitude": gpsLatitude,
                    "gpsLongitude": gpsLongitude,
                    "gpsTrackJson": _embed_or_omit_large_json_field(gpsTrackJson, "gps_track_json"),
                    "gpsTrackRawJson": _embed_or_omit_large_json_field(gpsTrackRawJson, "gps_track_raw_json"),
                    "imuTrackJson": _embed_or_omit_large_json_field(imuTrackJson, "imu_track_json"),
                    "imuSummaryJson": _embed_or_omit_large_json_field(imuSummaryJson, "imu_summary_json"),
                },
                ensure_ascii=True,
                indent=2,
            )
        )
    else:
        file_saved_path = Path(f"{remote_path}.metadata")

    persisted_remote_path = (
        str(file_saved_path.relative_to(STORAGE_DIR))
        if str(file_saved_path).startswith(str(STORAGE_DIR))
        else str(file_saved_path)
    )

    recording = Recording(
        user_id=user.id,
        surveyor_name=surveyorName,
        area_name=areaName,
        district=district,
        pin_code=pinCode,
        state=state,
        captured_at=captured_at_dt,
        uploaded_at=uploaded_at,
        remote_path=persisted_remote_path,
        has_file=has_file,
        recording_logical_name=recordingLogicalName,
        camera_file_name=cameraFileName,
        camera_file_path=cameraFilePath,
        gps_latitude=parse_optional_float(gpsLatitude),
        gps_longitude=parse_optional_float(gpsLongitude),
        gps_track_json=gpsTrackJson,
        gps_track_raw_json=gpsTrackRawJson,
        imu_track_json=imuTrackJson,
        imu_summary_json=imuSummaryJson,
        client_upload_id=clientUploadId,
    )
    db.add(recording)
    db.commit()
    db.refresh(recording)
    logging.info(
        "Upload persisted recording_id=%s user_id=%s has_file=%s client_upload_id=%s connected_database_name=%s",
        recording.id,
        user.id,
        has_file,
        clientUploadId,
        _connected_database_name or "",
    )

    database_tx_id: Optional[int] = None
    if not is_sqlite:
        try:
            tx_value = db.execute(text("SELECT txid_current()")).scalar()
            database_tx_id = int(tx_value) if tx_value is not None else None
        except Exception:
            database_tx_id = None

    # Filtered track → recording_gps_points; raw track → recording_gps_points_raw
    _persist_gps_points_from_json(db, recording.id, gpsTrackJson, RecordingGpsPoint)
    _persist_gps_points_from_json(db, recording.id, gpsTrackRawJson, RecordingGpsPointRaw)

    if imuTrackJson:
        try:
            imu_samples = parse_imu_track(imuTrackJson)
            if imu_samples:
                imu_rows = [{"recording_id": recording.id, **s} for s in imu_samples]
                db.execute(insert(RecordingImuSample), imu_rows)
                db.commit()
        except Exception:
            # Keep upload successful even if imu parsing fails.
            db.rollback()

    return UploadResponse(
        recordingId=recording.id,
        remotePath=recording.remote_path,
        uploadedAt=recording.uploaded_at.isoformat(),
        clientUploadId=clientUploadId,
        databaseEngine="sqlite" if is_sqlite else "postgres",
        connectedDatabaseName=_connected_database_name,
        databaseTxId=database_tx_id,
    )


@app.get("/recordings/verify-upload", response_model=VerifyUploadResponse)
def verify_upload(
    recording_id: Optional[int] = None,
    client_upload_id: Optional[str] = None,
    token: Optional[str] = None,
    credentials: Optional[HTTPAuthorizationCredentials] = Depends(auth_scheme),
    db: Session = Depends(db_session),
):
    chosen_token = (token or "").strip()
    if not chosen_token and credentials:
        chosen_token = credentials.credentials
    user = get_user_from_token(chosen_token, db)

    if recording_id is None and not (client_upload_id or "").strip():
        raise HTTPException(status_code=400, detail="recording_id or client_upload_id is required")

    query = db.query(Recording).filter(Recording.user_id == user.id)
    if recording_id is not None:
        query = query.filter(Recording.id == recording_id)
    if (client_upload_id or "").strip():
        query = query.filter(Recording.client_upload_id == client_upload_id.strip())
    row = query.order_by(Recording.uploaded_at.desc()).first()

    matches_expected = (_connected_database_name == EXPECTED_DATABASE_NAME) if EXPECTED_DATABASE_NAME else True
    if row is None:
        return VerifyUploadResponse(
            found=False,
            databaseEngine="sqlite" if is_sqlite else "postgres",
            connectedDatabaseName=_connected_database_name,
            expectedDatabaseName=EXPECTED_DATABASE_NAME or None,
            databaseNameMatchesExpected=matches_expected,
        )

    return VerifyUploadResponse(
        found=True,
        recordingId=row.id,
        userId=row.user_id,
        clientUploadId=row.client_upload_id,
        uploadedAt=row.uploaded_at.isoformat(),
        databaseEngine="sqlite" if is_sqlite else "postgres",
        connectedDatabaseName=_connected_database_name,
        expectedDatabaseName=EXPECTED_DATABASE_NAME or None,
        databaseNameMatchesExpected=matches_expected,
    )


@app.get("/recordings/for-processing", response_model=list[ProcessingRecording])
def recordings_for_processing(
    request: Request,
    recent_limit: int = 50,
    recent_minutes: Optional[int] = None,
    _ok: bool = Depends(require_processing_api_key),
    db: Session = Depends(db_session),
):
    if recent_limit < 1 or recent_limit > 500:
        raise HTTPException(status_code=400, detail="recent_limit must be between 1 and 500")

    base_query = db.query(Recording).filter(
        or_(Recording.camera_file_name.isnot(None), Recording.camera_file_path.isnot(None))
    )

    requested = _parse_camera_file_names_query(request)
    if requested:
        # Explicit camera file names (repeated query keys and/or comma-separated).
        variants = _expand_requested_camera_variants(requested)
        if not variants:
            raise HTTPException(status_code=400, detail="camera_file_names is required")

        lowered = sorted({v.lower() for v in variants})
        name_match = or_(
            Recording.camera_file_name.in_(sorted(variants)),
            func.lower(Recording.camera_file_name).in_(lowered),
        )
        path_needles = sorted(variants)
        path_match = or_(*[_sql_path_contains_literal(n) for n in path_needles]) if path_needles else None
        broad = or_(name_match, path_match) if path_match is not None else name_match

        rows = base_query.filter(broad).order_by(Recording.uploaded_at.desc()).all()
        rows = [r for r in rows if _recording_matches_camera_variants(r, variants)]
        seen_ids: set[int] = set()
        deduped: list[Recording] = []
        for r in rows:
            if r.id not in seen_ids:
                seen_ids.add(r.id)
                deduped.append(r)
        rows = deduped
    else:
        # New mode: fetch most recently uploaded rows with optional time window.
        query = base_query
        if recent_minutes is not None:
            if recent_minutes < 1:
                raise HTTPException(status_code=400, detail="recent_minutes must be >= 1")
            cutoff = datetime.now(UTC) - timedelta(minutes=recent_minutes)
            query = query.filter(Recording.uploaded_at >= cutoff)

        rows = query.order_by(Recording.uploaded_at.desc()).limit(recent_limit).all()

    rows = _dedupe_recordings_keep_first_per_camera(rows)

    if not rows:
        raise HTTPException(status_code=404, detail="No recordings found")

    return [
        ProcessingRecording(
            recordingId=r.id,
            userId=r.user_id,
            surveyorName=r.surveyor_name,
            areaName=r.area_name,
            district=r.district,
            pinCode=r.pin_code,
            state=r.state,
            capturedAt=r.captured_at.isoformat(),
            uploadedAt=r.uploaded_at.isoformat(),
            remotePath=r.remote_path,
            hasFile=bool(r.has_file),
            recordingLogicalName=r.recording_logical_name,
            cameraFileName=r.camera_file_name,
            cameraFilePath=r.camera_file_path,
            gpsLatitude=r.gps_latitude,
            gpsLongitude=r.gps_longitude,
            gpsTrackJson=r.gps_track_json,
            gpsTrackRawJson=r.gps_track_raw_json,
            imuTrackJson=r.imu_track_json,
            imuSummaryJson=r.imu_summary_json,
        )
        for r in rows
    ]
