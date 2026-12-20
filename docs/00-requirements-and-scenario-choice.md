# 00 – Requirements Clarification & Scenario Choice

Scenario A – **The Unified Service Scheduler** (Domain: Ownership).

<!-- toc -->
## Contents

- [1. Why Scenario A (and not B, C or D)](#1-why-scenario-a-and-not-b-c-or-d)
- [2. Requirements restated](#2-requirements-restated)
- [3. Ambiguities and the assumptions I made](#3-ambiguities-and-the-assumptions-i-made)
- [4. Explicitly out of scope](#4-explicitly-out-of-scope)
- [5. Open questions I would ask the product owner](#5-open-questions-i-would-ask-the-product-owner)
<!-- /toc -->

## 1. Why Scenario A (and not B, C or D)

| Scenario | Core engineering problem | Why I did / did not choose it |
|---|---|---|
| **A – Service Scheduler** | Atomically reserve **two scarce resources** (a service bay and a qualified technician) for a **time interval**, under concurrent requests | **Chosen.** It contains genuine backend design problems (interval overlap, multi-resource atomicity, race conditions on the "last slot", idempotency, consistency vs. cache freshness). These are the problems the brief asks to see "design thinking" on, and they can be *proven* with tests rather than only described. |
| B – Inventory Dashboard | Filterable list + aging-stock query + persisting a status | Mostly CRUD with a date filter. Quick to build, but few architectural decisions to defend; best suited to the frontend track. |
| C – Lead Management | Lead inbox, detail view, append-only activity log | Same as B: simple data model and no contention. Differentiation would come from UI polish, not engineering depth. |
| D – Document Viewer | Parallel fan-out to two mocked systems, merge results | Interesting (timeouts, partial failure, circuit breaking) but narrower, and the persistence requirement is thin. It would be my fallback. |

I chose the **backend** layer: REST API + PostgreSQL, with the client replaced by OpenAPI/Swagger UI and cURL examples.

## 2. Requirements restated

**Functional**

- FR1 – Request an appointment for a *vehicle*, *service type*, *dealership* at a *desired start time*.
- FR2 – Before confirming, check in real time that, for the **whole service duration**, there is at least one free **ServiceBay** *and* one free, **qualified Technician**.
- FR3 – On success, persist an **Appointment** linking customer, vehicle, technician and service bay. On failure, persist nothing and return a precise reason.
- FR4 (supporting) – Query availability for a service type on a date, and read an appointment. (Cancelling, which would free both resources, is designed in `04-api-design.md` but not implemented.)

**Non-functional (from "Build for the Future")**

- Correctness: **no double booking, ever**, even under concurrent requests (this is a hard invariant, not best effort).
- Performance: availability reads must be fast; target p95 < 100 ms for availability and < 300 ms for booking on a laptop-sized deployment (to be measured, not assumed).
- Reliability: safe retries (idempotency), no partial writes, clear error contract.
- Scalability: stateless service tier that scales horizontally; the database enforces correctness so extra instances do not weaken it.
- Maintainability: strict 3-layer architecture, small units, high-value tests.
- Observability: structured logs with correlation id, metrics, health checks, traces.

## 3. Ambiguities and the assumptions I made

The brief says to make reasonable assumptions and document them. Each one has an ID so tests and code can reference it.

| ID | Ambiguity | Assumption |
|---|---|---|
| A1 | Who picks the bay and technician? | The **system** assigns them automatically; the customer chooses only dealership, vehicle, service type and start time. |
| A2 | How long is an appointment? | `ServiceType.durationMinutes` (fixed per type). An optional `bufferMinutes` (cleaning/handover) extends the *bay* reservation only. |
| A3 | Which technician is "qualified"? | A technician is qualified for a service type if a row exists in `technician_qualification`. |
| A4 | Which bay is suitable? | A service type requires a `BayType` (e.g. GENERAL, ALIGNMENT). A bay serves exactly one bay type. |
| A5 | Time zones | All instants are stored as UTC (`timestamptz`). Each dealership has an IANA time zone used for working hours. API accepts ISO-8601 with offset. |
| A6 | Working hours | Per dealership and weekday. An appointment (incl. buffer) must fit **entirely within one day's working hours**. |
| A7 | Slot granularity | Start times are aligned to 15-minute boundaries (configurable). |
| A8 | Time interval semantics | Half-open `[start, end)`. Two appointments that touch (A ends 10:00, B starts 10:00) do **not** overlap. |
| A9 | Booking window | Not in the past; at most 90 days ahead (configurable). |
| A10 | Same vehicle twice? | A vehicle cannot have two overlapping confirmed appointments (physically impossible). Enforced like the resource constraints. |
| A11 | Technician absences / breaks | Out of scope for the baseline. The model can express them later as "blocked intervals". |
| A12 | Authentication | Out of scope. `customerId` is a request attribute; in production it would come from a verified token. Until then it is treated as the caller identity, so booking a vehicle that belongs to someone else returns `403 VEHICLE_NOT_OWNED`. |
| A13 | Cancel / reschedule | The model supports cancellation (status `CANCELLED` releases both resources, because the constraints ignore cancelled rows) but the cancel endpoint is **not implemented**. Reschedule = cancel + book and is future work. |
| A14 | Assignment policy | Among free candidates, choose the technician with the **fewest confirmed minutes that day** (spreads load); bay by lowest id (deterministic). |

## 4. Explicitly out of scope

Payments, notifications (only a documented extension point), multi-region deployment, customer/vehicle CRUD UI (seed data via migration), authentication/authorization.

## 5. Open questions I would ask the product owner

1. Can customers choose a specific technician? (changes A1 and the API)
2. Are technician breaks and leave modelled in this system or imported?
3. Is overbooking tolerated for no-shows?
4. Should a tentative "hold" exist while the customer finishes the form?
