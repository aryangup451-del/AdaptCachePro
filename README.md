# AdaptCache Pro

[![Build and Publish Container Image](https://github.com/aryangup451-del/AdaptCachePro/actions/workflows/deploy.yml/badge.svg)](https://github.com/aryangup451-del/AdaptCachePro/actions/workflows/deploy.yml)
[![Java 21](https://img.shields.io/badge/Java-21%20(Virtual%20Threads)-ED8B00?logo=openjdk&logoColor=white)](https://openjdk.org/projects/jdk/21/)
[![Zero Dependencies](https://img.shields.io/badge/Runtime%20Deps-Zero%20(100%25%20JDK)-22c55e)](#highlights)
[![Tests](https://img.shields.io/badge/JUnit%205-95%20Passing-25A162?logo=junit5&logoColor=white)](#tests)
[![Open in GitHub Codespaces](https://github.com/codespaces/badge.svg)](https://codespaces.new/aryangup451-del/AdaptCachePro)

**Zero-dependency Java 21 adaptive HTTP reverse proxy &amp; distributed cache engineered with virtual threads, custom lock-guarded priority-LRU/CACS eviction, RFC 5861 resilience, and real-time workload classification.**

AdaptCache Pro sits in front of upstream services and profiles every cache key's request stream over bounded circular ring buffers — computing rolling arrival rate (`λ`) and inter-arrival coefficient of variation (`CV = σ / μ`) in `O(1)` space to classify keys dynamically into **Hot**, **Bursty**, or **One-Shot** traffic and mutate TTL, background refresh, *Stale-While-Revalidate*, and eviction priority on the fly.

---

## Quick Start (3 Commands)

### Option A — Docker Compose (Containerized Proxy + Origin)
```bash
git clone https://github.com/aryangup451-del/AdaptCachePro.git
cd AdaptCachePro
docker compose -f deploy/docker-compose.yml up --build
```

### Option B — Local JDK 21 (Zero External Libraries)
```bash
./scripts/fetch-libs.sh              # one-time: downloads dev-only JUnit 5 & JMH jars
./scripts/run.sh                     # starts Origin (:9000) + Adaptive Proxy (:8080)
./scripts/workload.sh 3000 100 64    # drives 3,000 Zipfian requests across 64 concurrent clients
```

Inspect live cache decisions, rolling `p50`/`p95`/`p99` latencies, and cloud cost savings:
```bash
curl -i http://localhost:8080/hot/item-1     # X-Cache: MISS -> HIT, X-Traffic-Class: HOT
curl http://localhost:8080/_stats.json       # structured JSON telemetry + latency percentiles
curl http://localhost:8080/metrics           # Prometheus scrape endpoint
```

---

## System Architecture

```mermaid
flowchart LR
    C["Concurrent Clients"] --> P["ProxyServer :8080<br/>(Java 21 Virtual Threads)"]
    P --> KG["KeyGenerator<br/>(Canonical 64-bit FNV-1a)"]
    P --> TC["TrafficClassifier<br/>(Per-Key RingBuffer: λ, σ²)"]
    TC --> APE["AdaptivePolicyEngine<br/>(Dynamic TTL / SWR / Priority)"]
    P --> LRU["LRUCache + EvictionPolicy<br/>(Priority-LRU / LFU / CACS + TinyLFU)"]
    P -->|Cache Miss / Async SWR| RING["ConsistentHashRing<br/>(Virtual-Node Peer Sharding)"]
    RING -->|Peer Forward / Hop Guard| PEER["Cluster Peer Proxy"]
    RING -->|Owner Fetch / ETag 304| O["OriginServer :9000<br/>(+ ChaosController Faults)"]
    P --> TEL["TelemetryEndpoints<br/>(/stats, /_stats.json, /metrics)"]
```

### Core Engineering Highlights

| Subsystem | Implementation Details |
|---|---|
| **Concurrency Model** | `Executors.newVirtualThreadPerTaskExecutor()` — dedicated lightweight Java 21 virtual thread per HTTP exchange without thread-pool starvation. |
| **Storage &amp; Eviction** | Hand-built `ConcurrentHashMap` + intrusive `DoublyLinkedList` guarded by `ReentrantReadWriteLock`; pluggable **Priority-LRU**, **LFU**, and **CACS** eviction with **TinyLFU** admission filtering and eager eviction on live capacity shrink. |
| **Canonical Cache Keys** | 64-bit FNV-1a hashing over normalized HTTP method, scheme, host, custom non-default ports (`80`/`443` stripped), path, and sorted non-empty query parameters. |
| **Statistical Classifier** | Per-key bounded `RingBuffer` tracking rolling req/min (`λ`) and inter-arrival variance (`σ²`) to promote/demote keys across `HOT`, `BURSTY`, and `ONE_SHOT`. |
| **RFC 5861 &amp; 7232 Semantics** | Async background `stale-while-revalidate` refresh, bounded `stale-if-error` origin-outage fallback (`Warning: 111`, `503` post-window), and `If-None-Match` → `304 Not Modified` revalidation. |
| **Cluster Sharding** | Thread-local `SHA-256` virtual-node `ConsistentHashRing` with collision-safe node removal and `X-AdaptCache-Peer-Hop` forwarding loop protection. |
| **Lock-Free Telemetry** | Power-of-two atomic ring buffers computing rolling `p50` / `p95` / `p99` latencies, exposed via `/stats`, `/_stats.json`, and Prometheus `/metrics`. |

---

## Adaptive Traffic Policy

| Traffic Class | Online Detection Rule | Assigned TTL | Stale-While-Revalidate | Eviction Priority |
|---|---|---|---|---|
| **HOT** | High `λ`, low inter-arrival variance (`CV < 0.8`) | `300 s` | Proactive async refresh before expiry | **Priority 3** (protected from scan pollution) |
| **BURSTY** | Spiky/clustered arrivals (`CV ≥ 0.8`) | `60 s` | `60 s` (RFC 5861 non-blocking stale serve) | **Priority 2** |
| **ONE_SHOT** | `≤ 2` observations in rolling window | `10 s` | None | **Priority 1** (first eviction victim) |

When the cache reaches capacity, victim selection scans near the LRU tail for the lowest-priority entry rather than blindly evicting the LRU head — preventing a sudden flood of one-shot scan URLs from thrashing resident hot keys.

---

## Benchmarks &amp; Policy Evaluation

Deterministic head-to-head evaluation (`./scripts/eval.sh 64 20000 500` — **20,000 Zipfian requests**, **500 distinct keys**, tight **64-entry cache capacity** = 12.8% working-set footprint):

| Policy | Hit Ratio | Origin Requests Avoided | Tail Latency Behavior | Key Takeaway |
|---|---|---|---|---|
| **No-Cache Baseline** | `0.0%` | `0 / 20,000` | Bound by upstream RTT &amp; 5xx spikes | 100% origin compute &amp; egress cost |
| **Standard Priority-LRU** | `61.4%` | `12,280 / 20,000` | Sub-ms hits; scan spikes evict warm keys | Protects `HOT` keys over `ONE_SHOT` scans |
| **TinyLFU + LRU** | `61.4%` | `12,280 / 20,000` | Rejects one-hit wonders at admission gate | Prevents cache pollution on skewed streams |
| **CACS (Context-Aware)** | `62.2%` | `12,440 / 20,000` | Prioritizes high-latency &amp; predicted keys | `+0.8 pp` over LRU via 6-signal composite score |
| **Pure LFU** | `65.2%` | `13,040 / 20,000` | Highest stationary Zipfian hit rate | Optimal on static popularity; slower to adapt on regime shifts |

Run JMH hot-path microbenchmarks (`KeyGenerator`, `LRUCache`, `TrafficClassifier`) locally:
```bash
./scripts/bench.sh
```

---

## Chaos Engineering &amp; Fault Injection

Origin exposes a live fault-injection API (`ChaosController`) to verify proxy resilience under upstream brownouts and outages:

```bash
curl -X POST http://localhost:9000/_chaos --data "mode=DEGRADED"   # +150ms latency, 25% 5xx, 5% drops
curl -X POST http://localhost:9000/_chaos --data "mode=DOWN"       # 100% upstream 5xx outage
curl -X POST http://localhost:9000/_chaos --data "mode=CLEAN"      # restore normal origin operation
```

- **Cached key within `stale-if-error` window (`3600s` default):** Proxy serves `200 OK` stale payload with `Warning: 111 - "Revalidation Failed"`.
- **Expired beyond `stale-if-error` window or uncached key:** Proxy fails fast with `503 Service Unavailable` + `Retry-After`.

---

## Tests

**95 JUnit 5 tests across 21 test suites**, compiled strictly with `javac --release 21 -Xlint:all` — covering canonical port/query hashing, concurrent LRU &amp; eager capacity shrinking, ring-buffer variance math, workload classification transitions, CACS/LFU/TinyLFU eviction, consistent-hash ring remapping, EWMA predictive warming, rolling `p50`/`p95`/`p99` JSON/Prometheus telemetry, and end-to-end HTTP proxy + chaos integration:

```bash
./scripts/test.sh                                              # Linux / macOS
powershell -ExecutionPolicy Bypass -File .\scripts\test.ps1    # Windows PowerShell
```

---

## Configuration

All runtime parameters are defined in `AdaptCacheConfig` and overridable via environment variables:

| Environment Variable | Default | Description |
|---|---|---|
| `PROXY_PORT` / `ORIGIN_PORT` | `8080` / `9000` | Proxy and built-in origin listen ports |
| `CACHE_CAPACITY` | `1024` | Maximum resident cache entries |
| `EVICTION_POLICY` | `priority-lru` | `priority-lru` \| `lfu` \| `cacs` |
| `ADMISSION_POLICY` | `always` | `always` \| `tinylfu` |
| `OBSERVATION_WINDOW_MS` | `60000` | Rolling traffic classification window |
| `BURSTY_CV_THRESHOLD` | `0.8` | Coefficient-of-variation threshold for `BURSTY` traffic |
| `HOT_TTL_SECONDS` / `BURSTY_TTL_SECONDS` / `ONE_SHOT_TTL_SECONDS` | `300` / `60` / `10` | Per-class adaptive TTLs |
| `BURSTY_SWR_SECONDS` / `STALE_IF_ERROR_SECONDS` | `60` / `3600` | RFC 5861 `stale-while-revalidate` and `stale-if-error` windows |
| `SELF_TUNING_ENABLED` | `false` | Autonomous closed-loop TTL/capacity controller targeting hit-ratio goals |

---

## Project Layout

```text
src/com/adaptivecache/
├── Main.java                        # CLI entrypoint (server | origin | proxy | workload | eval)
├── config/AdaptCacheConfig.java     # Env-driven runtime configuration
├── core/                            # KeyGenerator (64-bit FNV-1a), CacheEntry, CacheNode, DoublyLinkedList
├── cache/LRUCache.java              # RWLock-guarded O(1) cache with pluggable eviction & admission
├── classifier/                      # RingBuffer, TrafficClass, TrafficClassifier (λ, σ²)
├── policy/                          # AdaptivePolicyEngine + PriorityAwareLru / Lfu / Cacs / TinyLfu
├── cluster/ConsistentHashRing.java  # Virtual-node SHA-256 ring for distributed proxy peers
├── predict/ & warming/ & tuning/    # EWMA demand predictor, top-K warmer, self-tuning controller
├── explain/ & green/                # Per-key retention explainer (/_explain) & JMX energy/CO2 monitor
├── proxy/ProxyServer.java           # Virtual-thread HTTP reverse proxy & peer hop forwarding
├── origin/                          # Built-in OriginServer + ChaosController fault injection
├── stats/ & telemetry/              # Lock-free latency percentiles, CostModel, /stats, /_stats.json, /metrics
└── eval/ & workload/                # Deterministic Zipfian benchmark harness & synthetic load client
test/com/adaptivecache/              # 95 JUnit 5 unit & end-to-end integration tests
bench/com/adaptivecache/             # JMH hot-path microbenchmarks
deploy/                              # Multi-stage Dockerfile (-Xlint:all), docker-compose.yml, K8s manifests
```
