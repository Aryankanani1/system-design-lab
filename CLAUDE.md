# System design lab

I am learning system design by building each component myself in Java 21 + Spring Boot 3, run with Docker Compose.

## Rules
- I am learning: explain design decisions and trade-offs before writing code.
- Scaffold and boilerplate are fine; for core algorithms (load balancing, LRU, rate limiting, the broker), let me write them first, then review.
- Plain Java for core logic, Spring Boot only for services and HTTP shells.
- Every component gets JUnit 5 tests; use Testcontainers for Postgres and Redis.
- Point out how real systems (Nginx, HAProxy, Envoy, Redis, Kafka) solve the same problem.

## Layout
- Maven multi-module: the root `pom.xml` lists one module per component.
- `docker-compose.yml` at the root runs everything; Dockerfiles build from the repo root.
- `notes/NN-component.md`: my notes per step (what I built, trade-offs, numbers).

## Roadmap
0 Backend services, 1 L4 LB, 2 L7 LB, 3 DB basics, 4 Cache, 5 Rate limiter,
6 API gateway, 7 Message queue, 8 Deeper DB, 9 Microservices capstone.
Current step: 0 (backend-service built; next: Step 1, L4 load balancer in a new `l4-load-balancer` module)
