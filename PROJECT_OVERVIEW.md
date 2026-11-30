# Real-Time Chat Application — Project Overview

## Status

**Complete.** Every feature in section 2 is implemented; the exclusions are listed below. 177 tests, 96.1% line / 85.6% branch coverage, Docker image + compose, smoke test (`tools/stomp-demo`). Sections 1-11 below are the **original plan**; the built system differs in places (for example a `room_members` table, `messages.seq`, JWT on STOMP `CONNECT`). Run it: [README.md](README.md). Final design: [ARCHITECTURE.md](ARCHITECTURE.md), [DATABASE_DESIGN.md](DATABASE_DESIGN.md), [API_DOCUMENTATION.md](API_DOCUMENTATION.md).

### Milestones

| Milestone | Delivered | Tests after |
|---|---|---|
| M1 | Project setup, user registration (BCrypt) | not recorded |
| M2 | Login, HS256 JWT issuing | not recorded |
| M3 | JWT validation on requests, `GET /api/users/me` | not recorded |
| M4 | Chat rooms: create, list (offset paging), details | not recorded |
| M5 | Room membership: join/leave, member list, creator auto-joins | not recorded |
| M6 | WebSocket + STOMP, JWT on CONNECT, membership-checked SUBSCRIBE | not recorded |
| M7 | Live messaging, join/leave events, private errors | not recorded |
| M8 | REST history, keyset pagination on `seq` | not recorded |
| M9a | Case-insensitive usernames (V5), `ResponseEntityExceptionHandler`, STOMP token-expiry checks | not recorded |
| M9b | `?after=` gap-fill, outbound cutoff of stale/expired listeners, multi-sender test | not recorded |
| M9c | Docker, Actuator health, graceful shutdown, JaCoCo, smoke test, docs | 171 |
| M10 (extension) | Per-room commit ordering (`FOR UPDATE`), `BUSY` error, `@Order` on listeners, health test | 177 |

### Intentionally excluded

| Excluded | Why |
|---|---|
| Redis, Kafka, RabbitMQ, microservices, distributed WebSocket | Out of initial scope; single instance with the simple broker keeps the learning focus (scale-out path in ARCHITECTURE) |
| Refresh tokens / revocation | Learning scope; access token TTL is the only expiry |
| Rate limiting | Not needed for the learning goals; listed as a next step |
| Message edit/delete, read receipts, typing indicators, presence | Excluded initially, never needed |
| File sharing, private rooms/invites, complex permissions, end-to-end encryption | Excluded initially |
| TLS, CORS for browser REST clients | Left to a reverse proxy/deployment |

## 1. Objective

Build a backend application using **Java and Spring Boot** that allows multiple users to communicate in real time through chat rooms.

Users can join rooms, send messages, and receive messages instantly without refreshing the application.

The project focuses on learning Spring Boot fundamentals, REST APIs, WebSockets, database integration, and basic concurrency.

## 2. Core Features

### User Management
- Register a user.
- Login using email and password.
- Retrieve user profile.
- Identify users participating in a chat.

### Chat Rooms
- Create a chat room.
- Retrieve available chat rooms.
- Join and leave rooms.
- View room participants.

### Real-Time Messaging
- Send messages through WebSockets.
- Broadcast messages to everyone in a room.
- Display sender name and message timestamp.
- Notify users when someone joins or leaves.
- Maintain message ordering.

### Message History
- Persist messages in PostgreSQL.
- Retrieve previous messages through REST APIs.
- Support pagination when retrieving history.

## 3. Technology Stack

| Technology | Purpose |
|---|---|
| Java 21 | Programming language |
| Spring Boot | Backend framework |
| Spring WebSocket + STOMP | Real-time communication |
| Spring Security | Authentication and authorization |
| Spring Data JPA | Database operations |
| PostgreSQL | Data persistence |
| Maven | Dependency management |
| JUnit 5 + Mockito | Testing |

**Initial scope:** No Redis, Kafka, RabbitMQ, or microservices.

## 4. High-Level Architecture

```text
                Chat Clients
              (Multiple Users)
                     |
              HTTP REST + WebSocket
                     |
            Spring Boot Application
                     |
       +-------------+-------------+
       |             |             |
  REST Controllers  WebSocket   Services
       |             |             |
       +-------------+-------------+
                     |
                Repositories
                     |
                 PostgreSQL
                     |
          Users / Rooms / Messages
```

## 5. Database Design

Start with three tables.

### Users

| Column | Type |
|---|---|
| id | UUID |
| username | VARCHAR |
| email | VARCHAR |
| password_hash | VARCHAR |
| created_at | TIMESTAMP |

### Chat Rooms

| Column | Type |
|---|---|
| id | UUID |
| name | VARCHAR |
| created_by | UUID |
| created_at | TIMESTAMP |

### Messages

| Column | Type |
|---|---|
| id | UUID |
| room_id | UUID |
| sender_id | UUID |
| content | TEXT |
| created_at | TIMESTAMP |

A room membership table can be introduced later to track which users belong to which rooms.

## 6. REST API Design

| Method | Endpoint | Purpose |
|---|---|---|
| POST | `/api/auth/register` | Register |
| POST | `/api/auth/login` | Login |
| POST | `/api/rooms` | Create room |
| GET | `/api/rooms` | List rooms |
| GET | `/api/rooms/{id}` | Room details |
| GET | `/api/rooms/{id}/messages` | Message history |
| GET | `/api/users/me` | Current user |

## 7. WebSocket Design

Use Spring's STOMP messaging support.

| Destination | Operation |
|---|---|
| `/app/chat/{roomId}` | Send a message |
| `/topic/rooms/{roomId}` | Receive room messages |
| `/topic/rooms/{roomId}/events` | Receive join/leave events |

### Example Workflow

1. User A connects to the WebSocket endpoint.
2. User A subscribes to `/topic/rooms/123`.
3. User B joins the same room.
4. User B sends a message to `/app/chat/123`.
5. Spring Boot processes and persists the message.
6. The server broadcasts it to `/topic/rooms/123`.
7. Both users receive the message instantly.

## 8. Development Phases

### Phase 1 — Spring Boot Fundamentals
- Create the Spring Boot project.
- Configure PostgreSQL.
- Implement entities and repositories.
- Create services and REST controllers.

### Phase 2 — User Authentication
- Implement registration.
- Implement password hashing.
- Implement login.
- Add JWT authentication.

### Phase 3 — Chat Rooms
- Implement room creation.
- Implement room listing.
- Implement room membership.

### Phase 4 — WebSockets
- Configure WebSocket connections.
- Implement STOMP subscriptions.
- Implement message sending.
- Implement message broadcasting.

### Phase 5 — Message Persistence
- Save messages in PostgreSQL.
- Implement message history.
- Add pagination.

### Phase 6 — Testing and Improvements
- Test multiple concurrent users.
- Test authorization.
- Test reconnection.
- Verify message ordering.

## 9. Concepts to Learn

| Concept | Where It Is Used |
|---|---|
| Dependency Injection | Services and repositories |
| DTOs | REST and WebSocket payloads |
| JPA / Hibernate | Database persistence |
| Bean Validation | Input validation |
| Spring Security | User authentication |
| JWT | Securing connections |
| WebSockets | Real-time communication |
| STOMP | Message routing |
| Transactions | Persisting messages |
| Pagination | Message history |
| JUnit / Mockito | Automated testing |

## 10. Scope Boundaries

Keep the first version deliberately simple.

### Include
- Multiple users.
- Multiple chat rooms.
- Text messages.
- Message history.
- Basic authentication.
- Real-time message delivery.

### Exclude Initially
- File sharing.
- Complex room permissions.
- Message editing and deletion.
- Typing indicators.
- Read receipts.
- End-to-end encryption.
- Distributed WebSocket infrastructure.

## 11. Expected Outcome

A working, database-backed real-time chat backend that demonstrates:

- Spring Boot application architecture.
- REST API development.
- WebSocket communication.
- Authentication and authorization.
- PostgreSQL persistence.
- Basic concurrency handling.
- Automated testing.

**Primary learning objective:** Understand how a Spring Boot backend handles HTTP requests, maintains real-time connections, routes messages, manages users, and persists data.
