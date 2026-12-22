-- Runs once, as SYS, on first container startup (see docker-compose.yml's
-- /container-entrypoint-initdb.d mount). APP_USER/APP_USER_PASSWORD have
-- already been created by the image's own startup logic by the time this
-- runs, so we just need to connect as that user to create the procedure in
-- the right schema. Credentials here are throwaway local-dev-only values,
-- matching APP_USER/APP_USER_PASSWORD in docker-compose.yml.
ALTER SESSION SET CONTAINER = XEPDB1;

CONNECT perfuser/perfpass123@XEPDB1

-- Simple SP: a couple of IN args, one OUT REF CURSOR returning a static,
-- hardcoded recordset (FROM dual - no tables needed). Deliberately trivial;
-- the point of this spike is to find out whether a single pod can reach
-- 3k req/sec calling it via JDBC, not to exercise real query/IO cost.
CREATE OR REPLACE PROCEDURE get_perf_data (
  p_id     IN  NUMBER,
  p_name   IN  VARCHAR2,
  p_cursor OUT SYS_REFCURSOR
) AS
BEGIN
  OPEN p_cursor FOR
    SELECT p_id       AS id, p_name            AS name, 'ACTIVE'   AS status FROM dual
    UNION ALL
    SELECT p_id + 1   AS id, p_name || '-2'    AS name, 'INACTIVE' AS status FROM dual
    UNION ALL
    SELECT p_id + 2   AS id, p_name || '-3'    AS name, 'PENDING'  AS status FROM dual;
END get_perf_data;
/

SHOW ERRORS PROCEDURE get_perf_data
