# 04 – API Design

Status: **draft for review**. This document designs the **whole** API contract up front. Implementation happens one endpoint at a time, each finished with its tests before the next one starts (see section 9).

<!-- toc -->
## Contents

- [1. Conventions](#1-conventions)
- [2. Endpoint overview](#2-endpoint-overview)
- [3. GET /api/v1/availability](#3-get-apiv1availability)
- [4. POST /api/v1/appointments](#4-post-apiv1appointments)
- [5. GET /api/v1/appointments/{id}](#5-get-apiv1appointmentsid)
- [6. POST /api/v1/appointments/{id}/cancel](#6-post-apiv1appointmentsidcancel)
- [7. P2 endpoints (only if time allows)](#7-p2-endpoints-only-if-time-allows)
- [8. Cross-cutting API behaviour](#8-cross-cutting-api-behaviour)
- [9. Implementation order and definition of done](#9-implementation-order-and-definition-of-done)
- [10. Open points for your review](#10-open-points-for-your-review)
<!-- /toc -->

## 1. Conventions

| Topic | Rule |
|---|---|
| Base path / versioning | `/api/v1` |
| Media type | `application/json` for success and errors |
| Envelope | Every response is `ApiResponse<T>`: `{ success, data, error, meta }`. Success has `data` and `meta`; failure has `error` and `meta`. The examples below show the **`data`** member unless stated otherwise. See `01-system-design.md` section 5b. |
| Date/time | ISO-8601. **Instants carry an offset** (`2026-03-02T09:00:00+07:00`); responses return the same offset as the dealership's zone. Dates are `yyyy-MM-dd` in the **dealership's local time**. |
| Identifiers | Reference data and customers/vehicles: integers. Appointments: UUID. |
| Correlation | Client may send `X-Correlation-Id`; the service always returns one (generated if absent) and puts it in logs and error bodies. |
| Idempotency | `POST /appointments` requires `Idempotency-Key` (1–128 chars, a UUID is recommended). |
| Validation | Bean Validation on request DTOs (`dto/request`); business rules in the service layer. All invalid fields are reported together. |
| Errors | One format everywhere (`error.code`, `title`, `detail`, `path`, optional `errors[]`). Status/`code` mapping table lives in `01-system-design.md` section 5b. |
| Documentation | Code-first with springdoc-openapi; the generated `openapi.yaml` is committed and reviewed as the contract. |
| Authentication | Out of scope (A12). `customerId` is a request attribute. |

## 2. Endpoint overview

| # | Method and path | Purpose | Priority |
|---|---|---|---|
| 1 | `GET /api/v1/availability` | Free start times for a service at a dealership on a date | **P1** |
| 2 | `POST /api/v1/appointments` | Book an appointment (assigns bay and technician) | **P1** |
| 3 | `GET /api/v1/appointments/{id}` | Read one appointment | **P1** |
| 4 | `POST /api/v1/appointments/{id}/cancel` | Cancel an appointment and free the resources | **P1** |
| 5 | `GET /api/v1/appointments?customerId&status&from&to&page&size` | List a customer's appointments | P2 (if time allows) |
| 6 | `GET /api/v1/dealerships`, `GET /api/v1/service-types` | Read-only catalogue for the test harness and demo | P2 |
| 7 | `/actuator/health`, `/actuator/prometheus`, `/v3/api-docs`, `/swagger-ui.html` | Operations and documentation | P1 |

## 3. `GET /api/v1/availability`

Answers: "At which start times could this service be booked?" The result is **advisory**; booking re-validates in the database (see `01-system-design.md` section 4).

**Query parameters**

| Name | Type | Required | Rules |
|---|---|---|---|
| `dealershipId` | integer | yes | must exist |
| `serviceTypeId` | integer | yes | must exist |
| `date` | `yyyy-MM-dd` | yes | dealership-local date; not in the past; within the booking window (A9) |
| `vehicleId` | integer | no | if present, start times where this vehicle already has a confirmed appointment are removed (A10) |

**200 OK** (full envelope shown here once; other endpoints show only `data`)

```json
{
  "success": true,
  "data": {
  "dealershipId": 1,
  "serviceTypeId": 2,
  "date": "2026-03-02",
  "timeZone": "Asia/Ho_Chi_Minh",
  "durationMinutes": 90,
  "bufferMinutes": 15,
  "slotGranularityMinutes": 15,
  "slots": [
    { "startAt": "2026-03-02T08:00:00+07:00", "endAt": "2026-03-02T09:30:00+07:00" },
    { "startAt": "2026-03-02T08:15:00+07:00", "endAt": "2026-03-02T09:45:00+07:00" }
  ]
  },
  "meta": { "correlationId": "7f3c...", "timestamp": "2026-03-01T10:15:30Z" }
}
```

- `data.slots` is an empty array (still `200`) when nothing is free.
- The query parameters are bound to the request DTO `AvailabilityRequest`; the body is built from `AvailabilityResponse` / `SlotResponse`.
- *(Caching step, not yet implemented: the endpoint currently always reads PostgreSQL.)* Response header `X-Cache: HIT | MISS` (visible in the benchmark). Cache key and rules: `01-system-design.md` section 6. Requests with `vehicleId` bypass the shared cache (their result is per-vehicle) and filter the cached result instead.

**A start time is listed when, for that interval**
1. It is on a 15-minute boundary in dealership-local time (A7), not in the past, and the whole appointment **including the buffer** fits inside that day's working hours (A6).
2. At least one active bay of the required type is free from `start` until `end + buffer` (A2, A4).
3. At least one active technician qualified for the service is free from `start` until `end` (A3).

**Algorithm (read path)**
1. Load working hours, bay candidates, qualified technicians (small, cacheable reference data).
2. One query loads that dealership's confirmed appointments overlapping the day window; group the busy intervals per bay and per technician and sort them.
3. For each aligned start, test "exists a bay with no overlapping interval" and "exists a technician with no overlapping interval". With sorted intervals this is a linear merge per resource, so the cost is O(slots × resources) with small constants, one database query per cache miss.
4. Per-slot independence is enough here: the pair (bay, technician) is chosen at booking time, and bay and technician are independent resources.

**Errors**

| Status | `code` | When |
|---|---|---|
| 400 | `VALIDATION_FAILED` / `INVALID_PARAMETER` | missing or malformed parameter |
| 404 | `RESOURCE_NOT_FOUND` | unknown dealership, service type or vehicle |
| 422 | `INVALID_BOOKING_REQUEST` | date in the past or beyond the booking window |
| 422 | `SERVICE_NOT_AVAILABLE_AT_DEALERSHIP` | the dealership has no bay of the required type or no qualified technician at all |
| 503 | `SERVICE_UNAVAILABLE` | database unavailable |

```
curl "http://localhost:8080/api/v1/availability?dealershipId=1&serviceTypeId=2&date=2026-03-02"
```

## 4. `POST /api/v1/appointments`

Books an appointment. The system assigns a bay and a technician (A1, A14).

**Headers:** `Idempotency-Key` (required), `Content-Type: application/json`, optional `X-Correlation-Id`.

**Request body**

```json
{
  "customerId": 10,
  "vehicleId": 25,
  "dealershipId": 1,
  "serviceTypeId": 2,
  "startAt": "2026-03-02T09:00:00+07:00"
}
```

| Field | Rules |
|---|---|
| `customerId`, `vehicleId`, `dealershipId`, `serviceTypeId` | positive integers; must exist; the vehicle must belong to the customer |
| `startAt` | must include an offset; 15-minute aligned in dealership-local time; not in the past; within the booking window; the whole service (with buffer) inside working hours |

**201 Created** with `Location: /api/v1/appointments/{id}` and body:

```json
{
  "id": "6b0c3d8e-6c5a-4a8e-9c0e-0a6b7d3f2a11",
  "status": "CONFIRMED",
  "customer":    { "id": 10, "fullName": "Nguyen Van A" },
  "vehicle":     { "id": 25, "vin": "1HGCM82633A004352", "make": "Honda", "model": "Accord" },
  "dealership":  { "id": 1, "name": "Keyloop Saigon Motors", "timeZone": "Asia/Ho_Chi_Minh" },
  "serviceType": { "id": 2, "code": "FULL_SERVICE", "name": "Full service", "durationMinutes": 90 },
  "serviceBay":  { "id": 4, "name": "Bay 2" },
  "technician":  { "id": 7, "fullName": "Tran Van B" },
  "startAt": "2026-03-02T09:00:00+07:00",
  "endAt":   "2026-03-02T10:30:00+07:00",
  "createdAt": "2026-03-01T10:15:30Z",
  "version": 0
}
```

**Idempotency semantics**

| Situation | Result |
|---|---|
| New key | Process normally. |
| Same key, same body, already completed | Return the appointment again (`201`) with header `Idempotent-Replayed: true`. It is the appointment **as it is now** (for example `CANCELLED` if cancelled since), not a frozen copy. No second appointment. |
| Same key, same body, still processing | `409` `REQUEST_IN_PROGRESS` (client should retry shortly). A claim still unfinished after 30 seconds is presumed abandoned (the server crashed) and can be taken over. |
| Same key, **different** body | `422` `IDEMPOTENCY_KEY_REUSED`. |
| Business conflict (`409` slot unavailable, `409` vehicle already booked) | The failure is stored (code and detail) and replayed, so a retry gets the same answer even if the slot has freed up meanwhile; use a new key to try again. |
| Validation or lookup error (`400`, `403`, `404`, `422`) | Not stored: the key is given back, so the client can correct the request and reuse the same key. |
| Key expired (default 24 h) | Treated as a new request. |

**Processing summary** (details: `01-system-design.md` sections 3.2 and 4): check the customer exists and owns the vehicle (`404`/`403`) → claim the idempotency key (a retry of a finished request ends here) → validate the time rules and find free candidates (`404`/`409`/`422`) → loop over free (bay, technician) pairs ordered by policy A14, **one short transaction per attempt** that first takes a per-dealership-day advisory lock, inserts the appointment and completes the key → the database exclusion constraints reject any overlap, and the loop moves to the next candidate → respond. (Invalidating the availability cache arrives with the caching step.)

The `Location` header points at `GET /api/v1/appointments/{id}` (section 5).

**Errors**

| Status | `code` | When |
|---|---|---|
| 400 | `VALIDATION_FAILED` / `MALFORMED_REQUEST` / `MISSING_HEADER` | bad body or missing `Idempotency-Key` |
| 404 | `RESOURCE_NOT_FOUND` | customer, vehicle, dealership or service type not found |
| 409 | `SLOT_UNAVAILABLE` | no free pair, including losing a race to a concurrent request |
| 409 | `VEHICLE_ALREADY_BOOKED` | the vehicle has an overlapping confirmed appointment |
| 409 | `REQUEST_IN_PROGRESS` | same key still being processed |
| 403 | `VEHICLE_NOT_OWNED` | the vehicle does not belong to `customerId` (the caller identity, see A12) |
| 422 | `INVALID_BOOKING_REQUEST` | past, misaligned, beyond window, outside working hours |
| 422 | `IDEMPOTENCY_KEY_REUSED` | same key, different body |
| 422 | `SERVICE_NOT_AVAILABLE_AT_DEALERSHIP` | no bay type or qualified technician exists at the dealership |
| 503 | `SERVICE_UNAVAILABLE` | database or connection pool unavailable (`Retry-After` header) |

```
curl -X POST http://localhost:8080/api/v1/appointments -H "Content-Type: application/json" -H "Idempotency-Key: 3f1b8f0e-9a53-4a52-9f3f-5d9d6f1c2b11" -d '{"customerId":10,"vehicleId":25,"dealershipId":1,"serviceTypeId":2,"startAt":"2026-03-02T09:00:00+07:00"}'
```

## 5. `GET /api/v1/appointments/{id}`

- **200** with the same body as above and an `ETag` equal to the `version` (conditional requests with `If-None-Match` and `304` are not implemented).
- **404** `RESOURCE_NOT_FOUND` for an unknown id; **400** `INVALID_PARAMETER` for a malformed UUID.
- Reads are always served from PostgreSQL (no cache): a user who just booked must see the record.

## 6. `POST /api/v1/appointments/{id}/cancel`

An **action resource** rather than `DELETE`, because the record is **kept** with status `CANCELLED` for audit (the exclusion constraints ignore it, so both resources become free at once).

- **Body:** none (an optional `reason` may be added later).
- **200 OK** with the updated appointment (`status: "CANCELLED"`).
- **Idempotent:** cancelling an already cancelled appointment returns `200` with the current state, so client retries are safe.
- **409** `APPOINTMENT_STATE_INVALID` if the appointment has already started or finished (it can no longer be cancelled).
- **404** if it does not exist.
- Concurrent cancels are guarded by `@Version`. On `OptimisticLockingFailureException` the service re-reads once; if it still conflicts, `409` `CONCURRENT_MODIFICATION`.
- After commit, the availability cache keys for that dealership and date are invalidated.

```
curl -X POST http://localhost:8080/api/v1/appointments/6b0c3d8e-6c5a-4a8e-9c0e-0a6b7d3f2a11/cancel
```

## 7. P2 endpoints (only if time allows)

- `GET /api/v1/appointments?customerId=10&status=CONFIRMED&from=...&to=...&page=0&size=20` – paginated, newest first, served by `idx_appointment_customer`. `size` is capped (max 100).
- `GET /api/v1/dealerships`, `GET /api/v1/service-types` – read-only lists so a reviewer can discover valid ids from Swagger UI.

## 8. Cross-cutting API behaviour

| Concern | Decision |
|---|---|
| Timeouts | Server-side statement timeout on queries; connection acquisition timeout short, returning `503` instead of queuing indefinitely (see D10). |
| Caching headers | Availability: `Cache-Control: no-store` towards clients (server-side Redis is the cache) and `X-Cache` for diagnostics. |
| Rate limiting | Not implemented; documented as future work (`429` with `Retry-After`). |
| Backward compatibility | Additive changes only within `/v1`; breaking changes go to `/v2`. |
| Security headers / CORS | Defaults; CORS closed by default. |

## 9. Implementation order and definition of done

Endpoints are built **one at a time**; each must meet the definition of done and be reviewed before the next begins.

| Step | Endpoint | Main things it proves |
|---|---|---|
| 1 | `GET /availability` | working hours and time zones, busy-interval logic, no-slot cases, cache (later step) |
| 2 | `POST /appointments` | exclusion constraints, retry over candidate pairs, idempotency, **the concurrency test** |
| 3 | `GET /appointments/{id}` | mapping, 404 |
| 4 | `POST /appointments/{id}/cancel` | `@Version`, idempotent cancel, slot becomes free again |
| 5 | P2 endpoints | only if time allows |

**Definition of done for each endpoint**
- Unit tests for the service logic (Mockito where the layer needs it).
- `@WebMvcTest` tests for the controller, including **every error mapping** it can produce.
- Integration tests with Testcontainers (real PostgreSQL, real Flyway migrations).
- OpenAPI updated and a cURL example in the README.
- Mutation-testing score checked for the core logic of that endpoint.
- A short entry in the AI collaboration log: what the AI proposed, what I changed, how I verified it.

## 10. Open points for your review

1. Cancel is a `POST .../cancel` (record kept), and cancelling twice returns `200`. Agree?
2. A replayed idempotent request returns the **original status** (201) with `Idempotent-Replayed: true`. Agree, or prefer `200` on replays?
3. `VEHICLE_NOT_OWNED` returns `403`. Because vehicle ids are sequential, a `403` reveals that the vehicle exists; with real authentication a production system may prefer `404` to avoid enumeration. Decision recorded: `403` for now.
4. Are the P2 endpoints (list, catalogue) worth keeping in scope?
