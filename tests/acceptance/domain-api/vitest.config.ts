import { defineConfig } from 'vitest/config';

export default defineConfig({
  test: {
    // Always emit a JUnit XML report alongside the normal console output -
    // consumed by dorny/test-reporter in CI (see ../../../.github/workflows/ci.yaml)
    // to post a Check Run, and uploaded as a build artifact. Harmless for
    // local runs; reports/ is gitignored.
    reporters: ['default', 'junit'],
    outputFile: {
      junit: './reports/junit.xml',
    },
  },
});
