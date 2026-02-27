# Survey 360 Backend

FastAPI server for authentication and recording uploads.

## Run

```bash
cd backend
python3 -m venv .venv
source .venv/bin/activate
pip install -r requirements.txt
uvicorn app:app --host 0.0.0.0 --port 8000 --reload
```

## Storage + DB

- SQLite DB: `backend/survey360.db`
- Video/metadata storage: `backend/storage/`

## Android connection

The Android app is configured to use `http://10.0.2.2:8000/` by default (`NetworkModule.kt`), which maps emulator -> host machine.
