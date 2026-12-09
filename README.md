# Smart City Online Parking and Management System

> **Course:** Software Construction (BESE-30, Fall 2026) — NUST MCS  
> **Quick Mental Model for Agents & Developers:** **Python / Google Colab is the "eyes", and Java is the "brain".**  
> Pretrained vision models run outside the JVM (offline in Google Colab T4 GPU via `Schema v1` ZIP bundles, or optionally via a sidecar FastAPI server) and emit raw perception artifacts only. Every parking rule, concurrency lock, debouncer, normalization heuristic, tariff formula, state machine, security check, and audit log lives inside the Spring Boot Java 21 backend.

---

## Table of Contents
1. [System Overview & Core Philosophy](#1-system-overview--core-philosophy)
2. [Repository Layout](#2-repository-layout)
3. [Architecture & Layer Boundaries](#3-architecture--layer-boundaries)
4. [End-to-End Functional Workflows (F1–F5 & Replay)](#4-end-to-end-functional-workflows-f1f5--replay)
5. [Computer Vision & Google Colab Pipeline (Schema v1)](#5-computer-vision--google-colab-pipeline-schema-v1)
6. [Database Schema, Profiles & Seeded Data](#6-database-schema-profiles--seeded-data)
7. [API, WebSocket & Dual-UI Reference](#7-api-websocket--dual-ui-reference)
8. [Software Construction (SC) Practices & Assertions (`-ea`)](#8-software-construction-sc-practices--assertions--ea)
9. [Build, Run & Test](#9-build-run--test) · [Instructor Quick Start](#instructor-quick-start-windows-powershell)
10. [Documentation Index](#10-documentation-index)

---

## 1. System Overview & Core Philosophy

The system models a unified **Smart City Multi-Lot Parking & Management Platform** served as a single Spring Boot 4.1.3 executable JAR (`http://localhost:8080`) that hosts:
1. **Pure Java Domain & Spring Boot REST + STOMP WebSocket API** (`/api/**`, `/ws/**`, `/media/**`).
2. **React 19 + TypeScript SPA** (`frontend/`, compiled into `backend/src/main/resources/static/`).
3. **Pure-Java Thymeleaf SSR Mirror UI** (`/classic/**`, sharing the exact same `application.*` services and Spring Security session).
4. **Offline GPU Batch Vision & Replay Lab** (`inference/colab/vision_batch.ipynb`, `data/`, and Java `ReplayEngine` driven by a virtualized `ScenarioClock`).

### Architectural Rules (Must Preserve When Modifying Code)
- **Zero business logic in Python or React:** Colab (`vision_core.py`) outputs raw detections, OCR candidates, normalized embeddings, polygon overlaps, and H.264 browser MP4s. It has no database connection and computes no fees, slot assignments, or alerts.
- **Zero framework coupling in `domain.*`:** Package `pk.edu.nust.mcs.parking.domain.*` contains pure Java 21 code with **no Spring, JPA, Jackson, or Jakarta Persistence imports**. Persistence mapping stays inside `infrastructure.persistence`.
- **Fail loudly on internal bugs (`-ea`), cleanly on external inputs:** Public APIs validate inputs with exceptions mapped to RFC 9457 `ProblemDetail` JSON (`GlobalExceptionHandler`), while internal representation invariants (`checkRep()`) and postconditions use Java `assert` running with `-ea` enabled.

---

## 2. Repository Layout

```text
smart-parking/
├── build-all.ps1                         # Unified build: Vite build -> copy static -> mvnw clean verify
├── README.md                             # This file
├── backend/                              # Spring Boot 4.1.3 + Java 21 Maven project
│   ├── pom.xml                           # Enforces -ea in surefire & spring-boot:run, JaCoCo verification
│   ├── mvnw.cmd                          # Maven Wrapper for Windows
│   └── src/
│       ├── main/java/pk/edu/nust/mcs/parking/
│       │   ├── SmartParkingApplication.java  # Logs whether JVM -ea assertions are active
│       │   ├── domain/                   # Pure Java 21 ADTs, rules, contracts (SC:* tagged)
│       │   ├── application/              # Use-case orchestration, ports, ScenarioClock, ReplayEngine
│       │   ├── infrastructure/           # JPA entities/repos, Flyway, STOMP, Vision ZIP/Media, Security, Seeders
│       │   ├── web/                      # REST controllers, ClassicJavaUiController, SpaForwardController
│       │   └── tools/ConceptIndexer.java # Generates docs/JAVA_CONCEPTS.md from // SC:<TAG> markers
│       ├── main/resources/
│       │   ├── application*.properties   # default (postgres), demo (H2 PostgreSQL mode), postgres
│       │   ├── db/migration/             # Flyway V1__schema.sql, V2__reference_data.sql, V3__decision_events.sql
│       │   ├── static/                   # Compiled React frontend bundle (served at /)
│       │   └── templates/                # 9 Thymeleaf HTML templates for /classic/**
│       └── test/                         # 103 JUnit + Spring Boot integration & concurrency tests
├── frontend/                             # React 19 + Vite + TypeScript + Vitest + Leaflet
│   └── src/
│       ├── App.tsx                       # Role-guarded SPA routes
│       ├── api/{client.ts, ws.ts}        # Typed REST client (CSRF/ProblemDetail) + STOMP client
│       ├── pages/                        # 16 route pages (Guard, Display, Monitor, Vision Lab, Admin, Driver)
│       └── test/                         # 5 Vitest files (20 tests)
├── inference/                            # Python 3.12 perception core, Colab notebook & optional HTTP sidecar
│   ├── colab/vision_batch.ipynb          # 9-cell Google Colab T4 GPU pipeline (Schema v1)
│   ├── colab/vision_core.py              # Shared pure-Python vision & ZIP validation core
│   ├── local_api/app.py                  # Optional FastAPI sidecar (for parking.vision.mode=http)
│   ├── evaluate_accuracy.py              # Re-ID threshold sweep & OCR calibration benchmark runner
│   ├── build_demo_bundle.py              # Builds deterministic offline data/results_7f3c2a_demo.zip
│   └── tests/test_vision_core.py         # 11 pytest unit tests
├── data/                                 # Local datasets, models and generated output (not tracked)
│   ├── clips/synthetic/                  # 3-clip offline scenario (entry_01, lot_01, exit_01 + truth.csv)
│   ├── clips/public/agh/                 # Real Polish CCTV clips (agh_src1, agh_src4 + truth.csv + attribution)
│   ├── models/reid.onnx                  # OpenVINO vehicle-reid-0001 ONNX model weights
│   └── results_7f3c2a_demo.zip           # Ready-to-import Schema v1 demo bundle
└── docs/
    ├── API_CONTRACT.md                   # Exact REST payloads, HTTP codes, STOMP topics & /classic routes
    ├── USE_CASES.md                      # Functional specs F1–F5 & state rules
    ├── contracts/vision_schema_v1.md     # job_<id>.zip & results_<id>.zip strict contract
    ├── JAVA_CONCEPTS.md                  # Auto-generated index of all 30 SC tags (223 occurrences)
    ├── VISION_ACCURACY.md                # OCR, 3-frame debounce & Re-ID threshold calibration report
    ├── TEST_CASES.md                     # TC-01..41 traceability matrix
    ├── USER_MANUAL.md                    # Operator setup, accounts & Vision Lab walkthrough
    ├── TEAM_STUDY_AND_VIVA_GUIDE.pdf     # Plain-English PDF study & viva guide
    ├── PHASE2_DESIGN_REPORT.{md,docx}    # Design report
    ├── PHASE3_IMPLEMENTATION_REPORT.{md,docx} # Implementation & verification report
    ├── uml/                              # 14 PlantUML sources + rendered PNGs (01..14)
    └── screenshots/                      # 24 live headless-Chrome screenshots of the running app
```

---

## 3. Architecture & Layer Boundaries

### Package Responsibilities (`backend/src/main/java/pk/edu/nust/mcs/parking/`)

| Layer | Package(s) | Key Types | Notes |
|---|---|---|---|
| **Domain** | `domain.money`, `domain.plate`, `domain.tariff`, `domain.session`, `domain.slot`, `domain.booking`, `domain.occupancy`, `domain.vision`, `domain.analytics`, `domain.alert`, `domain.event`, `domain.error`, `domain.user`, `domain.util` | `Money`, `PlateNumber`, `PlateFormat`, `PlateNormalizer`, `PlateMatcher`, `ValidPlate`, `TariffPolicy` (`HourlyTariff`, `FlatTariff`, `PeakTariff`), `ParkingSession`, `SessionStatus`, `NearestSlotAllocator`, `OccupancyDebouncer`, `RelocationResolver`, `VehicleFingerprint`, `VehicleMatcher`, `OccupancyForecaster`, `HeatmapBuilder`, `CsvFormulaSanitizer`, `EventLog`, `TruthCsvReader` | **Zero Spring/JPA imports.** Enforces ADTs, `AF`/`RI`, `checkRep()`, preconditions, sealed algebraic types, and checked vs. unchecked exceptions. Line coverage: **93.82%** (`911/971`). |
| **Application** | `application`, `application.port`, `application.auth`, `application.replay`, `application.vision` | `EntryService`, `ExitService`, `BookingService`, `BillingService`, `SlotService`, `AlertService`, `AnalyticsService`, `ReportService`, `ExplanationService`, `LotQueryService`, `ReplayEngine`, `ScenarioClock`, `ReplayContext`, `VisionJobService`, `VisionImportService` | Coordinates DB transactions (`TransactionTemplate` / `@Transactional`), calls external recognition **outside** DB transactions, publishes events via `EventPublisher`, and swaps wall time for replay time via `ScenarioClock extends Clock`. |
| **Ports** | `application.port` | `PlateRecognizer`, `CapturedFrame`, `RecognizedRead`, `PaymentGateway`, `EventPublisher` | Hexagonal output ports decoupling app services from HTTP, simulation, replay, QR generation, and STOMP. |
| **Infrastructure** | `infrastructure.{persistence, inference, messaging, payment, qr, security, seed, vision}` | `PersistenceMapper`, `SlotRepository` (`PESSIMISTIC_WRITE`), `SimulatedPlateRecognizer`, `HttpPlateRecognizer`, `ReplayPlateRecognizer`, `StompEventPublisher`, `StompSubscriptionSecurityInterceptor`, `SecurityConfig`, `ResultsArchive`, `JobPackager`, `JsonLinesReader`, `MediaStore`, `DemoAccountSeeder`, `DemoDataSeeder` | Translates between pure domain objects and JPA entities; validates ZIP safety; manages CSRF, BCrypt passwords, and role-checked STOMP topics. |
| **Web / UI** | `web`, `web.dto` | `GateController`, `BookingController`, `BillingController`, `SlotController`, `AlertController`, `AnalyticsController`, `ReportController`, `AdminCrudController`, `VisionController`, `ReplayController`, `MediaController`, `ExplanationController`, `ClassicJavaUiController`, `GlobalExceptionHandler`, `SpaForwardController` | Dual HTTP interface: REST JSON APIs for React SPA + Thymeleaf controllers at `/classic` + SPA history-fallback routing. |

---

## 4. End-to-End Functional Workflows (F1–F5 & Replay)

### F1: Automated Gate Entry, Normalization, Blacklist Check & Concurrent Slot Allocation
1. A gate request enters via `POST /api/gates/{gateId}/entry` (`EntryService.enter(String, CapturedFrame)`) or manual guard fallback `POST /api/gates/{gateId}/entry/manual` (`EntryService.enter(String, PlateNumber)`).
2. **Outside any DB transaction:** `PlateRecognizer.recognize(frame)` returns candidate reads. If the recognizer fails (`PlateRecognitionException`, checked exception), `GateController` / `EntryService` triggers manual/QR ticket fallback instead of stalling DB connections.
3. **Voting & Confidence Gating:** Multiple frame reads are aggregated by `PlateVoter`. Reads `< 0.80` confidence are routed to the **Guard Work Queue** (`LOW_CONFIDENCE` / fallback) rather than blindly opening the gate.
4. **Normalization:** `PlateNormalizer.normalize(plate, lot.plateFormat)` strips separators/uppercases (`"ABC-123" -> "ABC123"`). Only if the stripped text fails the lot's regex (`PlateFormat`: `PAKISTAN`, `BRAZIL`, `POLAND`, `ANY`) does it attempt positional OCR confusion fixes (`O/0`, `I/1`, `B/8`, `S/5`, `Z/2`).
5. **Flagged Plate Check:** Checks `flagged_plate`; flagged entries emit a `HIGH`-severity `FLAGGED_PLATE` alert (blocking/flagging per record).
6. **Advance Booking Match vs. Walk-In Lock:**
   - If the normalized plate matches a `CONFIRMED` booking within its arrival grace window, that reserved slot is checked in (`BookingStatus.CHECKED_IN`).
   - Otherwise, `SlotRepository.findByLotIdAndStatusForUpdate(lotId, SlotStatus.AVAILABLE)` acquires a database `@Lock(LockModeType.PESSIMISTIC_WRITE)` row lock and picks via `NearestSlotAllocator` (`distanceRank ASC, id ASC`), preventing race conditions between concurrent gates.
7. **State & Broadcast:** Creates `ParkingSession(ACTIVE)`, marks slot `OCCUPIED`, generates QR ticket PNG (`/api/gates/tickets/{code}/qr.png`), writes a `decision_event`, and publishes updates to `/topic/lots/{lotId}/slots` and `/topic/gates/{gateId}/display`.

### F2: Overhead Slot Tracking, 3-Frame Debounce & Appearance Re-ID (`WRONG_SLOT` / `ASK_GUARD`)
1. Overhead slot state updates arrive via `POST /api/slots/{id}/observations` (`SlotService`) or `ReplayEngine` frame ticks.
2. **Flicker Suppression:** `OccupancyDebouncer` is synchronized per slot and requires **3 consecutive consistent observations** before flipping a slot between `EMPTY` and `OCCUPIED` (`Optional<SlotTransition>`).
3. **Wrong-Slot Detection & Relocation (`RelocationResolver`):**
   - When an unassigned slot becomes stably `OCCUPIED` and an active session has not yet parked in its assigned slot:
   - If a 512-dim `VehicleFingerprint` is attached, `VehicleMatcher.Cosine(minScore = 0.70, minMargin = 0.10)` computes normalized dot-product similarity against active unparked vehicles using Apache Commons Math `RealVector.cosine`.
   - **Clear Winner (`score >= 0.70` and `best - secondBest >= 0.10`):** `ParkingSession.relocateTo(actualSlotId, now)` updates actual parked slot (preserving `assignedSlotId` for audit), frees or updates slots, emits a `WRONG_SLOT` alert, and records cosine margin in `decision_event`.
   - **Ambiguous / Look-Alikes / Weak Score:** Returns sealed `VehicleMatcher.Result.AskGuard` and creates an `ASK_GUARD` alert so a guard confirms manually (`POST /api/sessions/{id}/relocate`).

### F3: Advance Slot Booking & Scheduled No-Show Expiry
- Drivers create bookings via `POST /api/bookings` (`BookingService`), guarded by `TimeWindow` validation, overlap checks on `SlotEntity`, and a **max-1-active-booking-per-driver** invariant (`SlotConflictException` / `DuplicateResourceException` -> HTTP `409`).
- Drivers can cancel via `DELETE /api/bookings/{id}`.
- A scheduled sweep checks `CONFIRMED` bookings whose arrival grace window has elapsed past `Clock.instant()` and transitions them to `NO_SHOW`, freeing the reserved slot.

### F4: Exit Matching, Sealed Tariff Pricing, Simulated Payment & Receipt
1. Exit triggers via `POST /api/gates/{gateId}/exit` (or `/exit/manual`) calling `ExitService`.
2. **Fuzzy Exit Lookup:** `PlateMatcher` searches active sessions first for an exact normalized match, then falls back to bounded **Levenshtein edit distance <= 1** (`org.apache.commons.text.similarity.LevenshteinDistance(1)`). Sealed `PlateMatcher.Result` yields `Matched`, `Ambiguous` (e.g., two active plates within distance 1 — refuses to guess), or `NotFound`.
3. **Tariff Calculation:** Sealed `TariffPolicy` (`HourlyTariff`, `FlatTariff`, `PeakTariff`) computes exact `Money` in integer `paisa` (`long`), handling grace minutes and peak time windows (`Asia/Karachi`, e.g., `Saddar` `16:30 -> 18:30 PKT` crosses peak window -> **Rs 130**).
4. **Strict Session Lifecycle (`SessionStatus`):**
   - `ACTIVE -> AWAITING_PAYMENT` (on exit) or `CANCELLED`
   - `AWAITING_PAYMENT -> CLOSED` (only upon successful payment via `BillingService` + `SimulatedPaymentGateway`)
   - `CLOSED` and `CANCELLED` are terminal (`canMoveTo` returns `false`; invalid jumps throw `IllegalTransitionException`).
5. **Receipt:** Paying via `POST /api/sessions/{id}/payments` issues an immutable `ReceiptEntity` viewable at `/receipt/{no}` and `/classic/receipts/{no}`, and transitions the slot back to `AVAILABLE`.

### F5: Admin Analytics, 7-Day Forecast, Alerts & Safe CSV Export
- `AnalyticsService` aggregates occupancy heatmaps (`HeatmapBuilder`), section utilisation, average dwell times, hourly/daily revenue buckets, repeat-plate stats, and a **7-day moving-average forecast** (`OccupancyForecaster`).
- In `demo` profile, `DemoDataSeeder` generates 60 days of deterministic closed session history (`new Random(42L)`); UI responses flag seeded history cleanly with a **`Simulated history`** indicator.
- `ReportService` exports `/api/admin/reports/sessions.csv` via Apache Commons CSV, neutralizing spreadsheet formula injection (`=`, `+`, `-`, `@`, `\t`, `\r`) via `CsvFormulaSanitizer`.

---

## 5. Computer Vision & Google Colab Pipeline (Schema v1)

Full contract details: [docs/contracts/vision_schema_v1.md](docs/contracts/vision_schema_v1.md).

### 4-Model Perception Stack (`inference/colab/vision_batch.ipynb` Cell 5 & `vision_core.py`)

| Stage | Model & Pinned Package | Input -> Output | Purpose |
|---|---|---|---|
| **1. Vehicle Detection** | `RFDETRSmall` (`rfdetr==1.13.0`, COCO pretrained) | RGB frame -> `(x1,y1,x2,y2)` + class (`car`, `motorcycle`, `bus`, `truck`, thr `0.5`) | Finds largest gate car; computes intersection over `LOT` slot polygons (`occupied` when `coverage >= 0.45`). |
| **2. Plate Localization** | `RFDETRNano` (`Porameht/thai-license-plate-rfdetr-nano`, pinned HuggingFace SHA) | Cropped gate vehicle -> tight plate box (thr `0.25`) | Crops just the plate before OCR to reject background clutter. |
| **3. Plate OCR** | `PaddleOCR` (`lang="en"`, `paddleocr==3.8.0`, `paddlepaddle==3.3.1`; local calibration/CI also supports `rapidocr-onnxruntime`) | Cropped plate -> raw string + confidence (`0.0..1.0`) | Gate clips sampled at **5 fps** feed multi-frame voting in Java `PlateVoter`. |
| **4. Appearance Re-ID** | OpenVINO `vehicle-reid-0001` (`osnet_ain_x1_0_vehicle_reid.onnx` on `onnxruntime`, SHA-384 checked) | `208x208` car crop -> L2-normalized 512-dim float vector | Matches cars from entry gate to overhead parking slots without needing overhead plate legibility. |

### Two-Way ZIP Contract (`job_<id>.zip` <-> `results_<id>.zip`)
1. **Export (`JobPackager`):** Admin creates a `VisionJob` in `/vision`, uploads `ENTRY` / `LOT` / `EXIT` clips with `scenarioStart` timestamps, draws normalized 4-corner `[x, y]` slot polygons on `LOT` clips, and downloads `job_<key>.zip` containing `job.json` (`schema_version: 1`) + `clips/*.mp4`.
2. **Colab Processing (`vision_batch.ipynb`):** Run Cells 2–9 on T4 GPU: Cell 6 visually previews boxes/polygons/crops; Cell 7 produces `plate_reads.jsonl`, `fingerprints.jsonl`, `occupancy.jsonl`, transcodes clips to browser-playable H.264 `yuv420p` (`to_browser_mp4`), writes `manifest.json` with SHA-256 hashes of every artifact, and bundles `results_<key>.zip`.
3. **Import (`ResultsArchive` + `VisionImportService`):** Upload in Step 4 (idempotent on re-import). `ResultsArchive` blocks Zip Slip paths (`..`, `:`, `\`, leading `/`), enforces max **5,000 files** and **500 MB** limits, verifies SHA-256 checksums, and persists media + DB records.
4. **Live Replay (`ReplayEngine` + `ScenarioClock`):** `POST /api/replay-runs` plays scenarios at `1x / 2x / 5x` speed, driving synchronized HTML5 `<video>` streams (`/media/{jobKey}/...`), SVG slot polygons, and WebSocket events (`/topic/replay/{runId}`).

### Calibration Summary ([docs/VISION_ACCURACY.md](docs/VISION_ACCURACY.md))
- **Synthetic 3-Clip Baseline (`data/clips/synthetic/`):** `entry_01` voted `ABC123` (`0.9996`), `exit_01` voted `ABC123` (`0.9993`), 3-frame debounced slot occupancy = **`12/12` (`100.0%`)**, entry-vs-exit Re-ID cosine = `0.9552`.
- **Public Polish CCTV (`data/clips/public/agh/`):** `agh_src4` (`KR154GK`) voted `KR154GK` (`0.9909`); `agh_src1` (`KMI77EV`) voted `KM177EV` (`I -> 1` confusion), resolved automatically at exit by Java `PlateMatcher` (`d = 1`).
- **Re-ID Calibration Sweep (10 trials):** `VehicleMatcher.Cosine(0.70, 0.10)` achieved **0 wrong auto-matches**, 3 auto-matches, and 7 `ASK_GUARD` escalations (including **2/2 look-alike white sedans** whose margins were `0.0102` and `0.0098`). *(Pending final team campus filming of 2-camera Pakistani footage per `VISION_ACCURACY.md`.)*

---

## 6. Database Schema, Profiles & Seeded Data

### Flyway Migrations (`backend/src/main/resources/db/migration/`)
- **`V1__schema.sql` (19 tables):** `app_user`, `vehicle`, `parking_lot`, `section`, `slot`, `tariff`, `booking`, `vision_job`, `vision_clip`, `clip_slot`, `replay_run`, `parking_session`, `payment`, `receipt`, `plate_read`, `flagged_plate`, `occupancy_read`, `vehicle_fingerprint`, `alert`.
- **`V2__reference_data.sql`:** Reference lots (`Saddar`, `Blue Area`, `F-7 Markaz`), sections (`A`–`D`), 120 slots (4×10 per lot), and tariffs (`PeakTariff`, `HourlyTariff`, `FlatTariff`).
- **`V3__decision_events.sql`:** `decision_event` audit log powering *"Why?"* drawer explanations (`GET /api/events/{id}/explanation`).

### Spring Profiles & Key Properties (`application*.properties`)

| Profile | Database | Demo Accounts & 60-Day History | Command |
|---|---|---|---|
| **`demo`** | In-memory H2 (`MODE=PostgreSQL`), H2 Console enabled | **Yes:** `DemoAccountSeeder` + `DemoDataSeeder` (`Random(42L)` + flagged `BAD999`) | `--spring.profiles.active=demo` |
| **`postgres`** (default/prod) | PostgreSQL 17/18 (`DB_URL`, `DB_USER`, `DB_PASSWORD`) | **No** (Flyway `V1`–`V3` schema/lots only; no demo accounts) | `--spring.profiles.active=postgres` |

Key settings in `application.properties`:
- `parking.vision.mode=simulated` (switch to `http` to call `inference/local_api/app.py` via `HttpPlateRecognizer`)
- `parking.media.root=./media` (extracted replay H.264 clips & artifacts)
- `spring.jpa.hibernate.ddl-auto=validate` & `spring.jpa.open-in-view=false`
- `spring.mvc.problemdetails.enabled=true` (clean RFC 9457 JSON errors; stacktraces never leaked)
- `spring.servlet.multipart.max-file-size=500MB`

### Demo Accounts (`demo` Profile Only)

| Role | Email | Password |
|---|---|---|
| `DRIVER` | `driver@smartparking.local` | `Driver123!` |
| `GUARD` | `guard@smartparking.local` | `Guard123!` |
| `ADMIN` | `admin@smartparking.local` | `Admin123!` |

*(Drivers can also self-register at `POST /api/auth/register` or `/register`.)*

---

## 7. API, WebSocket & Dual-UI Reference

Full schemas & example payloads: [docs/API_CONTRACT.md](docs/API_CONTRACT.md).

### REST Endpoints Summary

| Controller | Endpoints |
|---|---|
| **Auth & Health** | `POST /api/auth/register`, `POST /api/auth/login`, `POST /api/auth/logout`, `GET /api/auth/me`, `GET /api/auth/csrf`, `GET /api/health`, `GET /api/admin/status` |
| **Lots & Gates** | `GET /api/lots`, `GET /api/lots/{id}/availability`, `GET /api/lots/{id}/slots`, `POST /api/gates/{gateId}/entry`, `POST /api/gates/{gateId}/entry/manual`, `POST /api/gates/{gateId}/exit`, `POST /api/gates/{gateId}/exit/manual`, `GET /api/gates/tickets/{ticketCode}/qr.png` |
| **Slots, Alerts & Why?** | `POST /api/slots/{id}/observations`, `POST /api/sessions/{id}/relocate`, `GET /api/alerts`, `POST /api/alerts/{id}/ack`, `GET /api/events/{id}/explanation` |
| **Bookings & Billing** | `POST /api/bookings`, `GET /api/bookings/mine`, `DELETE /api/bookings/{id}`, `GET /api/sessions/mine`, `POST /api/sessions/{id}/payments`, `GET /api/receipts/{no}` |
| **Analytics & Admin CRUD** | `GET /api/admin/analytics/{heatmap,utilisation,dwell,revenue,repeat,forecast}`, `GET /api/admin/reports/sessions.csv`, `CRUD /api/admin/{lots,sections,slots,tariffs,users,flagged-plates}`, `POST /api/demo/reset` |
| **Vision Lab & Replay** | `POST/GET /api/vision/jobs`, `GET /api/vision/jobs/{id}`, `POST /api/vision/jobs/{id}/clips`, `PUT /api/vision/jobs/{id}/clips/{key}/slots`, `GET /api/vision/jobs/{id}/package`, `POST /api/vision/jobs/{id}/results`, `POST /api/replay-runs`, `GET /api/replay-runs/{id}`, `POST /api/replay-runs/{id}/{pause,resume,restart,stop}`, `GET /media/{jobKey}/**` |

### STOMP WebSocket Topics (`/ws`, secured by `StompSubscriptionSecurityInterceptor`)
- `/topic/lots/{lotId}/slots` — live slot state transitions (authenticated `DRIVER`/`GUARD`/`ADMIN`)
- `/topic/gates/{gateId}/display` — gate entrance guidance updates (public)
- `/topic/alerts` — live alerts feed (`GUARD`/`ADMIN` only)
- `/topic/replay/{runId}` — replay clock, synchronized events & active detections (`GUARD`/`ADMIN` only)

### React SPA Routes (`frontend/src/App.tsx`) & Thymeleaf Mirror (`/classic`)
- **Public / Auth:** `/`, `/login`, `/register`, `/display/:gateId`
- **Driver:** `/book/:lotId`, `/my/bookings`, `/my/sessions`, `/receipt/:no`
- **Guard:** `/guard`, `/monitor/:lotId`
- **Admin:** `/admin`, `/admin/alerts`, `/admin/reports`, `/admin/setup`, `/vision`
- **Pure-Java Thymeleaf SSR Copy (`ClassicJavaUiController`):** `/classic`, `/classic/login`, `/classic/display`, `/classic/book`, `/classic/receipts/{no}`, `/classic/guard`, `/classic/monitor`, `/classic/admin`, `/classic/vision`

---

## 8. Software Construction (SC) Practices & Assertions (`-ea`)

All **30 / 30** SC syllabus concepts are explicitly annotated inline in Java comments (`// SC:<TAG> - reason`) and indexed in [docs/JAVA_CONCEPTS.md](docs/JAVA_CONCEPTS.md) (**223 total indexed entries**):

- **Design by Contract & ADTs:** `AF-RI`, `CHECKREP`, `PRECOND`, `ASSERT`, `SPEC`, `IMMUTABLE`, `REP-EXPOSURE`, `CONCURRENCY`
- **Types, Casts & Conversions:** `CAST-WIDEN`, `CAST-NARROW`, `CAST-UP`, `CAST-DOWN`, `CAST-CHECKED`, `BOXING`, `PARSE`
- **OOP, FP & Reuse:** `INHERIT`, `POLY`, `OVERLOAD`, `SEALED`, `ENUM`, `EQUALS`, `COMPARE`, `GENERICS`, `STREAMS`, `OPTIONAL`, `REUSE`, `ANNOTATION`
- **Error Handling & Resources:** `EXC-CHECKED`, `EXC-UNCHECKED`, `TRY-RES`

> **Important `-ea` Rule:** Always launch the JVM with `-ea` (or verify `GET /api/health` returns `"assertionsEnabled": true`). Both `mvnw.cmd clean verify` (Surefire) and `mvnw.cmd spring-boot:run` configure `-ea` in `backend/pom.xml`, whereas `java -jar ...` requires passing `-ea` explicitly.

---

## 9. Build, Run & Test

### Prerequisites

| Tool | When needed |
|---|---|
| Git and JDK 21 | Clone, verify and run the application. The checked-in Maven Wrapper downloads Maven 3.10.2 on first use. |
| Node.js and npm | Rebuild or test the frontend. The locked Vite and Vitest versions support Node.js 22.12+ on the 22.x line or Node.js 24.x. |
| Python 3.12 and FFmpeg on PATH | Optional local vision tests and synthetic replay bundle generation. See the [Colab notebook](inference/colab/vision_batch.ipynb) for real inference on new footage. |
| PostgreSQL | Optional. Use it with the `postgres` profile. The `demo` profile uses H2. |

### Instructor Quick Start (Windows PowerShell)

Open PowerShell in the parent directory where you want the checkout. The repository can live on any drive. On Windows, choose a short parent path if Git reports `Filename too long` for Java source files.

```powershell
git clone https://github.com/anonymus10k987/smart-parking.git
cd smart-parking
```

From the repository root, enter `backend` and build using the committed React assets. After Maven reports `BUILD SUCCESS`, launch the JAR from the same `backend` directory.

```powershell
cd backend
.\mvnw.cmd -B clean verify
java -ea -jar target\smart-parking-0.0.1-SNAPSHOT.jar --spring.profiles.active=demo --server.address=127.0.0.1
```

Open [the React interface](http://localhost:8080) or [the Thymeleaf interface](http://localhost:8080/classic). In a second terminal, from any directory, check [the health endpoint](http://localhost:8080/api/health).

```powershell
Invoke-RestMethod http://localhost:8080/api/health | ConvertTo-Json -Compress
```

Expect `status` to be `UP`, `assertionsEnabled` to be `true`, `visionMode` to be `simulated`, and `activeProfiles` to contain `demo`. The demo needs no external PostgreSQL server, Supabase credentials, npm install, or AI model downloads. It uses an in-memory H2 database in PostgreSQL compatibility mode, so runtime database changes are lost when the application stops. The simulated vision adapters exercise the workflows with simulated outputs. The [user manual](docs/USER_MANUAL.md#6-vision-lab--google-colab-workflow-step-by-step) explains how to generate the optional offline replay bundle and how to run real inference in Colab.

### Rebuild the Frontend and Backend

From the repository root, install the frontend dependencies from the committed lockfile, then return to the root for the unified build.

```powershell
cd frontend
npm ci
cd ..
.\build-all.ps1
```

The script builds React, replaces the backend's static asset bundle, and runs Maven `clean verify` with assertions and JaCoCo.

### Individual Tests and Tools

Start each block from the repository root. The frontend commands assume you have run `npm ci` in `frontend`.

```powershell
cd frontend
npm test
npm run build
cd ..
```

For local vision tests, use Python 3.12 and make both `ffmpeg` and `ffprobe` available on PATH.

```powershell
py -3.12 -m venv inference\.venv
.\inference\.venv\Scripts\python.exe -m pip install -r inference\local_api\requirements.txt pytest nbformat onnxruntime rapidocr-onnxruntime
.\inference\.venv\Scripts\python.exe -m pytest inference\tests\test_vision_core.py -v
```

Regenerate `docs/JAVA_CONCEPTS.md` after editing an `SC:<TAG>` annotation.

```powershell
cd backend
.\mvnw.cmd -q compile
java -cp target\classes pk.edu.nust.mcs.parking.tools.ConceptIndexer
cd ..
```

From the repository root, Surefire reports are in `backend/target/surefire-reports/` and the JaCoCo report is at `backend/target/site/jacoco/index.html`.

### Latest Verified Baseline (`f8c76ef`)
- **Backend (`mvnw.cmd -B clean verify`):** `103` tests run, `0` failures, `0` errors, `0` skipped (`BUILD SUCCESS`).
- **JaCoCo (`258` classes):** `domain.*` line coverage **`911/971 = 93.82%`**; total line coverage **`4849/5718 = 84.8%`**.
- **Frontend (`npm test`):** `5` files, `20 passed (20)`.
- **Inference (`pytest`):** `11 passed` (`1` Starlette `httpx` deprecation warning in `TestClient`).

### Windows Line Endings

Git can convert LF to CRLF on checkout when `core.autocrlf=true`. That changes the bytes behind the vision fixture SHA-256 hashes and can make the generated concept index fail its exact-text comparison. The root `.gitattributes` keeps these paths in LF in fresh clones.

From the repository root, diagnose an older checkout:

```powershell
git ls-files --eol docs/contracts/sample_results docs/JAVA_CONCEPTS.md
```

Each protected file should show `i/lf` for the index, `w/lf` for the working copy, and `attr/text eol=lf`. If the working copy shows `w/crlf` or `w/mixed`, first update to a revision with the root `.gitattributes`. Review the staged and unstaged diffs for these paths before repairing them.

```powershell
git diff --cached -- docs/contracts/sample_results docs/JAVA_CONCEPTS.md
git diff -- docs/contracts/sample_results docs/JAVA_CONCEPTS.md
```

If the listed files contain only unwanted CRLF conversion, run this from the repository root. It replaces CRLF in the protected working-copy files and does not write to Git's index. Leave out any files you are actively editing.

```powershell
$paths = git ls-files -- docs/contracts/sample_results docs/JAVA_CONCEPTS.md
$utf8 = [System.Text.UTF8Encoding]::new($false, $true)
foreach ($path in $paths) {
    $file = (Resolve-Path -LiteralPath $path).Path
    $text = $utf8.GetString([System.IO.File]::ReadAllBytes($file))
    $lfText = $text.Replace("`r`n", "`n")
    if ($text -cne $lfText) {
        [System.IO.File]::WriteAllBytes($file, $utf8.GetBytes($lfText))
    }
}
git ls-files --eol docs/contracts/sample_results docs/JAVA_CONCEPTS.md
```

### Other Build and Runtime Notes
1. **Maven Wrapper cache path:** If a Windows command wrapper reports an error involving `&` in your user-profile path, set `MAVEN_USER_HOME` in the current PowerShell session to a writable cache directory whose path avoids that character.
2. **Vite Dev Server Proxy:** When running `npm run dev` on port `5173`, `frontend/vite.config.ts` proxies `/api`, `/ws`, `/media`, and `/classic` to `http://localhost:8080`.
3. **Browser `<video>` Codec Requirement:** HTML5 video in Live Monitor requires **H.264 (`yuv420p`)** MP4s; Colab's `to_browser_mp4` handles transcoding automatically when packaging `results_<id>.zip`.
4. **Rebuilding Static Assets:** Editing files inside `frontend/` does **not** automatically update the bundled JAR until you run `.\build-all.ps1` (which copies `frontend/dist/*` into `backend/src/main/resources/static/`).

---

## 10. Documentation Index

- **Study & Viva Guide (Plain English PDF):** [docs/TEAM_STUDY_AND_VIVA_GUIDE.pdf](docs/TEAM_STUDY_AND_VIVA_GUIDE.pdf)
- **User Manual & Demo Steps:** [docs/USER_MANUAL.md](docs/USER_MANUAL.md)
- **API & WebSocket Contract:** [docs/API_CONTRACT.md](docs/API_CONTRACT.md)
- **Vision Schema v1 ZIP Contract:** [docs/contracts/vision_schema_v1.md](docs/contracts/vision_schema_v1.md)
- **Vision Accuracy & Re-ID Calibration:** [docs/VISION_ACCURACY.md](docs/VISION_ACCURACY.md)
- **30-Tag Java Concept Index:** [docs/JAVA_CONCEPTS.md](docs/JAVA_CONCEPTS.md)
- **Test Traceability (`TC-01`..`41`):** [docs/TEST_CASES.md](docs/TEST_CASES.md)
- **Use Cases (`F1`..`F5`):** [docs/USE_CASES.md](docs/USE_CASES.md)
- **14 UML Diagrams (`01`..`14`):** [docs/uml/](docs/uml/)
- **Design & Implementation Reports:** [docs/PHASE2_DESIGN_REPORT.md](docs/PHASE2_DESIGN_REPORT.md), [docs/PHASE3_IMPLEMENTATION_REPORT.md](docs/PHASE3_IMPLEMENTATION_REPORT.md)
