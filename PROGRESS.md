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
   - **9b.** Reconnect gap-fill (`?after=`), outbound cutoff of stale/expired listeners, multi-sender ordering test — IN PROGRESS
   - **9c.** Authorization tests, Docker — TODO
