# Oracle XE + JDBC Performance Spike

## Goal

Find out whether a single pod, constrained by Oracle XE's own resource
restrictions, can sustain **3,000 req/sec** calling a stored procedure over
JDBC.

**Status: cleared 3k, ceiling not yet found.** First real run (on
GitHub Actions, see "Running the real test" below) sustained 5,000
req/sec - the top of the tested range - with 0% errors. Next: push the
ramp further to actually find where it breaks.

## The pod under test

`routes/perf-api.yaml` is a Camel JBang app (`perf-api` service) exposing
`GET /perf/{id}/{name}`, which calls `get_perf_data` over JDBC through a
HikariCP-pooled `DataSource` and returns the resulting rows as JSON. This
is deliberately the thinnest possible wrapper - the point is to measure
JDBC/Oracle overhead, not add any of its own.

**Why pooled, not a raw `DriverManager` connection per request:** pooling
wasn't part of the original ask, it's a modeling choice. Without it, every
request pays for a fresh TCP connection + auth handshake to Oracle, and at
any real throughput that stops measuring "can the SP + pod handle load"
and starts measuring "how fast can Oracle open and tear down connections"
instead - a different, much lower number, and not how any real service
talking to Oracle would be built. HikariCP is the standard pool for this.
Pool size is configurable via `DB_POOL_SIZE` (see the GitHub Actions
section below) so its effect on the ceiling can be explored directly
rather than assumed away. If the no-pool number is ever wanted too, that
would need a second route/mode - not built here.

## The stored procedure

`init/01_create_perf_proc.sql` creates `get_perf_data`:

```sql
get_perf_data(p_id IN NUMBER, p_name IN VARCHAR2, p_cursor OUT SYS_REFCURSOR)
```

It opens a `REF CURSOR` over three hardcoded rows derived from the two
input args (`FROM dual`, no tables) - deliberately trivial, since the
point of this spike is call/connection overhead under JDBC, not query cost.

## Apple Silicon: this needs a real x86_64 VM, not Docker Desktop's default emulation

Oracle has never built an ARM port of XE. On an Apple Silicon Mac this
causes two different failure modes depending on *how* the x86_64 image
gets emulated:

- **Docker Desktop's default emulation, or Colima's default `vz` VM type
  with Rosetta/binfmt** - this is *process-level* instruction translation.
  Oracle XE's single-instance license check fails under it every time,
  with:
  ```
  ORA-00442: Oracle Database Express Edition (XE) single instance violation error
  ORA-27300/27301/27302 ... sxecheck4
  ```
  This is a known, unfixable-by-flags limitation
  ([gvenzl/oci-oracle-xe#175](https://github.com/gvenzl/oci-oracle-xe/issues/175)) -
  the syscall semantics the check relies on come back subtly wrong through
  a translation layer.
- **Colima with `--vm-type qemu`** - this is *full-system* emulation: QEMU
  emulates an entire x86_64 machine with a genuine x86_64 kernel inside it,
  so there's no syscall-translation mismatch. This works.

### One-time setup

```bash
brew install qemu lima-additional-guestagents

# A second, separate colima profile - doesn't touch your default instance.
colima start --profile oracle-x86 --arch x86_64 --vm-type qemu --cpu 4 --memory 6 --disk 20
```

This registers a `colima-oracle-x86` Docker context alongside your existing
one(s). Starting it switches your *current* `docker` context to it -
switch back with `docker context use colima` (or whatever your main
profile's context is called) if you don't want every subsequent `docker`
command silently targeting this VM.

### Day to day

```bash
# Target the x86_64 VM explicitly for everything in this directory. The
# .macos.yml override works around a JVM JIT crash under Colima's
# full-system QEMU emulation (see below) - not needed on real hardware.
docker --context colima-oracle-x86 compose -f docker-compose.yml -f docker-compose.macos.yml up -d
docker --context colima-oracle-x86 compose logs -f oracle-xe   # first startup takes a few minutes
./test-proc.sh
curl http://localhost:8081/perf/100/widget
docker --context colima-oracle-x86 compose -f docker-compose.yml -f docker-compose.macos.yml down -v

# Stop the VM entirely when not in use (it holds 6GB RAM / 4 CPUs):
colima stop --profile oracle-x86
```

### A second emulation issue: JVM JIT crashes under QEMU

Separately from Oracle XE's own single-instance check, the `perf-api`
JVM itself can crash with a `SIGSEGV` inside the C2 JIT compiler
(`LambdaFormEditor$TransformKey`) when running under Colima's full-system
QEMU emulation - a known QEMU TCG/JIT interaction issue, unrelated to
Oracle. `docker-compose.macos.yml` sets
`JAVA_TOOL_OPTIONS=-XX:TieredStopAtLevel=1` (C1-only, no C2) to avoid it.
This is fine for correctness checks but makes the JVM slower than normal,
on top of the emulation overhead already present - **another reason
throughput numbers from this local setup are meaningless, only use it to
confirm the request/response plumbing is correct.**

If you've already pulled `gvenzl/oracle-xe:21-faststart` for `linux/amd64`
into another Docker context (e.g. while first hitting the ARM failure
above), it's much faster to transfer that image than to re-pull it through
the VM's (slow, QEMU usermode) networking:

```bash
docker --context <other-context> save gvenzl/oracle-xe:21-faststart -o /tmp/oracle-xe-image.tar
docker --context colima-oracle-x86 load -i /tmp/oracle-xe-image.tar
rm /tmp/oracle-xe-image.tar
```

## Important caveat: no throughput numbers from the local Colima VM

The distinction that matters here is **same-architecture hardware
virtualization (near-native speed) vs. cross-architecture software
emulation (every instruction interpreted/translated)** - not "virtualized
vs. bare metal". GitHub Actions runners are themselves VMs, not bare
metal, but they're x86_64 VMs on x86_64 hosts using hardware
virtualization extensions (VT-x), so guest instructions run essentially
natively. That's an entirely different thing from Colima's QEMU `--vm-type
qemu` setup here, which is x86_64 *emulated in software* on an arm64 host
(QEMU's TCG interprets every instruction) - that overhead is what makes
numbers from the local setup meaningless, not virtualization itself. It's
also what caused both correctness bugs documented above (Oracle's
single-instance check, the JVM JIT crash): TCG-interpreted code doesn't
always behave identically to the real silicon it's emulating.

This setup is for getting the DB/SP/JDBC wiring correct during local
development only. The actual throughput test needs to run somewhere the
x86_64 code executes natively or under hardware-assisted virtualization -
a plain x86_64 CI runner (see below) or the project's existing k8s lab
environment both qualify; Colima's QEMU emulation on this Mac does not.

## Running the real test on a Linux x86_64 machine (e.g. an AWS EC2 box)

This is the simplest option if you have one available - genuinely native
x86_64, no Colima/QEMU/context juggling, no JIT workaround, no GitHub
Actions round-trip. Just plain Docker and k6.

1. Get the code onto the machine (clone the repo, or `git fetch` + switch
   to this branch if it's already cloned):
   ```bash
   git clone <repo-url> && cd domain-apis
   git checkout spike/oracle-jdbc-perf
   cd spikes/oracle-jdbc-perf
   ```
2. Make sure Docker + the Compose plugin are installed (`docker compose
   version` should work). If not, follow Docker's install guide for your
   distro - on Amazon Linux 2023: `sudo dnf install -y docker &&
   sudo systemctl enable --now docker && sudo usermod -aG docker $USER`
   (log out/in or `newgrp docker` after), then install the Compose plugin
   per [Docker's docs](https://docs.docker.com/compose/install/linux/).
3. Bring the stack up - no `docker-compose.macos.yml` override here, that
   file is Apple-Silicon-only:
   ```bash
   docker compose up -d
   docker compose logs -f oracle-xe   # first startup takes a few minutes
   ```
4. Wait for `perf-api` to report healthy, then sanity-check it:
   ```bash
   until [ "$(docker inspect oracle-jdbc-perf-api --format '{{.State.Health.Status}}' 2>/dev/null)" = healthy ]; do sleep 5; done
   curl http://localhost:8081/perf/100/widget
   ```
5. Install k6 and run the load test:
   ```bash
   # Debian/Ubuntu:
   curl -s https://dl.k6.io/key.gpg | sudo gpg --dearmor -o /usr/share/keyrings/k6-archive-keyring.gpg
   echo "deb [signed-by=/usr/share/keyrings/k6-archive-keyring.gpg] https://dl.k6.io/deb stable main" | sudo tee /etc/apt/sources.list.d/k6.list
   sudo apt-get update && sudo apt-get install -y k6

   # Amazon Linux / RHEL / Fedora:
   sudo dnf install -y https://dl.k6.io/rpm/repo.rpm && sudo dnf install -y k6

   # Or, regardless of distro, run k6 itself via Docker instead of
   # installing it (needs --network host, which only works properly on
   # Linux Docker - this is why the GitHub Actions workflow installs the
   # k6 binary instead, since that runner's networking is more locked down):
   docker run --rm --network host -v "$(pwd):/scripts" grafana/k6 run /scripts/load-test.js
   ```
   ```bash
   k6 run load-test.js   # if you installed the k6 binary instead
   ```
6. Tear down when done: `docker compose down -v`

Because this is genuinely native x86_64 (whether bare metal or a
hardware-virtualized EC2 instance - see the caveat above on why that
distinction, not "virtualized vs not", is what actually matters), the
numbers from this are just as trustworthy as the GitHub Actions ones, and
you're not bound by that workflow's job time limits if you want to run a
longer or higher-concurrency test.

## Running the real test on GitHub Actions

The GitHub Actions workflow `.github/workflows/oracle-jdbc-perf.yaml` runs
on an x86_64 GitHub-hosted runner - itself a VM, but x86_64-on-x86_64
with hardware virtualization, not cross-architecture emulation, so no
JIT workaround is needed there and the numbers are real. It brings the
stack up with plain `docker compose` (no Colima/context juggling needed
on this kind of runner), waits for health, then runs `load-test.js` with
[k6](https://k6.io), ramping request rate from 1,000 through 5,000
req/sec in stages to find out where `perf-api` actually tops out, not
just whether it clears 3,000.

**First result (2026-12-22, db_pool_size=20 default):** cleared every
stage up to the test's max of 5,000 req/sec with 0% errors across 276,475
requests (p95 latency 23ms, up from low single-digit ms at the low end of
the ramp). The test didn't find a ceiling - it ran out of ramp before the
stack showed any sign of breaking. Next step: extend load-test.js's
stages further (8k, 10k+) to actually find where it gives out.

Trigger it manually (Actions tab -> "Oracle JDBC Perf Spike" -> Run
workflow), optionally overriding `db_pool_size` (HikariCP
`maximumPoolSize`, default 20) to see how pool size versus Oracle XE's own
2-CPU-thread cap affects the ceiling. Results: the k6 summary in the job
log, plus a `k6-results.json` artifact (every data point, for closer
analysis).

## Files

- `docker-compose.yml` - `oracle-xe` (gvenzl/oracle-xe:21-faststart) and `perf-api` (Camel JBang) services
- `docker-compose.macos.yml` - Apple Silicon local-dev-only override (see above)
- `init/01_create_perf_proc.sql` - creates the app user's `get_perf_data` SP on first startup
- `routes/perf-api.yaml` - the Camel route calling `get_perf_data` over pooled JDBC
- `test-proc.sh` - calls the SP directly via `sqlplus`, bypassing perf-api, to sanity-check it in isolation
- `load-test.js` - the k6 ramping-rate load test
- `../../.github/workflows/oracle-jdbc-perf.yaml` - manual-trigger CI job running the real test on x86_64
