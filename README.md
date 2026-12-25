# Mini Ad Blocker (DNS Sinkhole)

A lightweight, zero-dependency Java UDP DNS sinkhole that blocks ad and tracking domains locally (`0.0.0.0` / `::`) while forwarding allowed queries to an upstream DNS resolver with in-memory caching.

## Key Features

- **Local UDP DNS Sinkhole:** Listens on `127.0.0.1:5053` and handles `A` (IPv4) and `AAAA` (IPv6) DNS queries.
- **Subdomain-Aware Blocklist:** Matches exact domains and all subdomains listed in `src/blocklist.txt` (for example, blocking `doubleclick.net` also blocks `ad.doubleclick.net`).
- **In-Memory Response Cache:** Caches upstream DNS responses for 60 seconds keyed by `domain:qType` and rewrites the 2-byte DNS transaction ID per client request.
- **Interactive Server Console:** Supports `stats`, `block <domain>`, `unblock <domain>`, `reload`, and `exit` commands at runtime without restarting.
- **Query Logging:** Prints timestamped query results (`BLOCKED`, `CACHE HIT`, `FORWARDED`, or `TIMEOUT`) with latency and client IP to stdout and appends them to `src/dns_log.txt`.
- **Interactive Test Client:** Includes `DnsTestClient` for sending interactive `A` record lookups to `127.0.0.1:5053`.

## Tech Stack

- **Language:** Java (standard library only: `java.io`, `java.net`, `java.nio.file`, `java.time`, `java.util`, `java.util.concurrent`)
- **Protocol:** Raw DNS over UDP (`DatagramSocket`)

## Project Structure

```text
Mini_ad_blocker/
└── src/
    ├── DnsSinkhole.java     # UDP DNS sinkhole server, cache, logger, and console CLI
    ├── DnsTestClient.java   # Interactive CLI client for testing IPv4 DNS resolution
    ├── blocklist.txt        # Newline-delimited domain blocklist
    └── dns_log.txt          # Append-only query log generated at runtime
```

## Prerequisites

- **JDK 11 or higher** (`DnsTestClient.java` uses `ByteArrayOutputStream.writeBytes`, introduced in Java 11).
- Network access to `8.8.8.8:53` for forwarding non-blocked DNS queries.

## Installation & Setup

Navigate to the `src` directory and compile both Java source files (`DnsSinkhole` reads `blocklist.txt` and writes `dns_log.txt` relative to the current working directory):

```bash
cd src
javac DnsSinkhole.java DnsTestClient.java
```

## Usage / Running Locally

### 1. Start the DNS Sinkhole

Run `DnsSinkhole` from the `src` directory:

```bash
java DnsSinkhole
```

Startup output:

```text
Loaded 3 blocked domain(s).
DNS Sinkhole running on port 5053
Commands: stats | block <domain> | unblock <domain> | reload | exit
```

### 2. Query with `DnsTestClient`

In a second terminal inside `src`:

```bash
java DnsTestClient
```

Example session:

```text
Enter domain (or exit): google.com
-> google.com resolved to 142.250.193.78 (71.02 ms)

Enter domain (or exit): ads.google.com
-> ads.google.com resolved to 0.0.0.0 (0.47 ms)

Enter domain (or exit): exit
```

Corresponding `DnsSinkhole` log output (stdout and `src/dns_log.txt`):

```text
[12:42:41] FORWARDED A    google.com                 71.02 ms  (client: 127.0.0.1)
[12:42:58] BLOCKED   A    ads.google.com              0.47 ms  (client: 127.0.0.1)
```

### Server Console Commands

| Command | Description |
| --- | --- |
| `stats` | Displays total, blocked, cached, and forwarded query counts, plus blocklist size. |
| `block <domain>` | Adds `<domain>` to the in-memory blocklist and evicts matching cached entries. |
| `unblock <domain>` | Removes `<domain>` from the in-memory blocklist. |
| `reload` | Clears the in-memory blocklist and cache, then reloads `blocklist.txt` from disk. |
| `exit` | Stops the server and closes the UDP socket. |

> **Note:** `block` and `unblock` only modify the active in-memory set. Edit `src/blocklist.txt` to persist changes across restarts.

## Configuration

### Blocklist (`src/blocklist.txt`)

List one domain per line. Empty lines and lines beginning with `#` are ignored. Matching is case-insensitive.

```text
doubleclick.net
ads.google.com
facebook.com
```

### Server Constants (`src/DnsSinkhole.java`)

Configuration is defined as static constants in `DnsSinkhole.java` (recompile after modifying):

| Constant | Default | Purpose |
| --- | --- | --- |
| `PORT` | `5053` | Local UDP port bound on `127.0.0.1`. |
| `UPSTREAM_DNS` | `8.8.8.8` | Upstream DNS resolver IP for allowed queries. |
| `UPSTREAM_PORT` | `53` | Upstream DNS UDP port. |
| `CACHE_TTL_MS` | `60_000` | In-memory cache TTL in milliseconds (60 seconds). |
| `BLOCKLIST_FILE` | `blocklist.txt` | Relative path to the domain blocklist file. |
| `LOG_FILE` | `dns_log.txt` | Relative path to the append-only query log file. |

## Troubleshooting

- **Missing blocklist warning (`No blocklist.txt found. Starting empty.`):** Ensure you run `java DnsSinkhole` from inside the `src` directory where `blocklist.txt` resides.
- **Query timeouts (`TIMEOUT` in logs or `Timeout: no reply from server on port 5053`):** Verify `DnsSinkhole` is running on `127.0.0.1:5053` and that outbound UDP traffic to `8.8.8.8:53` is reachable (upstream timeout is 3000 ms).
