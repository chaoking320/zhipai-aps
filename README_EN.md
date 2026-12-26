<div align="center">

<img src="docs/images/cover.png" alt="ZhiPai APS Cover" width="100%" />

# ZhiPai APS

**Open-source finite-capacity scheduling (APS) engine & interactive What-if sandbox built with Java 17 + OptaPlanner 9.44 (Bavet)**

Zero database dependency · Runs via Docker in 10s · Pure-Java incremental constraint streams · Client-side Excel smart column mapping

[![CI](https://github.com/chaoking320/zhipai-aps/actions/workflows/ci.yml/badge.svg)](https://github.com/chaoking320/zhipai-aps/actions/workflows/ci.yml)
[![License](https://img.shields.io/badge/License-Apache--2.0-blue.svg)](LICENSE)
[![Java](https://img.shields.io/badge/Java-17-orange.svg)](#)
[![OptaPlanner](https://img.shields.io/badge/OptaPlanner-9.44%20Bavet-10b981.svg)](#)
[![React](https://img.shields.io/badge/React-19%20%2B%20TypeScript-38bdf8.svg)](#)
[![Live Demo](https://img.shields.io/badge/Live%20Demo-aps.demo.shanyiai.site-2563eb.svg)](https://aps.demo.shanyiai.site)

**[⚡ Live Sandbox (No Login)](https://aps.demo.shanyiai.site)** &nbsp;|&nbsp; **[📖 Architecture Deep Dive](https://shanyiai.site/en/article/zhipai-aps)** &nbsp;|&nbsp; **[🌐 Author Showcase](https://shanyiai.site/opensource)**

[简体中文](README.md) | **English**

</div>

---

## Why ZhiPai APS?

Discrete-manufacturing workshops (CNC machining, injection molding, electronics SMT) face the same four scheduling traps every day:

1. **Work-in-progress (WIP) cannot be interrupted**: in-flight tasks already running on a machine must stay locked during any reschedule.
2. **Phantom scheduling on missing material**: spreadsheet schedules fill idle machines without checking whether inbound purchase orders (POs) have actually arrived.
3. **Changeover & color-purge waste**: purging black ABS before white PP takes 120 minutes; titanium-to-aluminum tool changes take 75 minutes. Naive due-date sorting burns capacity silently.
4. **Hidden ripple effects of rush orders**: promising a VIP delivery date blindly often delays three existing orders downstream.

**ZhiPai APS** models all four traps directly in **OptaPlanner 9.44 (pure-Java Bavet engine)** with explainable, auditable scores, a custom interactive SVG Gantt chart, and **client-side single-sheet Excel smart mapping** — no five-table setup required.

---

## Screenshots

### 1. CNC Machining (7 machines × 47 operations + 4 locked WIP + 3 PO arrival gates)
![CNC machining overview](docs/images/shot-01-cnc-overview.png)

### 2. One-click Greedy Baseline (exposing phantom material violations)
![Greedy baseline exposing material violations](docs/images/shot-02-greedy-disaster.png)

### 3. Injection Molding (color batching & changeover cost savings)
![Injection molding changeover savings](docs/images/shot-03-injection-savings.png)

### 4. What-if VIP Rush Order Impact List + Overtime Recovery
![VIP rush order impact report](docs/images/shot-04-rush-overtime.png)

### 5. Real Backend OptaPlanner (Bavet) Telemetry & 10-Constraint Report
![Backend solver telemetry modal](docs/images/shot-05-telemetry-modal.png)

### 6. Single-Sheet Excel Import (client-side SheetJS auto column mapping)
![Excel smart column mapping](docs/images/shot-06-excel-mapping.png)

---

## 10-Second Quickstart (Zero MySQL / Redis)

### Option A: Docker Compose (Recommended)

```bash
git clone https://github.com/chaoking320/zhipai-aps.git
cd zhipai-aps
docker compose up -d
```

Open `http://localhost:8088`.

### Option B: Local Development

```bash
# 1. Backend (port 8080, stateless in-memory solver)
cd backend
mvn spring-boot:run

# 2. Frontend (port 5173, proxies /api -> 8080)
cd ../frontend
npm install --legacy-peer-deps
npm run dev
```

---

## Core Constraint Model (6 Hard + 4 Soft)

| Tier | Code | Constraint | Description |
|---|---|---|---|
| Hard | H1 | Valid Resource | Operations may only run on eligible candidate machines |
| Hard | H2 | No Overlap | Zero time collision between any two operations on the same machine |
| Hard | H3 | Precedence | Downstream operations cannot start before upstream operations finish |
| Hard | H4 | Shift Calendar & Downtime | Multi-shift calendars, lunch breaks, weekends, overtime, and downtime windows |
| Hard | H5 | Skill Matching | e.g., 5-axis finishing restricted to machines with `S_5AXIS` |
| Hard | H6 | Material Gate & WIP Lock | Enforces `earliestStartMillis` PO arrival windows and pinned WIP tasks |
| Soft | S1 | Weighted Tardiness | Priority and rush orders incur multiplied delay penalties |
| Soft | S2 | Weighted Makespan | Compresses overall completion time while pulling urgent work forward |
| Soft | S3 | Preferred Machine | Prefers the primary routed machine (`is_primary`) |
| Soft | S4 | Changeover Cost | Rewards grouping matching product families or colors on the same line |

---

## FAQ

### Q1: Why Java instead of C++ for a scheduling engine?

The industry split is well defined:
- **C++ owns general math-solver kernels** (Gurobi, CPLEX, Google OR-Tools CP-SAT, HiGHS), where tens of thousands of variables demand SIMD matrix operations.
- **Java (JVM) is mainstream for discrete-manufacturing APS and metaheuristic scheduling**: Red Hat's **OptaPlanner** and its successor **Timefold Solver** are pure Java. For a single discrete workshop (dozens of machines, hundreds to thousands of operations), the real engineering bottleneck is **frequently changing domain constraints and long-term maintainability**, not 2x–3x raw loop speed. Pure Java with **Bavet** incremental constraint streams evaluates hundreds to thousands of moves per second after JIT warm-up without cross-process serialization or C++ maintenance burden.

### Q2: Does it require a dedicated cluster or heavy infrastructure?

No. ZhiPai APS runs standalone with zero external database dependencies and three lightweight guardrails:
1. **Pure-Java Bavet engine**: switches `ConstraintStreamImplType` to `BAVET`, removing Drools dynamic compilation overhead (~`20.4 MiB` incremental resident footprint across all three scenarios);
2. **Serialized execution guardrail**: `Semaphore(1)` + `3s` time cap (`1s` unimproved early stop) prevents concurrent solves from spiking CPU or heap;
3. **SHA-256 LRU cache**: identical scenario/toggle requests return cached real solver results immediately (`3,853ms → 232ms`).

---

## Open-Core Boundary

| Module | Community Edition (Apache-2.0) | Commercial / Extended Edition |
|---|---|---|
| Solver Kernel | OptaPlanner 9.44 Bavet (6 hard / 4 soft + single-level PO gate) | Multi-resource joint constraints (machine + mold + operator), lot splitting & overlap |
| Materials & Planning | Single-sheet Excel smart column mapping & export | Multi-level BOM (LLC) MRP dynamic kitting & incremental local rescheduling |
| Shop-Floor Loop | 3 dense industry scenarios + interactive SVG Gantt | Multi-tenant RBAC, shop-floor execution reporting & exception auto-rescheduling |
| Connectors | Stateless in-memory REST API | Enterprise bidirectional connectors |

For commercial source licensing, custom multi-resource constraints, or scheduling architecture discussions, visit **[https://shanyiai.site/about](https://shanyiai.site/about)**.

---

## License

Apache License 2.0 — see [LICENSE](LICENSE).
