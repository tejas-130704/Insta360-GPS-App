# Run GPS filter script on Google Cloud SQL

Follow these steps in order. You will use **two terminals**: one for the Cloud SQL Auth Proxy, one for the script.

---

## Step 1: Install Cloud SQL Auth Proxy (one-time)

Open a terminal and run **one** of these, depending on your machine:

**Linux 64-bit:**
```bash
curl -o cloud-sql-proxy https://storage.googleapis.com/cloud-sql-connectors/cloud-sql-proxy/v2.21.1/cloud-sql-proxy.linux.amd64
chmod +x cloud-sql-proxy
```

**macOS Intel:**
```bash
curl -o cloud-sql-proxy https://storage.googleapis.com/cloud-sql-connectors/cloud-sql-proxy/v2.21.1/cloud-sql-proxy.darwin.amd64
chmod +x cloud-sql-proxy
```

**macOS Apple Silicon (M1/M2/M3):**
```bash
curl -o cloud-sql-proxy https://storage.googleapis.com/cloud-sql-connectors/cloud-sql-proxy/v2.21.1/cloud-sql-proxy.darwin.arm64
chmod +x cloud-sql-proxy
```

You can run this from any directory (e.g. your home or `~/bin`). Remember where you put `cloud-sql-proxy`; you will use it in Step 4.

---

## Step 2: Log in to Google Cloud (one-time per machine)

In the same terminal (or any terminal):

```bash
gcloud auth application-default login
```

A browser window will open. Sign in with the Google account that has access to project **survey360-488820**. When it says “Credentials saved”, you can close the browser and return to the terminal.

---

## Step 3: Set your project and confirm instance name

```bash
gcloud config set project survey360-488820
gcloud sql instances describe survey360-sql --format='value(connectionName)'
```

You should see: `survey360-488820:asia-south1:survey360-sql`. If you see an error, fix the project or instance name.

---

## Step 4: Start the Cloud SQL Auth Proxy (Terminal 1)

**Open a new terminal (Terminal 1).** Go to the folder where `cloud-sql-proxy` is (from Step 1), then run:

```bash
./cloud-sql-proxy --port 5432 survey360-488820:asia-south1:survey360-sql
```

You should see something like:
```text
Listening on 127.0.0.1:5432 for survey360-488820:asia-south1:survey360-sql
```

**Leave this terminal open and do not close it.** The proxy must keep running while you run the script.

---

## Step 5: Run the GPS filter script (Terminal 2)

**Open a second terminal (Terminal 2).** Run these commands one by one.

**5a. Go to the backend folder and activate the Python environment:**
```bash
cd /home/s2p/survey360/backend
source .venv/bin/activate
```

**5b. Set the database URL.**

Use your real Cloud SQL **user** and **password**. If the password contains `@` or `#`, replace them with `%40` and `%23` in the URL.

Example (replace `YOUR_PASSWORD` with your actual password, and encode `@` → `%40`, `#` → `%23` if needed):
```bash
export DATABASE_URL="postgresql+psycopg://s2p_robotics:YOUR_PASSWORD@127.0.0.1:5432/survey360"
```

If your password is `Av@dha#2021`, use:
```bash
export DATABASE_URL="postgresql+psycopg://s2p_robotics:Av%40dha%232021@127.0.0.1:5432/survey360"
```

**5c. Preview what the script would change (no writes):**
```bash
DRY_RUN=1 python scripts/filter_gps_spikes.py
```

You should see output like:
```text
GPS spike filter script
  MAX_SPEED_KMH=150.0, MEDIAN_WINDOW=5, DRY_RUN=True
Found N recording(s) with GPS points.
  Recording 123: 50 -> 48 points
...
DRY_RUN: would update N recording(s).
```

**5d. Apply the changes:**
```bash
python scripts/filter_gps_spikes.py
```

You should see:
```text
GPS spike filter script
  ...
Committed updates for N recording(s).
```

---

## Step 6: Stop the proxy (Terminal 1)

When the script has finished, go back to **Terminal 1** and press **Ctrl+C** to stop the Cloud SQL Auth Proxy.

---

## Quick reference

| Step | Terminal | Command |
|------|----------|--------|
| 1 | Any | Download `cloud-sql-proxy` (see Step 1 above) |
| 2 | Any | `gcloud auth application-default login` |
| 3 | Any | `gcloud config set project survey360-488820` and describe instance |
| 4 | **Terminal 1** | `./cloud-sql-proxy --port 5432 survey360-488820:asia-south1:survey360-sql` (leave running) |
| 5 | **Terminal 2** | `cd backend`, `source .venv/bin/activate`, set `DATABASE_URL`, run script (DRY_RUN first, then for real) |
| 6 | Terminal 1 | Ctrl+C to stop proxy |

---

## Troubleshooting

- **“Connection refused” or script cannot connect**  
  Make sure the proxy is still running in Terminal 1 and listening on port 5432. No other app (e.g. local PostgreSQL) should be using port 5432.

- **“Authentication failed” or “password authentication failed”**  
  Check the database user and password. Ensure special characters in the password are percent-encoded in `DATABASE_URL` (`@` → `%40`, `#` → `%23`).

- **“Permission denied” or “403” when starting the proxy**  
  Run Step 2 again (`gcloud auth application-default login`) and ensure your account has the **Cloud SQL Client** role (or equivalent) on the instance.

- **“cloud-sql-proxy: command not found”**  
  Use the full path to the binary, e.g. `~/cloud-sql-proxy` or `./cloud-sql-proxy` from the directory where you downloaded it.
