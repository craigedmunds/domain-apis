# Oracle XE + JDBC Performance Spike

## Goal

Find out whether a single pod, constrained by Oracle XE's own resource
restrictions, can sustain **3,000 req/sec** calling a stored procedure over
JDBC.

**Status: step one done.** Oracle XE is running with a simple SP that takes
a couple of args and returns a static recordset. JDBC load testing against
it is the next step.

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
# Target the x86_64 VM explicitly for everything in this directory:
docker --context colima-oracle-x86 compose up -d
docker --context colima-oracle-x86 compose logs -f oracle-xe   # first startup takes a few minutes
./test-proc.sh
docker --context colima-oracle-x86 compose down -v

# Stop the VM entirely when not in use (it holds 6GB RAM / 4 CPUs):
colima stop --profile oracle-x86
```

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

## Files

- `docker-compose.yml` - the `oracle-xe` service (gvenzl/oracle-xe:21-faststart)
- `init/01_create_perf_proc.sql` - creates the app user's `get_perf_data` SP on first startup
- `test-proc.sh` - calls the SP via `sqlplus` to sanity-check it

## Next steps

1. Build a JDBC-calling test harness (likely a Camel route, matching this
   repo's existing conventions) that calls `get_perf_data` and can be
   load-tested.
2. Run that load test against this local setup first for correctness.
3. Run the real throughput test against genuine x86_64 hardware.
