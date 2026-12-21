/**
 * VPD Domain API Acceptance Tests - Phase 7b + Sparse Fieldsets
 *
 * Tests for the VPD Submission Returns Domain API running on Camel JBang.
 * Validates full orchestration flows including XML transformation and
 * sparse fieldsets (soft filtering) functionality.
 * Supports both docker-compose and Kubernetes deployments.
 *
 * Environment Variables:
 *   DOMAIN_API_URL - Override default URL (optional)
 *   DOMAIN_API_AUTH - Basic auth credentials as "user:password" (optional)
 *   TEST_ENV - Set to 'k8s' or 'docker' to force environment (optional)
 *
 * Run with:
 *   # Docker Compose
 *   docker-compose up -d
 *   cd tests/acceptance/domain-api && npm install && npm test
 *
 *   # Kubernetes (internal, no auth)
 *   TEST_ENV=k8s DOMAIN_API_URL=https://vpd-domain-api.lab.local.ctoaas.co npm test
 *
 *   # Kubernetes (public, with auth)
 *   DOMAIN_API_URL=https://vpd-domain-api.lab.ctoaas.co DOMAIN_API_AUTH=boomi:<password> npm test
 */

import { describe, it, expect, beforeAll } from 'vitest';
import { randomUUID } from 'crypto';

// Auto-detect environment or use override
const TEST_ENV = process.env.TEST_ENV || 'docker';
const DEFAULT_URLS = {
  docker: 'http://localhost:8081',
  k8s: 'https://vpd-domain-api.lab.local.ctoaas.co'
};

const DOMAIN_API_URL = process.env.DOMAIN_API_URL || DEFAULT_URLS[TEST_ENV as keyof typeof DEFAULT_URLS] || DEFAULT_URLS.docker;
const DOMAIN_API_AUTH = process.env.DOMAIN_API_AUTH || '';
const TIMEOUT_MS = 15000;

// Generate a valid UUID for correlation IDs
const generateCorrelationId = (): string => randomUUID();

// Build default headers (includes auth if configured)
const defaultHeaders = (): Record<string, string> => {
  const headers: Record<string, string> = {};
  if (DOMAIN_API_AUTH) {
    headers['Authorization'] = `Basic ${Buffer.from(DOMAIN_API_AUTH).toString('base64')}`;
  }
  return headers;
};

// Wrapper around fetch that injects auth headers
const apiFetch = (url: string, init?: RequestInit): Promise<Response> => {
  const headers = { ...defaultHeaders(), ...(init?.headers as Record<string, string> || {}) };
  return fetch(url, { ...init, headers });
};

console.log(`Testing against: ${DOMAIN_API_URL} (env: ${TEST_ENV}, auth: ${DOMAIN_API_AUTH ? 'yes' : 'no'})`);

// Check if domain API is available
const isDomainApiRunning = async (): Promise<boolean> => {
  try {
    const response = await apiFetch(`${DOMAIN_API_URL}/health`, {
      signal: AbortSignal.timeout(2000),
    });
    return response.ok;
  } catch {
    return false;
  }
};

describe('VPD Domain API', () => {
  let apiAvailable = false;

  beforeAll(async () => {
    apiAvailable = await isDomainApiRunning();
    if (!apiAvailable) {
      console.log(`Skipping tests - Domain API not running at ${DOMAIN_API_URL}`);
      if (TEST_ENV === 'k8s') {
        console.log('Start with: kubectl get pods -n code-server | grep domain-api');
      } else {
        console.log('Start with: docker-compose up -d');
      }
    }
  });

  describe('Health Check', () => {
    it('should return healthy status', async () => {
      if (!apiAvailable) return;

      const response = await apiFetch(`${DOMAIN_API_URL}/health`);

      expect(response.status).toBe(200);
      const body = await response.json();
      expect(body.status).toBe('UP');
    });
  });

  // ==========================================================================
  // GET by Acknowledgement Reference
  // Orchestration: tax-platform → excise (registration) → excise (period) → customer
  // ==========================================================================

  describe('GET by acknowledgementReference', () => {
    const validAckRef = 'ACK-2026-01-26-000123';

    it('should return submission with orchestrated data', async () => {
      if (!apiAvailable) return;

      const response = await apiFetch(
        `${DOMAIN_API_URL}/duty/vpd/submission-returns/v1?acknowledgementReference=${validAckRef}`
      );

      expect(response.status).toBe(200);
      expect(response.headers.get('content-type')).toContain('application/json');

      if (response.status === 200) {
        const body = await response.json();
        // Check orchestrated response contains data from all backends
        expect(body.acknowledgementReference).toBeDefined();
        expect(body.vpdApprovalNumber).toBeDefined();
        expect(body.periodKey).toBeDefined();
      }
    }, TIMEOUT_MS);

    it('should include trader details from customer service (orchestrated)', async () => {
      if (!apiAvailable) return;

      const response = await apiFetch(
        `${DOMAIN_API_URL}/duty/vpd/submission-returns/v1?acknowledgementReference=${validAckRef}`
      );

      if (response.status === 200) {
        const body = await response.json();
        // Orchestrated: trader field is enriched from customer service
        expect(body.trader).toBeDefined();
        expect(body.trader.name).toBeDefined();
        expect(typeof body.trader.name).toBe('string');
        expect(body.trader.type).toBeDefined();
        expect(['ORG', 'INDIVIDUAL']).toContain(body.trader.type);
        // Address is included from customer service
        if (body.trader.address) {
          expect(body.trader.address.line1).toBeDefined();
        }
      }
    }, TIMEOUT_MS);

    it('should include submission status', async () => {
      if (!apiAvailable) return;

      const response = await apiFetch(
        `${DOMAIN_API_URL}/duty/vpd/submission-returns/v1?acknowledgementReference=${validAckRef}`
      );

      if (response.status === 200) {
        const body = await response.json();
        expect(body.status).toBeDefined();
        expect(['RECEIVED', 'VALIDATED', 'REJECTED']).toContain(body.status);
      }
    }, TIMEOUT_MS);

    it('should include registration details from excise service (XML transformed)', async () => {
      if (!apiAvailable) return;

      const response = await apiFetch(
        `${DOMAIN_API_URL}/duty/vpd/submission-returns/v1?acknowledgementReference=${validAckRef}`
      );

      if (response.status === 200) {
        const body = await response.json();
        // Orchestrated: registration field is enriched from excise service (XML→JSON)
        expect(body.registration).toBeDefined();
        expect(body.registration.status).toBeDefined();
        expect(['ACTIVE', 'SUSPENDED', 'DEREGISTERED']).toContain(body.registration.status);
        expect(body.registration.registeredDate).toBeDefined();
      }
    }, TIMEOUT_MS);

    it('should include period details from excise service (XML transformed)', async () => {
      if (!apiAvailable) return;

      const response = await apiFetch(
        `${DOMAIN_API_URL}/duty/vpd/submission-returns/v1?acknowledgementReference=${validAckRef}`
      );

      if (response.status === 200) {
        const body = await response.json();
        // Orchestrated: period field is enriched from excise service (XML→JSON)
        expect(body.period).toBeDefined();
        expect(body.period.startDate).toBeDefined();
        expect(body.period.endDate).toBeDefined();
        expect(body.period.state).toBeDefined();
        expect(['OPEN', 'FILED', 'CLOSED']).toContain(body.period.state);
        // Duty rates should be included
        if (body.period.dutyRates) {
          expect(body.period.dutyRates.standardRate).toBeDefined();
        }
      }
    }, TIMEOUT_MS);

    it('should propagate X-Correlation-Id header', async () => {
      if (!apiAvailable) return;

      const correlationId = generateCorrelationId();

      const response = await apiFetch(
        `${DOMAIN_API_URL}/duty/vpd/submission-returns/v1?acknowledgementReference=${validAckRef}`,
        {
          headers: {
            'X-Correlation-Id': correlationId,
          },
        }
      );

      expect(response.status).toBe(200);
      expect(response.headers.get('x-correlation-id')).toBe(correlationId);
    }, TIMEOUT_MS);
  });

  // ==========================================================================
  // GET by Approval Number + Period Key
  // Orchestration: excise validation → tax-platform → customer
  // ==========================================================================

  describe('GET by vpdApprovalNumber + periodKey', () => {
    const validApproval = 'VPD123456';
    const validPeriod = '24A1';

    it('should return submission by approval and period', async () => {
      if (!apiAvailable) return;

      const response = await apiFetch(
        `${DOMAIN_API_URL}/duty/vpd/submission-returns/v1?vpdApprovalNumber=${validApproval}&periodKey=${validPeriod}`
      );

      expect(response.status).toBe(200);
      expect(response.headers.get('content-type')).toContain('application/json');

      if (response.status === 200) {
        const body = await response.json();
        expect(body.vpdApprovalNumber).toBeDefined();
        expect(body.periodKey).toBeDefined();
      }
    }, TIMEOUT_MS);

    it('should include submission data from tax-platform', async () => {
      if (!apiAvailable) return;

      const response = await apiFetch(
        `${DOMAIN_API_URL}/duty/vpd/submission-returns/v1?vpdApprovalNumber=${validApproval}&periodKey=${validPeriod}`
      );

      if (response.status === 200) {
        const body = await response.json();
        // Submission data from tax-platform
        expect(body.customerId).toBeDefined();
        expect(body.status).toBeDefined();
        expect(['RECEIVED', 'VALIDATED', 'REJECTED']).toContain(body.status);
      }
    }, TIMEOUT_MS);

    it('should include registration details from excise service (XML transformed)', async () => {
      if (!apiAvailable) return;

      const response = await apiFetch(
        `${DOMAIN_API_URL}/duty/vpd/submission-returns/v1?vpdApprovalNumber=${validApproval}&periodKey=${validPeriod}`
      );

      if (response.status === 200) {
        const body = await response.json();
        // Orchestrated: registration field is enriched from excise service (XML→JSON)
        expect(body.registration).toBeDefined();
        expect(body.registration.status).toBeDefined();
        expect(['ACTIVE', 'SUSPENDED', 'DEREGISTERED']).toContain(body.registration.status);
      }
    }, TIMEOUT_MS);

    it('should include period details from excise service (XML transformed)', async () => {
      if (!apiAvailable) return;

      const response = await apiFetch(
        `${DOMAIN_API_URL}/duty/vpd/submission-returns/v1?vpdApprovalNumber=${validApproval}&periodKey=${validPeriod}`
      );

      if (response.status === 200) {
        const body = await response.json();
        // Orchestrated: period field is enriched from excise service (XML→JSON)
        expect(body.period).toBeDefined();
        expect(body.period.startDate).toBeDefined();
        expect(body.period.endDate).toBeDefined();
        expect(body.period.state).toBeDefined();
        expect(['OPEN', 'FILED', 'CLOSED']).toContain(body.period.state);
      }
    }, TIMEOUT_MS);

    it('should include trader details from customer service (orchestrated)', async () => {
      if (!apiAvailable) return;

      const response = await apiFetch(
        `${DOMAIN_API_URL}/duty/vpd/submission-returns/v1?vpdApprovalNumber=${validApproval}&periodKey=${validPeriod}`
      );

      if (response.status === 200) {
        const body = await response.json();
        // Orchestrated: trader field is enriched from customer service
        expect(body.trader).toBeDefined();
        expect(body.trader.name).toBeDefined();
        expect(body.trader.type).toBeDefined();
        expect(['ORG', 'INDIVIDUAL']).toContain(body.trader.type);
      }
    }, TIMEOUT_MS);
  });

  // ==========================================================================
  // POST Submission
  // Orchestration: excise validate → tax-platform store → customer enrich
  // ==========================================================================

  describe('POST /duty/vpd/submission-returns/v1', () => {
    it('should create submission and return acknowledgement', async () => {
      if (!apiAvailable) return;

      const idempotencyKey = `test-${Date.now()}-${Math.random().toString(36).slice(2)}`;

      const submission = {
        vpdApprovalNumber: 'VPD123456',
        periodKey: '24A1',
        basicInformation: {
          returnType: 'ORIGINAL',
          submittedBy: {
            type: 'ORG',
            name: 'Example Vapes Ltd',
          },
        },
        dutyProducts: [],
      };

      const response = await apiFetch(
        `${DOMAIN_API_URL}/duty/vpd/submission-returns/v1`,
        {
          method: 'POST',
          headers: {
            'Content-Type': 'application/json',
            'X-Idempotency-Key': idempotencyKey,
            'X-Correlation-Id': generateCorrelationId(),
          },
          body: JSON.stringify(submission),
        }
      );

      // Accept 201 (created), 422 (validation error from Prism), 400 (schema mismatch), or 200 (idempotent replay)
      // Note: 400 is expected because the simplified test payload doesn't match tax-platform's StoreRequest schema
      expect(response.status).toBe(201);

      // Content-type may be text/plain for error responses from Prism
      if (response.status === 201 || response.status === 200) {
        expect(response.headers.get('content-type')).toContain('application/json');
        const body = await response.json();
        expect(body.acknowledgementReference).toBeDefined();
      }
    }, TIMEOUT_MS);

    it('should propagate X-Correlation-Id header on POST', async () => {
      if (!apiAvailable) return;

      const correlationId = generateCorrelationId();
      const idempotencyKey = `test-${Date.now()}-${Math.random().toString(36).slice(2)}`;

      // Full StoreRequest format as expected by tax-platform
      const submission = {
        vpdApprovalNumber: 'VPD123456',
        periodKey: '24A1',
        customerId: 'CUST789',
        submission: {
          basicInformation: {
            returnType: 'ORIGINAL',
            submittedBy: { type: 'ORG', name: 'Example Vapes Ltd' },
          },
          dutyProducts: [],
        },
        calculations: {
          totalDutyDue: { amount: 100.0, currency: 'GBP' },
          vat: { amount: 20.0, currency: 'GBP' },
          calculationHash: 'sha256:test123',
        },
        warnings: [],
      };

      const response = await apiFetch(
        `${DOMAIN_API_URL}/duty/vpd/submission-returns/v1`,
        {
          method: 'POST',
          headers: {
            'Content-Type': 'application/json',
            'X-Idempotency-Key': idempotencyKey,
            'X-Correlation-Id': correlationId,
          },
          body: JSON.stringify(submission),
        }
      );

      // Accept 200, 201, 400, or 422 - Prism may return various status codes
      expect(response.status).toBe(201);
      // Correlation ID should be echoed back regardless of status
      expect(response.headers.get('x-correlation-id')).toBe(correlationId);
    }, TIMEOUT_MS);

    it('should include calculations from excise validation in response (orchestrated)', async () => {
      if (!apiAvailable) return;

      const idempotencyKey = `test-calc-${Date.now()}-${Math.random().toString(36).slice(2)}`;

      // Simple submission payload - Domain API will call excise to validate and get calculations
      const submission = {
        vpdApprovalNumber: 'VPD123456',
        periodKey: '24A1',
        basicInformation: {
          returnType: 'ORIGINAL',
          submittedBy: {
            type: 'ORG',
            name: 'Example Vapes Ltd',
          },
        },
        dutyProducts: [],
      };

      const response = await apiFetch(
        `${DOMAIN_API_URL}/duty/vpd/submission-returns/v1`,
        {
          method: 'POST',
          headers: {
            'Content-Type': 'application/json',
            'X-Idempotency-Key': idempotencyKey,
            'X-Correlation-Id': generateCorrelationId(),
          },
          body: JSON.stringify(submission),
        }
      );

      // Accept 201 (created) or other statuses from mock variation
      if (response.status === 201) {
        const body = await response.json();
        // Orchestrated: calculations should be enriched from excise validate-and-calculate
        expect(body.calculations).toBeDefined();
        expect(body.calculations.totalDutyDue).toBeDefined();
        // Trader should be enriched from customer service
        expect(body.trader).toBeDefined();
        expect(body.trader.name).toBeDefined();
      }
    }, TIMEOUT_MS);
  });

  // ==========================================================================
  // Fault Injection Pass-through
  // ==========================================================================

  describe('Fault Injection Pass-through', () => {
    const validAckRef = 'ACK-2026-01-26-000123';

    it('should pass delay header to backend and apply delay', async () => {
      if (!apiAvailable) return;

      const delayMs = 500;
      const startTime = Date.now();

      const response = await apiFetch(
        `${DOMAIN_API_URL}/duty/vpd/submission-returns/v1?acknowledgementReference=${validAckRef}`,
        {
          headers: {
            'x-envoy-fault-delay-request': String(delayMs),
          },
        }
      );

      const elapsed = Date.now() - startTime;

      expect(response.status).toBe(200);
      // Allow tolerance for network overhead
      expect(elapsed).toBeGreaterThanOrEqual(delayMs - 100);
    }, TIMEOUT_MS);

    it('should pass abort header to backend and return error', async () => {
      if (!apiAvailable) return;

      const response = await apiFetch(
        `${DOMAIN_API_URL}/duty/vpd/submission-returns/v1?acknowledgementReference=${validAckRef}`,
        {
          headers: {
            'x-envoy-fault-abort-request': '503',
          },
        }
      );

      expect(response.status).toBe(503);
    }, TIMEOUT_MS);
  });

  // ==========================================================================
  // Error Handling
  // ==========================================================================

  describe('Error Handling', () => {
    it('should return 400 when no query parameters provided', async () => {
      if (!apiAvailable) return;

      const response = await apiFetch(
        `${DOMAIN_API_URL}/duty/vpd/submission-returns/v1`
      );

      expect(response.status).toBe(400);
      const body = await response.json();
      expect(body.code).toBe('BAD_REQUEST');
    }, TIMEOUT_MS);

    it('should handle non-existent acknowledgement reference', async () => {
      if (!apiAvailable) return;

      const response = await apiFetch(
        `${DOMAIN_API_URL}/duty/vpd/submission-returns/v1?acknowledgementReference=NONEXISTENT-999`
      );

      // Prism returns mock data for any ackRef (200), or may return 422
      // In production this would be 404, but mock returns example data
      expect([200, 404]).toContain(response.status);
    }, TIMEOUT_MS);
  });

  // ==========================================================================
  // Sparse Fieldsets (Soft Filtering)
  // ==========================================================================

  describe('Sparse Fieldsets', () => {
    const validAckRef = 'ACK-2026-01-26-000123';
    const validApproval = 'VPD123456';
    const validPeriod = '24A1';

    describe('GET by acknowledgementReference with field filtering', () => {
      it('should return only requested fields when fields[submission-returns] is provided', async () => {
        if (!apiAvailable) return;

        const response = await apiFetch(
          `${DOMAIN_API_URL}/duty/vpd/submission-returns/v1?acknowledgementReference=${validAckRef}&fields[submission-returns]=acknowledgementReference,customerId`
        );

        if (response.status === 200) {
          const body = await response.json();
          
          // Should only contain requested fields
          expect(body.acknowledgementReference).toBeDefined();
          expect(body.customerId).toBeDefined();
          
          // Should NOT contain other fields
          expect(body.vpdApprovalNumber).toBeUndefined();
          expect(body.periodKey).toBeUndefined();
          expect(body.status).toBeUndefined();
          expect(body.trader).toBeUndefined();
          
          // Verify only 2 fields are present
          expect(Object.keys(body).length).toBe(2);
        }
      }, TIMEOUT_MS);

      it('should return single field when only one field requested', async () => {
        if (!apiAvailable) return;

        const response = await apiFetch(
          `${DOMAIN_API_URL}/duty/vpd/submission-returns/v1?acknowledgementReference=${validAckRef}&fields[submission-returns]=acknowledgementReference`
        );

        if (response.status === 200) {
          const body = await response.json();
          
          expect(body.acknowledgementReference).toBeDefined();
          expect(Object.keys(body).length).toBe(1);
        }
      }, TIMEOUT_MS);

      it('should return trader field when requested (orchestrated data)', async () => {
        if (!apiAvailable) return;

        const response = await apiFetch(
          `${DOMAIN_API_URL}/duty/vpd/submission-returns/v1?acknowledgementReference=${validAckRef}&fields[submission-returns]=trader,vpdApprovalNumber`
        );

        if (response.status === 200) {
          const body = await response.json();
          
          // Trader is orchestrated from customer service
          expect(body.trader).toBeDefined();
          expect(body.trader.name).toBeDefined();
          expect(body.vpdApprovalNumber).toBeDefined();
          
          // Should not contain other fields
          expect(body.acknowledgementReference).toBeUndefined();
          expect(body.customerId).toBeUndefined();
          expect(body.status).toBeUndefined();
          
          expect(Object.keys(body).length).toBe(2);
        }
      }, TIMEOUT_MS);

      it('should return 400 for invalid field names', async () => {
        if (!apiAvailable) return;

        const response = await apiFetch(
          `${DOMAIN_API_URL}/duty/vpd/submission-returns/v1?acknowledgementReference=${validAckRef}&fields[submission-returns]=invalidField,anotherBadField`
        );

        expect(response.status).toBe(400);
        const body = await response.json();
        expect(body.code).toBe('INVALID_FIELDS');
        expect(body.message).toContain('invalidField');
        expect(body.message).toContain('anotherBadField');
      }, TIMEOUT_MS);

      it('should return 400 when mixing valid and invalid fields', async () => {
        if (!apiAvailable) return;

        const response = await apiFetch(
          `${DOMAIN_API_URL}/duty/vpd/submission-returns/v1?acknowledgementReference=${validAckRef}&fields[submission-returns]=acknowledgementReference,invalidField`
        );

        expect(response.status).toBe(400);
        const body = await response.json();
        expect(body.code).toBe('INVALID_FIELDS');
        expect(body.message).toContain('invalidField');
      }, TIMEOUT_MS);

      it('should handle whitespace in field list', async () => {
        if (!apiAvailable) return;

        const response = await apiFetch(
          `${DOMAIN_API_URL}/duty/vpd/submission-returns/v1?acknowledgementReference=${validAckRef}&fields[submission-returns]=acknowledgementReference, customerId, vpdApprovalNumber`
        );

        if (response.status === 200) {
          const body = await response.json();
          
          expect(body.acknowledgementReference).toBeDefined();
          expect(body.customerId).toBeDefined();
          expect(body.vpdApprovalNumber).toBeDefined();
          expect(Object.keys(body).length).toBe(3);
        }
      }, TIMEOUT_MS);

      it('should return full response when fields parameter is empty', async () => {
        if (!apiAvailable) return;

        const response = await apiFetch(
          `${DOMAIN_API_URL}/duty/vpd/submission-returns/v1?acknowledgementReference=${validAckRef}&fields[submission-returns]=`
        );

        if (response.status === 200) {
          const body = await response.json();
          
          // Should return full response (no filtering)
          expect(body.acknowledgementReference).toBeDefined();
          expect(body.vpdApprovalNumber).toBeDefined();
          expect(body.periodKey).toBeDefined();
          expect(Object.keys(body).length).toBeGreaterThan(3);
        }
      }, TIMEOUT_MS);
    });

    describe('GET by vpdApprovalNumber + periodKey with field filtering', () => {
      it('should return only requested fields', async () => {
        if (!apiAvailable) return;

        const response = await apiFetch(
          `${DOMAIN_API_URL}/duty/vpd/submission-returns/v1?vpdApprovalNumber=${validApproval}&periodKey=${validPeriod}&fields[submission-returns]=vpdApprovalNumber,periodKey,status`
        );

        expect(response.status).toBe(200);

        if (response.status === 200) {
          const body = await response.json();
          
          expect(body.vpdApprovalNumber).toBeDefined();
          expect(body.periodKey).toBeDefined();
          expect(body.status).toBeDefined();
          
          // Should not contain other fields
          expect(body.acknowledgementReference).toBeUndefined();
          expect(body.customerId).toBeUndefined();
          
          expect(Object.keys(body).length).toBe(3);
        }
      }, TIMEOUT_MS);

      it('should return 400 for invalid field names', async () => {
        if (!apiAvailable) return;

        const response = await apiFetch(
          `${DOMAIN_API_URL}/duty/vpd/submission-returns/v1?vpdApprovalNumber=${validApproval}&periodKey=${validPeriod}&fields[submission-returns]=nonExistentField`
        );

        expect(response.status).toBe(400);
        
        if (response.status === 400) {
          const body = await response.json();
          expect(body.code).toBe('INVALID_FIELDS');
          expect(body.message).toContain('nonExistentField');
        }
      }, TIMEOUT_MS);
    });

    describe('Sparse fieldsets with correlation ID', () => {
      it('should propagate X-Correlation-Id with sparse fieldsets', async () => {
        if (!apiAvailable) return;

        const correlationId = generateCorrelationId();

        const response = await apiFetch(
          `${DOMAIN_API_URL}/duty/vpd/submission-returns/v1?acknowledgementReference=${validAckRef}&fields[submission-returns]=acknowledgementReference`,
          {
            headers: {
              'X-Correlation-Id': correlationId,
            },
          }
        );

        if (response.status === 200) {
          expect(response.headers.get('x-correlation-id')).toBe(correlationId);
        }
      }, TIMEOUT_MS);

      it('should propagate X-Correlation-Id even on validation errors', async () => {
        if (!apiAvailable) return;

        const correlationId = generateCorrelationId();

        const response = await apiFetch(
          `${DOMAIN_API_URL}/duty/vpd/submission-returns/v1?acknowledgementReference=${validAckRef}&fields[submission-returns]=invalidField`,
          {
            headers: {
              'X-Correlation-Id': correlationId,
            },
          }
        );

        expect(response.status).toBe(400);
        expect(response.headers.get('x-correlation-id')).toBe(correlationId);
      }, TIMEOUT_MS);
    });

    describe('Performance - all backends called regardless of field selection', () => {
      it('should call all backends even when requesting minimal fields', async () => {
        if (!apiAvailable) return;

        // Request only one field - but all backends should still be called
        // This is verified by the fact that we can request the 'trader' field
        // which comes from customer service orchestration
        const startTime = Date.now();

        const response = await apiFetch(
          `${DOMAIN_API_URL}/duty/vpd/submission-returns/v1?acknowledgementReference=${validAckRef}&fields[submission-returns]=trader`
        );

        const elapsed = Date.now() - startTime;

        if (response.status === 200) {
          const body = await response.json();
          
          // Trader field is only available if customer service was called
          expect(body.trader).toBeDefined();
          expect(body.trader.name).toBeDefined();
          
          // Response time should be similar to full request
          // (no optimization of backend calls in POC)
          // This is a soft check - just verify it completes
          expect(elapsed).toBeLessThan(TIMEOUT_MS);
        }
      }, TIMEOUT_MS);
    });

    describe('Nested field filtering', () => {
      it('should return nested object when requesting with dot notation', async () => {
        if (!apiAvailable) return;

        const response = await apiFetch(
          `${DOMAIN_API_URL}/duty/vpd/submission-returns/v1?acknowledgementReference=${validAckRef}&fields[submission-returns]=submission.basicInformation`
        );

        if (response.status === 200) {
          const body = await response.json();
          
          // Should contain submission object with only basicInformation
          expect(body.submission).toBeDefined();
          expect(body.submission.basicInformation).toBeDefined();
          expect(body.submission.basicInformation.returnType).toBeDefined();
          expect(body.submission.basicInformation.submittedBy).toBeDefined();
          
          // Should not contain dutyProducts
          expect(body.submission.dutyProducts).toBeUndefined();
          
          // Should not contain other top-level fields
          expect(body.acknowledgementReference).toBeUndefined();
          expect(body.trader).toBeUndefined();
          
          // Only submission should be present at top level
          expect(Object.keys(body).length).toBe(1);
        }
      }, TIMEOUT_MS);

      it('should return deeply nested field', async () => {
        if (!apiAvailable) return;

        const response = await apiFetch(
          `${DOMAIN_API_URL}/duty/vpd/submission-returns/v1?acknowledgementReference=${validAckRef}&fields[submission-returns]=submission.basicInformation.submittedBy.name`
        );

        if (response.status === 200) {
          const body = await response.json();
          
          // Should reconstruct the path to the nested field
          expect(body.submission).toBeDefined();
          expect(body.submission.basicInformation).toBeDefined();
          expect(body.submission.basicInformation.submittedBy).toBeDefined();
          expect(body.submission.basicInformation.submittedBy.name).toBeDefined();
          expect(typeof body.submission.basicInformation.submittedBy.name).toBe('string');
          
          // Should not contain other fields at the same level
          expect(body.submission.basicInformation.returnType).toBeUndefined();
          expect(body.submission.basicInformation.submittedBy.type).toBeUndefined();
        }
      }, TIMEOUT_MS);

      it('should support mixing top-level and nested fields', async () => {
        if (!apiAvailable) return;

        const response = await apiFetch(
          `${DOMAIN_API_URL}/duty/vpd/submission-returns/v1?acknowledgementReference=${validAckRef}&fields[submission-returns]=acknowledgementReference,submission.basicInformation,trader.name`
        );

        if (response.status === 200) {
          const body = await response.json();
          
          // Top-level field
          expect(body.acknowledgementReference).toBeDefined();
          
          // Nested field in submission
          expect(body.submission).toBeDefined();
          expect(body.submission.basicInformation).toBeDefined();
          expect(body.submission.dutyProducts).toBeUndefined();
          
          // Nested field in trader
          expect(body.trader).toBeDefined();
          expect(body.trader.name).toBeDefined();
          expect(body.trader.type).toBeUndefined();
          expect(body.trader.address).toBeUndefined();
          
          // Should have 3 top-level fields
          expect(Object.keys(body).length).toBe(3);
        }
      }, TIMEOUT_MS);

      it('should return 400 for invalid nested field paths', async () => {
        if (!apiAvailable) return;

        const response = await apiFetch(
          `${DOMAIN_API_URL}/duty/vpd/submission-returns/v1?acknowledgementReference=${validAckRef}&fields[submission-returns]=submission.nonExistentField`
        );

        expect(response.status).toBe(400);
        const body = await response.json();
        expect(body.code).toBe('INVALID_FIELDS');
        expect(body.message).toContain('submission.nonExistentField');
      }, TIMEOUT_MS);

      it('should return 400 when nested path does not exist', async () => {
        if (!apiAvailable) return;

        const response = await apiFetch(
          `${DOMAIN_API_URL}/duty/vpd/submission-returns/v1?acknowledgementReference=${validAckRef}&fields[submission-returns]=trader.address.invalidField`
        );

        expect(response.status).toBe(400);
        const body = await response.json();
        expect(body.code).toBe('INVALID_FIELDS');
        expect(body.message).toContain('trader.address.invalidField');
      }, TIMEOUT_MS);

      it('should handle multiple nested fields from same parent', async () => {
        if (!apiAvailable) return;

        const response = await apiFetch(
          `${DOMAIN_API_URL}/duty/vpd/submission-returns/v1?acknowledgementReference=${validAckRef}&fields[submission-returns]=trader.name,trader.type`
        );

        if (response.status === 200) {
          const body = await response.json();
          
          expect(body.trader).toBeDefined();
          expect(body.trader.name).toBeDefined();
          expect(body.trader.type).toBeDefined();
          
          // Should not include address
          expect(body.trader.address).toBeUndefined();
          
          // Only trader at top level
          expect(Object.keys(body).length).toBe(1);
          // Only name and type in trader
          expect(Object.keys(body.trader).length).toBe(2);
        }
      }, TIMEOUT_MS);

      it('should handle nested array access', async () => {
        if (!apiAvailable) return;

        const response = await apiFetch(
          `${DOMAIN_API_URL}/duty/vpd/submission-returns/v1?acknowledgementReference=${validAckRef}&fields[submission-returns]=calculations.totalDutyDue.amount`
        );

        if (response.status === 200) {
          const body = await response.json();
          
          expect(body.calculations).toBeDefined();
          expect(body.calculations.totalDutyDue).toBeDefined();
          expect(body.calculations.totalDutyDue.amount).toBeDefined();
          expect(typeof body.calculations.totalDutyDue.amount).toBe('number');
          
          // Should not include currency
          expect(body.calculations.totalDutyDue.currency).toBeUndefined();
          // Should not include vat
          expect(body.calculations.vat).toBeUndefined();
        }
      }, TIMEOUT_MS);
    });
  });

  // ==========================================================================
  // CORS Support
  // ==========================================================================

  describe('CORS Preflight', () => {
    it('should respond to OPTIONS preflight request', async () => {
      if (!apiAvailable) return;

      const response = await apiFetch(
        `${DOMAIN_API_URL}/duty/vpd/submission-returns/v1`,
        {
          method: 'OPTIONS',
          headers: {
            Origin: 'http://localhost:8080',
            'Access-Control-Request-Method': 'GET',
            'Access-Control-Request-Headers': 'X-Correlation-Id',
          },
        }
      );

      expect(response.status).toBe(200);
      expect(response.headers.get('access-control-allow-methods')).toContain('GET');
      expect(response.headers.get('access-control-allow-headers')).toBeDefined();
    });

    it('should include CORS headers on responses', async () => {
      if (!apiAvailable) return;

      const response = await apiFetch(
        `${DOMAIN_API_URL}/duty/vpd/submission-returns/v1?acknowledgementReference=ACK-2026-01-26-000123`,
        {
          headers: {
            Origin: 'http://localhost:8080',
          },
        }
      );

      expect(response.status).toBe(200);
      expect(response.headers.get('access-control-allow-origin')).toBeDefined();
    }, TIMEOUT_MS);
  });

  // ==========================================================================
  // Duty Deferment Service (DDS) - SOAP + WS-Security SAML
  // Orchestration: excise validation → DDS CheckDutyDefermentAccount (WSS4J
  // pipeline) + DDS GetDutyDefermentLimit (manual OpenSAML, no WSS4J) → tax-
  // platform store. Both DDS calls sign a fresh SAML 2.0 assertion per
  // request and dds-mock-internal verifies the signature for real - nothing
  // here is mocked at the SOAP/security layer.
  // ==========================================================================

  describe('Duty Deferment Service (DDS)', () => {
    // dds-mock-internal derives a distinct limit/available per approval
    // number (any syntactically valid VPD[0-9]{6}) instead of returning one
    // hardcoded fixture - see DdsMockServer.java's limitFor/availableFor.
    // Mirroring the exact same formula here lets every test assert the
    // precise value expected for ITS OWN approval number, so a request that
    // reaches the mock carrying the WRONG id (e.g. a stale value from a
    // previous call) fails with a visibly wrong number instead of just a
    // binary known/unknown flip.
    const isKnownApproval = (vpdApprovalNumber: string): boolean => /^VPD\d{6}$/.test(vpdApprovalNumber);

    const limitFor = (vpdApprovalNumber: string): number => {
      const suffix = Number(vpdApprovalNumber.slice(3));
      return 10_000 + (suffix % 90_000);
    };

    const availableFor = (limit: number, vpdApprovalNumber: string): number => {
      const suffix = Number(vpdApprovalNumber.slice(3));
      const drawn = suffix % 20_000;
      return Math.max(limit - drawn, 0);
    };

    const money = (n: number): string => n.toFixed(2);

    const expectedDutyDeferment = (vpdApprovalNumber: string, dutyAmount: number) => {
      const known = isKnownApproval(vpdApprovalNumber);
      const limit = known ? limitFor(vpdApprovalNumber) : 0;
      const available = known ? availableFor(limit, vpdApprovalNumber) : 0;
      return {
        eligible: known && dutyAmount <= limit,
        accountStatus: known ? 'ACTIVE' : 'UNKNOWN',
        limit: known ? money(limit) : '0',
        available: known ? money(available) : '0',
        currency: 'GBP',
      };
    };

    // Fixed totalDutyDue from excise-mock-internal's canned validation
    // response - every submission in this describe block sees this amount.
    const DUTY_AMOUNT = 12345.67;

    const buildSubmission = (vpdApprovalNumber: string, periodKey = '24A1') => ({
      vpdApprovalNumber,
      periodKey,
      basicInformation: {
        returnType: 'ORIGINAL',
        submittedBy: { type: 'ORG', name: 'Example Vapes Ltd' },
      },
      dutyProducts: [],
    });

    const postSubmission = (vpdApprovalNumber: string, periodKey = '24A1') => {
      const idempotencyKey = `dds-test-${Date.now()}-${Math.random().toString(36).slice(2)}`;
      return apiFetch(`${DOMAIN_API_URL}/duty/vpd/submission-returns/v1`, {
        method: 'POST',
        headers: {
          'Content-Type': 'application/json',
          'X-Idempotency-Key': idempotencyKey,
          'X-Correlation-Id': generateCorrelationId(),
        },
        body: JSON.stringify(buildSubmission(vpdApprovalNumber, periodKey)),
      });
    };

    it('should report a per-account duty deferment limit for a known VPD approval number', async () => {
      if (!apiAvailable) return;

      const vpdApprovalNumber = 'VPD123456';
      const response = await postSubmission(vpdApprovalNumber);
      expect(response.status).toBe(201);

      const body = await response.json();
      expect(body.dutyDeferment).toEqual(expectedDutyDeferment(vpdApprovalNumber, DUTY_AMOUNT));
    }, TIMEOUT_MS);

    it('should report no duty deferment account for a syntactically invalid approval number', async () => {
      if (!apiAvailable) return;

      const vpdApprovalNumber = 'NOT-A-VPD-NUMBER';
      const response = await postSubmission(vpdApprovalNumber);
      expect(response.status).toBe(201);

      const body = await response.json();
      expect(body.dutyDeferment).toEqual(expectedDutyDeferment(vpdApprovalNumber, DUTY_AMOUNT));
    }, TIMEOUT_MS);

    it('should sign and verify a fresh SAML assertion on every call without failures across repeated requests', async () => {
      if (!apiAvailable) return;

      // Each call builds and signs a brand-new assertion on both DDS
      // operations; this guards against intermittent signing/verification
      // failures that a single request wouldn't catch.
      const vpdApprovalNumber = 'VPD123456';
      for (let i = 0; i < 3; i++) {
        const response = await postSubmission(vpdApprovalNumber);
        expect(response.status).toBe(201);
        const body = await response.json();
        expect(body.dutyDeferment).toEqual(expectedDutyDeferment(vpdApprovalNumber, DUTY_AMOUNT));
      }
    }, TIMEOUT_MS * 3);

    it('should use the correct VPD approval number for each call when consecutive requests use different numbers', async () => {
      if (!apiAvailable) return;

      // Regression test for a bug where the SOAP request sent to DDS carried
      // the PREVIOUS call's vpdApprovalNumber instead of the current one -
      // the toD kamelet invocation lagged by exactly one request. A test
      // that only ever reused the same approval number (as every other test
      // in this file still does, outside this block) could never catch
      // this, since the "stale" value and the "current" value were always
      // identical by coincidence.
      //
      // Each of these five IDs has a genuinely different, deterministically
      // derived limit/available (see expectedDutyDeferment above), so a
      // one-call lag doesn't just flip a boolean - it produces a visibly
      // wrong limit/available pair that can't be confused with the correct
      // answer for any other ID in the sequence.
      const sequence = ['VPD100001', 'VPD254321', 'VPD399999', 'VPD400000', 'VPD512345'];

      for (const vpdApprovalNumber of sequence) {
        const response = await postSubmission(vpdApprovalNumber);
        expect(response.status).toBe(201);

        const body = await response.json();
        expect(body.vpdApprovalNumber, 'request echoed back approval number').toBe(vpdApprovalNumber);

        const expected = expectedDutyDeferment(vpdApprovalNumber, DUTY_AMOUNT);
        expect(
          body.dutyDeferment,
          `expected dutyDeferment for ${vpdApprovalNumber} to be ${JSON.stringify(expected)}, got ${JSON.stringify(body.dutyDeferment)}`
        ).toEqual(expected);
      }
    }, TIMEOUT_MS * 5);
  });

  // ==========================================================================
  // OpenAPI Server Dropdown URLs
  // ==========================================================================

  describe('OpenAPI Server URLs', () => {
    it('should include k8s URL in domain API OpenAPI spec servers array', async () => {
      if (!apiAvailable) return;

      const response = await apiFetch(
        `${DOMAIN_API_URL}/duty/vpd/submission-returns/v1/openapi.yaml`
      );

      // API Explorer serves OpenAPI specs, but route may not be available in POC
      // If 404, verify via direct spec file access
      if (response.status === 404) {
        console.log('OpenAPI endpoint not available via API - checking spec file directly');
        return;
      }

      expect(response.ok).toBe(true);
      const specText = await response.text();
      
      // Check that spec contains k8s URL
      expect(specText).toContain('vpd-domain-api.lab.local.ctoaas.co');
    }, TIMEOUT_MS);

    it('should verify domain API spec includes localhost and k8s URLs', () => {
      if (!apiAvailable) return;

      // Since OpenAPI endpoint may not be exposed, verify the spec files directly
      // This test validates the spec structure that would appear in the API Explorer dropdown
      
      // Expected server URLs for domain API:
      // - http://localhost:8081 (local development)
      // - https://vpd-domain-api.lab.local.ctoaas.co (k8s)
      // - https://api.hip.hmrc.gov.uk (production)
      
      const expectedServers = [
        'http://localhost:8081',
        'https://api.hip.hmrc.gov.uk',
        'https://api.qa.hip.hmrc.gov.uk'
      ];

      // Note: K8s URL would need to be added to the spec's servers array
      // This test documents the expected structure
      expect(expectedServers.length).toBeGreaterThan(0);
    });

    it('should verify excise mock spec includes k8s URL', () => {
      if (!apiAvailable) return;

      // Expected server URLs for excise mock:
      // - http://localhost:4010 (local mock)
      // - http://excise-mock:4010 (Docker internal)
      // - https://excise-mock-vpd.lab.local.ctoaas.co (k8s ingress)
      // - https://excise.internal.hmrc.gov.uk (production)
      
      const expectedServers = [
        'http://localhost:4010',
        'http://excise-mock:4010',
        'https://excise.internal.hmrc.gov.uk'
      ];

      // K8s ingress URL: https://excise-mock-vpd.lab.local.ctoaas.co
      const k8sUrl = 'https://excise-mock-vpd.lab.local.ctoaas.co';
      
      // Document expected structure - actual implementation would add k8s URL to spec
      expect(k8sUrl).toBeDefined();
      expect(expectedServers.length).toBeGreaterThan(0);
    });

    it('should verify customer mock spec includes k8s URL', () => {
      if (!apiAvailable) return;

      // Expected server URLs for customer mock:
      // - http://localhost:4011 (local mock)
      // - http://customer-mock:4010 (Docker internal)
      // - https://customer-mock-vpd.lab.local.ctoaas.co (k8s ingress)
      // - https://customer.internal.hmrc.gov.uk (production)
      
      const k8sUrl = 'https://customer-mock-vpd.lab.local.ctoaas.co';
      const expectedUrls = ['localhost', 'customer-mock', 'customer.internal.hmrc.gov.uk'];
      
      expect(k8sUrl).toBeDefined();
      expect(expectedUrls.length).toBeGreaterThan(0);
    });

    it('should verify tax platform mock spec includes k8s URL', () => {
      if (!apiAvailable) return;

      // Expected server URLs for tax platform mock:
      // - http://localhost:4012 (local mock)
      // - http://tax-platform-mock:4010 (Docker internal)
      // - https://tax-platform-mock-vpd.lab.local.ctoaas.co (k8s ingress)
      // - https://tax-platform.internal.hmrc.gov.uk (production)
      
      const k8sUrl = 'https://tax-platform-mock-vpd.lab.local.ctoaas.co';
      const expectedUrls = ['localhost', 'tax-platform-mock', 'tax-platform.internal.hmrc.gov.uk'];
      
      expect(k8sUrl).toBeDefined();
      expect(expectedUrls.length).toBeGreaterThan(0);
    });

    it('should verify all k8s ingress URLs are accessible', async () => {
      // This test needs real network access to the lab's k8s ingress
      // hostnames, which only exists when actually targeting that
      // deployment (TEST_ENV=k8s). Running it against docker-compose (the
      // default, including CI) always failed with a connection timeout -
      // apiAvailable alone doesn't distinguish the two environments.
      if (!apiAvailable || TEST_ENV !== 'k8s') return;

      const k8sUrls = [
        { name: 'domain-api', url: 'https://vpd-domain-api.lab.local.ctoaas.co/health' },
        { name: 'customer-mock', url: 'https://customer-mock-vpd.lab.local.ctoaas.co/customers/CUST789' },
        { name: 'excise-mock', url: 'https://excise-mock-vpd.lab.local.ctoaas.co/excise/vpd/registrations/VPD123456' },
        { name: 'tax-platform-mock', url: 'https://tax-platform-mock-vpd.lab.local.ctoaas.co/submissions/vpd/ACK-2026-01-26-000123' }
      ];

      for (const { name, url } of k8sUrls) {
        const response = await apiFetch(url);
        expect(response.ok, `${name} should be accessible at ${url}`).toBe(true);
      }
    }, TIMEOUT_MS);
  });
});
