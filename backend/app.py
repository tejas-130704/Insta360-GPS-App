import hashlib
import json
import os
from contextlib import asynccontextmanager
from datetime import datetime, timedelta, timezone
from pathlib import Path
from typing import Any, Optional

import bcrypt
from fastapi import Depends, FastAPI, Header, HTTPException, Request, UploadFile
from fastapi.middleware.cors import CORSMiddleware
from fastapi.security import HTTPAuthorizationCredentials, HTTPBearer
from fastapi.responses import JSONResponse
from jose import JWTError, jwt
from jose.exceptions import ExpiredSignatureError
from fastapi.exceptions import RequestValidationError
from pydantic import BaseModel, ConfigDict, EmailStr
from sqlalchemy import BigInteger, Boolean, DateTime, Float, ForeignKey, Integer, String, Text, create_engine, text
from sqlalchemy.orm import DeclarativeBase, Mapped, Session, mapped_column, relationship, sessionmaker


UTC = timezone.utc
SECRET_KEY = os.getenv("SECRET_KEY", "change-me-in-production")
ALGORITHM = "HS256"
TOKEN_EXPIRE_HOURS = int(os.getenv("TOKEN_EXPIRE_HOURS", "48"))
CORS_ORIGINS = os.getenv("CORS_ORIGINS", "*")
DATABASE_URL = os.getenv("DATABASE_URL", f"sqlite:///{Path(__file__).resolve().parent / 'survey360.db'}")
STORE_METADATA_FILES = os.getenv("STORE_METADATA_FILES", "true").lower() == "true"
PROCESSING_API_KEY = os.getenv("PROCESSING_API_KEY", "")
MAX_MULTIPART_PART_SIZE_MB = int(os.getenv("MAX_MULTIPART_PART_SIZE_MB", "128"))
MAX_MULTIPART_PART_SIZE_BYTES = MAX_MULTIPART_PART_SIZE_MB * 1024 * 1024

BASE_DIR = Path(__file__).resolve().parent
STORAGE_DIR = BASE_DIR / "storage"
STORAGE_DIR.mkdir(parents=True, exist_ok=True)

is_sqlite = DATABASE_URL.startswith("sqlite")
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
    imu_track_json: Mapped[Optional[str]] = mapped_column(Text, nullable=True)
    imu_summary_json: Mapped[Optional[str]] = mapped_column(Text, nullable=True)
    user: Mapped[User] = relationship(back_populates="recordings")


class RecordingGpsPoint(Base):
    __tablename__ = "recording_gps_points"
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


def _init_db():
    import logging
    import time

    global _db_ready
    for attempt in range(5):
        try:
            Base.metadata.create_all(bind=engine)
            _ensure_runtime_schema()
            _db_ready = True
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
                    ADD COLUMN IF NOT EXISTS imu_summary_json TEXT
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
    try:
        db.execute(text("SELECT 1"))
    except Exception:
        db_ok = False
    return {
        "status": "ok" if (db_ok and _db_ready) else "degraded",
        "service": "survey360-backend",
        "database": "ok" if db_ok else "unreachable",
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
    imuTrackJson = get_optional("imuTrackJson")
    imuSummaryJson = get_optional("imuSummaryJson")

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
        data = await file.read()
        file_saved_path.write_bytes(data)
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
                    "gpsTrackJson": gpsTrackJson,
                    "imuTrackJson": imuTrackJson,
                    "imuSummaryJson": imuSummaryJson,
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
        imu_track_json=imuTrackJson,
        imu_summary_json=imuSummaryJson,
    )
    db.add(recording)
    db.commit()
    db.refresh(recording)

    if gpsTrackJson:
        try:
            points = json.loads(gpsTrackJson)
            if isinstance(points, list):
                for p in points:
                    if not isinstance(p, dict):
                        continue
                    lat = p.get("latitude")
                    lng = p.get("longitude")
                    ts = p.get("capturedAtEpochMs")
                    if lat is None or lng is None or ts is None:
                        continue
                    db.add(
                        RecordingGpsPoint(
                            recording_id=recording.id,
                            latitude=float(lat),
                            longitude=float(lng),
                            captured_at_epoch_ms=int(ts),
                        )
                    )
                db.commit()
        except Exception:
            # Keep upload successful even if gps track parsing fails.
            db.rollback()

    if imuTrackJson:
        try:
            imu_samples = parse_imu_track(imuTrackJson)
            for sample in imu_samples:
                db.add(
                    RecordingImuSample(
                        recording_id=recording.id,
                        source=sample["source"],
                        sensor_type=sample["sensor_type"],
                        x=sample["x"],
                        y=sample["y"],
                        z=sample["z"],
                        captured_at_epoch_ms=sample["captured_at_epoch_ms"],
                    )
                )
            db.commit()
        except Exception:
            # Keep upload successful even if imu parsing fails.
            db.rollback()

    return UploadResponse(
        recordingId=recording.id,
        remotePath=recording.remote_path,
        uploadedAt=recording.uploaded_at.isoformat(),
    )


@app.get("/recordings/for-processing", response_model=list[ProcessingRecording])
def recordings_for_processing(
    camera_file_names: str,
    _ok: bool = Depends(require_processing_api_key),
    db: Session = Depends(db_session),
):
    # Accept comma-separated list and allow optional ".insv" suffix.
    requested = [p.strip() for p in (camera_file_names or "").split(",") if p.strip()]
    if not requested:
        raise HTTPException(status_code=400, detail="camera_file_names is required")

    variants: set[str] = set()
    for r in requested:
        variants |= _camera_name_variants(r)
    if not variants:
        raise HTTPException(status_code=400, detail="camera_file_names is required")

    rows = (
        db.query(Recording)
        .filter(Recording.camera_file_name.isnot(None))
        .filter(Recording.camera_file_name.in_(sorted(variants)))
        .order_by(Recording.uploaded_at.desc())
        .all()
    )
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
            imuTrackJson=r.imu_track_json,
            imuSummaryJson=r.imu_summary_json,
        )
        for r in rows
    ]
