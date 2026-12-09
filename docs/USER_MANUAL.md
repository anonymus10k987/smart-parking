# User Manual — Smart City Online Parking and Management System

**Course:** Software Construction, BESE-30 (Fall 2026)  
**Application Entry Point:** `http://localhost:8080` (unified Spring Boot executable JAR serving both REST/WebSocket APIs, React SPA, and `/classic` Thymeleaf Java UI)

---

## 1. Prerequisites and Directory Layout

Install the following on the host machine:

| Tool | Required Version | Needed For |
|---|---|---|
| **Git** | — | Cloning the repository |
| **JDK** | **21 (LTS)** | Compiling and running the Spring Boot backend (`-ea` assertions enabled) |
| **Maven Wrapper** | **3.10.2** (Maven version) | Use the checked-in `backend/mvnw.cmd` to build Spring Boot 4.1.3 |
| **PostgreSQL** | **17 or 18** | Optional for production/`postgres` profile; **not required** for `demo` profile or tests |
| **Node.js / npm** | **22.12+ on 22.x or 24.x** | Optional for rebuilding, testing or serving `frontend/` locally |
| **Python / FFmpeg** | **Python 3.12 + FFmpeg** | Optional for local vision tests or generating the synthetic replay bundle. Real GPU inference can run in Google Colab. |

Open PowerShell in the parent directory where you want the checkout. The commands below use the repository root as their starting point unless a different directory is specified.

```powershell
git clone https://github.com/anonymus10k987/smart-parking.git
cd smart-parking
```

For the shortest setup, follow [the instructor quick start](../README.md#instructor-quick-start-windows-powershell).

---

## 2. Database Setup (Two Modes)

### Mode A: Zero-Install `demo` Profile (Recommended for Grading & Demo)

The `demo` Spring profile (`application-demo.properties`) runs an in-memory **H2 database in PostgreSQL compatibility mode** (`jdbc:h2:mem:parking;MODE=PostgreSQL`), applies Flyway migrations `V1__schema.sql` through `V3__decision_events.sql`, seeds 3 lots (`Saddar`, `Blue Area`, `F-7 Markaz` with 4 sections × 10 slots each), seeds deterministic 60-day closed session history (`Random(42L)`), seeds demo flagged plate `BAD999`, and creates one demo account per role. It needs no external database or Supabase credentials. Runtime database changes are lost when the application stops.

### Mode B: PostgreSQL 17 / 18 (`postgres` Profile)

1. Start PostgreSQL and create the database and role:
   ```sql
   CREATE USER parking WITH PASSWORD 'your_strong_password';
   CREATE DATABASE parking OWNER parking;
   ```
2. Export environment variables in PowerShell:
   ```powershell
   $env:DB_URL = "jdbc:postgresql://localhost:5432/parking"
   $env:DB_USER = "parking"
   $env:DB_PASSWORD = "your_strong_password"
   ```
3. Run with `--spring.profiles.active=postgres` (Flyway automatically creates all tables and reference lots/tariffs from `V1`–`V3`; demo user accounts are **not** seeded outside the `demo` profile).

---

## 3. Running Inside IntelliJ IDEA

1. Open **IntelliJ IDEA** → **File → Open** → select `backend/pom.xml` inside your checkout to open it as a Maven project.
2. Open **File → Project Structure → Project** and set **SDK** to **Java 21**.
3. Open **Run → Edit Configurations...**, select `SmartParkingApplication`:
   - **VM options:** `-ea` *(mandatory so `assert` invariants fire live)*
   - **Active profiles** (or Program arguments `--spring.profiles.active=demo`): `demo`
   - **Working directory:** the checkout's `backend/` directory
   - **Local-only demo:** add `--server.address=127.0.0.1` in **Program arguments**.
4. Click **Run**. Confirm the console logs:
   ```text
   JVM assertions (-ea) are ENABLED
   ```
5. Browse to [`http://localhost:8080`](http://localhost:8080).

---

## 4. Building & Running Outside the IDE (Command Line)

### Option 1: Unified Frontend + Backend Build (`build-all.ps1`)

From the repository root, install the locked frontend dependencies, return to the root and run the build script.

```powershell
cd frontend
npm ci
cd ..
.\build-all.ps1
```

This script executes three steps:
1. Builds `frontend/dist` (`tsc --noEmit && vite build`).
2. Copies `frontend/dist/*` into `backend/src/main/resources/static/`.
3. Runs `.\mvnw.cmd -B clean verify` in `backend/` (compiling, running all 103 tests with `-ea`, generating JaCoCo coverage, and packaging the executable JAR).

Launch the single unified JAR with `-ea`:

```powershell
java -ea -jar backend\target\smart-parking-0.0.1-SNAPSHOT.jar --spring.profiles.active=demo --server.address=127.0.0.1
```

### Option 2: Backend JAR Only (Pre-built Static Assets Already Embedded)

From the repository root, enter `backend/`. The committed React assets are included in the JAR.

```powershell
cd backend
.\mvnw.cmd -B clean verify
java -ea -jar target\smart-parking-0.0.1-SNAPSHOT.jar --spring.profiles.active=demo --server.address=127.0.0.1
```

Alternatively, from `backend/`, launch directly via Maven.

```powershell
.\mvnw.cmd spring-boot:run "-Dspring-boot.run.profiles=demo" "-Dspring-boot.run.arguments=--server.address=127.0.0.1"
```

*(Note: `spring-boot-maven-plugin` in `pom.xml` already sets `<jvmArguments>-ea</jvmArguments>`.)*

### Option 3: Frontend Hot-Reload Development Mode

1. Start the backend on port `8080` (`demo` profile).
2. Open another terminal at the repository root.
   ```powershell
   cd frontend
   npm ci
   npm run dev
   ```
3. Open the Vite URL (default `http://localhost:5173`); `vite.config.ts` proxies `/api`, `/ws`, `/media`, and `/classic` to `http://localhost:8080`.

### Startup Health Check

Open [`http://localhost:8080/api/health`](http://localhost:8080/api/health) and verify:

```json
{
  "status": "UP",
  "assertionsEnabled": true,
  "visionMode": "simulated",
  "activeProfiles": ["demo"]
}
```

---

## 5. Accounts, Navigation & UI Shells

### Demo Accounts (`demo` Profile Only)

| Role | Email | Password | Primary Screens |
|---|---|---|---|
| `DRIVER` | `driver@smartparking.local` | `Driver123!` | `/`, `/book/:lotId`, `/my/bookings`, `/my/sessions`, `/receipt/:no` |
| `GUARD` | `guard@smartparking.local` | `Guard123!` | `/guard`, `/display/:gateId`, `/monitor/:lotId` |
| `ADMIN` | `admin@smartparking.local` | `Admin123!` | `/admin`, `/admin/alerts`, `/admin/reports`, `/admin/setup`, `/vision`, `/monitor/:lotId` |

Drivers can also self-register at `/register` (`POST /api/auth/register`).

### Pure-Java Thymeleaf UI Copy (`/classic`)

Every core workflow also has a server-rendered Thymeleaf interface under `/classic` calling the exact same Spring services:
- `/classic/login` — Form login (`username`, `password`, CSRF `_csrf`)
- `/classic` — Role-aware Java UI home
- `/classic/guard` — Gate entry/exit simulation, manual plate/QR entry, wrong-slot relocation, alert ack
- `/classic/monitor` — Live lot slot grid, slot observation tester, and "Why?" decision explanation
- `/classic/display` — Entrance guidance display
- `/classic/book` — Driver availability check, advance booking, cancellation, simulated payment
- `/classic/receipts/{no}` — Printable server-rendered receipt
- `/classic/admin` — KPIs, `Simulated history` badge, section utilisation, alerts, CSV export link
- `/classic/vision` — Vision job creation, clip upload, `results_*.zip` import, and replay controls

---

## 6. Vision Lab & Google Colab Workflow (Step-by-Step)

You can generate a synthetic replay bundle locally for offline playback or process new footage in Google Colab.

### Quick Offline Demo (Using `data/results_7f3c2a_demo.zip`)

The synthetic clips and ZIP are generated files. For a fresh checkout, run the following from the repository root with Python 3.12 and FFmpeg available. This uses the canonical fixture and requires no AI models.

```powershell
py -3.12 -m venv inference\.venv
.\inference\.venv\Scripts\python.exe -m pip install -r inference\local_api\requirements.txt
.\inference\.venv\Scripts\python.exe inference\build_demo_bundle.py
```

1. Sign in as **Admin** (`admin@smartparking.local`) and open **Vision Lab** (`/vision`).
2. **Step 1 (Footage):** Create job with lot `Saddar` (`lotId=1`) and key `7f3c2a`. Upload clips from `data/clips/synthetic/` inside the checkout.
   - `entry_01.mp4` (`clipKey: entry_01`, `kind: ENTRY`, `scenarioStart`: e.g. `16:30` PKT)
   - `lot_01.mp4` (`clipKey: lot_01`, `kind: LOT`, `scenarioStart`: `16:31` PKT)
   - `exit_01.mp4` (`clipKey: exit_01`, `kind: EXIT`, `scenarioStart`: `18:30` PKT — produces the **Rs 130** peak tariff stay!)
3. **Step 2 (Slots):** Select `lot_01`, click 4 corners around `S1-02` and `S1-07`, and save.
4. **Step 3 (Process in Colab):** Click **Download `job_7f3c2a.zip`** (moves job to `EXPORTED`).
5. **Step 4 (Import & Play):** Upload `data/results_7f3c2a_demo.zip` from the checkout, inspect the validation report (`status: READY`, `5` plate reads, `2` fingerprints, `10` occupancy rows), and click **Open in Live Monitor**.
6. In **Live Monitor** (`/monitor/1?runId=...`), observe the synchronized gate/parking H.264 videos, live SVG slot polygon outlines, `What just happened` feed, and click any event to open the **"Why?"** decision explanation drawer.

### Running Real Inference in Google Colab

1. Open [`inference/colab/vision_batch.ipynb`](../inference/colab/vision_batch.ipynb) from the checkout in Google Colab.
2. Select **Runtime → Change runtime type → T4 GPU**.
3. Run Cell 2 (`%pip install -q rfdetr==1.13.0 paddleocr==3.8.0 ...`). *(Restart runtime if prompted, then continue from Cell 3.)*
4. Upload `job_<id>.zip` in Cell 3, run Cells 4–6 (verify detections on the quick-check preview frame), run Cell 7 (`run_job`) and Cell 8 (summary / optional `truth.csv`), and download `results_<id>.zip` in Cell 9.
5. Import `results_<id>.zip` back in Vision Lab Step 4.

---

## 7. Running Tests & Regenerating Concept Index

Start each command block from the repository root.

### Java Backend Tests + JaCoCo Report (`-ea` Enabled)

```powershell
cd backend
.\mvnw.cmd -B clean verify
cd ..
```
- Test reports: `backend/target/surefire-reports/`
- JaCoCo HTML report: `backend/target/site/jacoco/index.html`

### Regenerate `docs/JAVA_CONCEPTS.md`

```powershell
cd backend
.\mvnw.cmd -q compile
java -cp target\classes pk.edu.nust.mcs.parking.tools.ConceptIndexer
cd ..
```

### Frontend Tests & TypeScript Check

```powershell
cd frontend
npm ci
npm test
npm run build
cd ..
```

### Python Vision Core Tests

See [Individual Tests and Tools](../README.md#individual-tests-and-tools) for the Python virtual environment, test dependencies and commands.

---

## 8. Troubleshooting

| Symptom | Cause | Fix |
|---|---|---|
| `mvnw.cmd` fails on a path containing `&` | Windows command wrapper encounters a special character in the cache path | Set `MAVEN_USER_HOME` in the current PowerShell session to a writable cache directory whose path avoids `&`. |
| Vision fixture checksum or generated concept index comparison fails on Windows | Git converted LF to CRLF in an older checkout | Follow [Windows Line Endings](../README.md#windows-line-endings) to diagnose and repair the protected files after checking for local edits. |
| `assertionsEnabled: false` in `/api/health`; `TC-30` fails outside Maven | JVM started without `-ea` | Add `-ea` to IntelliJ VM options or run `java -ea -jar ...`. |
| `Web server failed to start. Port 8080 was already in use.` | Another Spring Boot instance is running | Stop the existing Java process or pass `--server.port=8081`. |
| `Connection refused` on startup (`postgres` profile) | PostgreSQL not running or missing `DB_URL`/`DB_PASSWORD` | Start PostgreSQL service and verify env vars, or switch to `--spring.profiles.active=demo` for H2 mode. |
| Unsupported JDK error (`class file version 65.0`) | Running Java 17 or older instead of JDK 21 | Verify `java -version` shows `21.x` and set IntelliJ Project SDK to 21. |
| Browser `<video>` shows blank frame during clip preview | Phone video uses HEVC/AVI/mp4v instead of H.264 (`yuv420p`) | Convert source clips to H.264 (`"Most compatible"` on phone) or rely on Colab's `to_browser_mp4` output in `video/*.mp4`. |
| Demo data cluttered from earlier tests | Prior demo sessions/alerts remain in H2 memory | Sign in as Admin, open `/admin`, and click **Reset Demo Data** (or call `POST /api/demo/reset`). |
