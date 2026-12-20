# System design lab

Building load balancers, caches, a gateway, a rate limiter and a message queue by hand, in Java 21.

## Step 0: backend-service

A small stateless Spring Boot service. Every later step routes to it, caches it or protects it.

| Endpoint | What it does |
| --- | --- |
| `GET /hello` | Fast. Returns the instance id, hostname, request number and thread |
| `GET /users/{id}` | Slow: sleeps 100–300 ms to stand in for a database (Step 3 replaces it). `id <= 0` returns 404 |
| `GET /health` | `{"status":"UP", ...}` for load balancer health checks |

### Run it

Needs Java 21, Maven and Docker.

```bash
# 1. Build and run the tests
mvn verify

# 2. Run one copy locally (port 8080)
mvn -pl backend-service spring-boot:run
curl localhost:8080/hello

# 3. Run three copies in Docker (ports 9001-9003)
docker compose up --build -d
curl localhost:9001/hello
curl localhost:9002/hello
curl localhost:9003/hello
```

If `java -version` shows Java 8, point `JAVA_HOME` at your Java 21 install first (Spring Boot 3 needs 17+).

### Experiments before you move on

1. **See which instance answers.** Call each port and compare `instance` in the response.
2. **Kill one copy.** `docker stop backend-2`, then call all three ports. One fails, the other two still answer. That failure is what the Step 1 load balancer will hide.
3. **Graceful shutdown.** Give backend-1 a 5-second delay (add `MIN_DELAY_MS: 5000` and `MAX_DELAY_MS: 5000` under its `environment` in `docker-compose.yml`, then `docker compose up -d backend-1`). Start a request and stop the container while it runs:
   `curl localhost:9001/users/1 & sleep 1; docker stop backend-1` — the request still completes, because `server.shutdown: graceful` lets it finish. Remove the two lines afterwards.
4. **Virtual threads.** Look at `thread` in `/hello`: it starts with `VirtualThread`. Set `spring.threads.virtual.enabled: false`, rebuild, and compare.
5. **Baseline numbers.** With [wrk](https://github.com/wg/wrk) or k6, load one instance and write down requests/second and latency:
   `wrk -t4 -c100 -d30s http://localhost:9001/users/1`
   With a 100–300 ms delay, average latency should sit near 200 ms. Note it in `notes/00-backend-service.md`.

### Done when

- `mvn verify` passes.
- Ports 9001, 9002 and 9003 each answer with their own instance id.
- Stopping one container leaves the other two answering.

Back up: `docker compose up -d backend-2` restarts a stopped copy; `docker compose down` stops all of them.
