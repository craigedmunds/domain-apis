/**
 * Oracle XE + JDBC performance spike
 *
 * Ramps request rate well past the 3,000 req/sec target to find out where
 * a single perf-api pod, calling get_perf_data over JDBC against Oracle
 * XE, actually tops out.
 *
 * Run with: k6 run load-test.js
 * Target URL override: k6 run -e BASE_URL=http://localhost:8081 load-test.js
 */
import http from 'k6/http';
import { check } from 'k6';
import { Rate } from 'k6/metrics';

const errorRate = new Rate('errors');
const BASE_URL = __ENV.BASE_URL || 'http://localhost:8081';

export const options = {
  scenarios: {
    ramp: {
      executor: 'ramping-arrival-rate',
      startRate: 200,
      timeUnit: '1s',
      preAllocatedVUs: 500,
      maxVUs: 2000,
      stages: [
        { target: 1000, duration: '20s' },
        { target: 2000, duration: '20s' },
        { target: 3000, duration: '30s' }, // the actual target
        { target: 4000, duration: '20s' }, // push past it to find the ceiling
        { target: 5000, duration: '20s' },
      ],
    },
  },
  thresholds: {
    // Deliberately not failing the run on these - we want to see how far
    // it gets, not stop at the first sign of trouble.
    errors: ['rate>=0'],
  },
};

export default function () {
  const id = Math.floor(Math.random() * 100000);
  const res = http.get(`${BASE_URL}/perf/${id}/item-${id}`);
  const ok = check(res, {
    'status is 200': (r) => r.status === 200,
    'body has 3 rows': (r) => {
      try {
        return JSON.parse(r.body).length === 3;
      } catch {
        return false;
      }
    },
  });
  errorRate.add(!ok);
}
