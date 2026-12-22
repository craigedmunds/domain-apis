#!/usr/bin/env bash
# Sanity-check get_perf_data via sqlplus inside the running container.
#
# Targets the colima-oracle-x86 Docker context by default (see README.md -
# Oracle XE needs a real x86_64 VM on Apple Silicon, not the default
# emulation). Override with DOCKER_CONTEXT if you're running this
# elsewhere, e.g. DOCKER_CONTEXT=default ./test-proc.sh on real x86_64
# hardware.
set -euo pipefail

: "${DOCKER_CONTEXT:=colima-oracle-x86}"
export DOCKER_CONTEXT

docker exec -i oracle-jdbc-perf-xe sqlplus -s perfuser/perfpass123@XEPDB1 <<'SQL'
SET SERVEROUTPUT ON
VARIABLE rc REFCURSOR
EXEC get_perf_data(100, 'widget', :rc);
PRINT rc
SQL
