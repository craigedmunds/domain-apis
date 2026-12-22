# Oracle XE + JDBC Performance Spike

## Goal

Find out whether a single pod, constrained by Oracle XE's own resource
restrictions, can sustain **3,000 req/sec** calling a stored procedure over
JDBC.

**Status: harness built, correctness verified locally.** Real throughput
numbers come from the GitHub Actions workflow
(`.github/workflows/oracle-jdbc-perf.yaml`, manual trigger) - see
"Running the real test" below.

## The pod under test

`routes/perf-api.yaml` is a Camel JBang app (`perf-api` service) exposing
`GET /perf/{id}/{name}`, which calls `get_perf_data` over JDBC through a
HikariCP-pooled `DataSource` and returns the resulting rows as JSON. This
is deliberately the thinnest possible wrapper - the point is to measure
JDBC/Oracle overhead, not add any of its own.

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

## Important caveat: no throughput numbers from this VM

Colima's full-system QEMU VM makes Oracle XE *work* on Apple Silicon, but
it is still whole-machine emulation - every instruction the guest kernel
and Oracle's processes execute is interpreted, not run natively. Any
req/sec number measured against this setup would reflect QEMU's emulation
overhead, not Oracle XE's real-world limits. This setup is for getting the
DB/SP/JDBC wiring correct during local development only.

**The actual 3k req/sec test needs real x86_64 hardware** - e.g. the
project's existing k8s lab environment, or a plain x86_64 CI runner. Oracle
XE's licensing/resource restrictions (2 CPU threads, ~2GB SGA, single
instance) are real there, which is the whole point of validating against
them for real.

## Running the real test

The GitHub Actions workflow `.github/workflows/oracle-jdbc-perf.yaml` runs
on a genuine x86_64 runner - no emulation, no JIT workaround needed. It
brings the stack up with plain `docker compose` (no Colima/context
juggling required on real hardware), waits for health, then runs
`load-test.js` with [k6](https://k6.io), ramping request rate from 1,000
through 5,000 req/sec in stages to find out where `perf-api` actually
tops out, not just whether it clears 3,000.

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
