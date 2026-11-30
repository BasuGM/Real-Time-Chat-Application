# Progress

## Milestones

1. **Project setup + user registration** — DONE
2. **Login + JWT authentication** — DONE
3. **Spring Security integration (protected endpoints, `GET /api/users/me`)** — DONE
4. **Chat rooms (create / list / details)** — DONE
5. **Room membership (join / leave / list participants; creator auto-joins)** — DONE
6. **WebSocket + STOMP + JWT on CONNECT** — DONE
7. **Live messaging (persist + broadcast + join/leave events, private errors)** — DONE
8. **Message history pagination (REST, keyset cursor on `seq`)** — DONE
9. Hardening, split into:
   - **9a. Deferred fixes** (case-insensitive usernames, `ResponseEntityExceptionHandler`, token expiry on open STOMP sessions) — DONE
   - **9b.** Reconnect gap-fill (`?after=`), outbound cutoff of stale/expired listeners, multi-sender ordering test — DONE
   - **9c.** Docker (multi-stage image, compose with health checks), Actuator health + graceful shutdown, live smoke test (`tools/stomp-demo`), JaCoCo, final docs — DONE

## Status: all milestones complete

Optional milestone 10 (done): per-room commit ordering via `SELECT ... FOR UPDATE` on the room row (`BUSY` on lock timeout), `@Order` on the membership-cache and broadcaster listeners, health integration test. Gap-fill limitation removed from ARCHITECTURE. +6 tests.

Total: **177 tests**, 0 failures (`./mvnw verify`). JaCoCo: 94.4% lines / 85.8% branches overall; `service` package 99.2% / 91.7%.

| Area | Tests |
|---|---|
| Controllers (Auth 14, Message 14, Room 17, User 3) | 48 |
| Services (Auth 3, Jwt 3, Membership 10, Message 12, Room 5, User 6) | 39 |
| STOMP/WebSocket units (StompAuthInterceptor 22, OutboundAccessInterceptor 6, RoomMembershipCache 3, StompSessionRegistry 1, WebSocketExceptionHandler 1) | 33 |
| Integration, Testcontainers (Auth 17, Membership 7, Room 6, WebSocket 7, ChatMessaging 6, MessageHistory 3, ReconnectAndOrdering 7, RoomLock 4) | 57 |

Plus the live smoke test `tools/stomp-demo/smoke.mjs` against the Docker containers (not part of `mvnw test`).
