// One merchant's server calling the API faster than its quota allows, through nginx to the api instances.
//
//   docker run --rm --network host -v "$PWD/perf:/perf:ro" grafana/k6:2.3.0 run /perf/k6/merchant-rate-limit.js
//
// Environment: BASE_URL (http://localhost:8080), RATE (300 per second), WARMUP (30s), DURATION (60s), RUN_ID (makes
// the run's user and merchant new, so its bucket starts full and nothing of an earlier run is counted).
//
// Every request is GET /v1/merchants/current with the merchant's API key: the cheapest call a key can make, so what
// is measured is mostly the limit. A 429 is an expected answer here, not a failure. The executor is open-loop, as in
// transfer-constant-rate.js: requests start on schedule whether or not earlier ones have returned.
import http from 'k6/http';
import exec from 'k6/execution';

const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080';
const RATE = parseInt(__ENV.RATE || '300', 10);
const WARMUP = __ENV.WARMUP || '30s';
const DURATION = __ENV.DURATION || '60s';
const RUN_ID = __ENV.RUN_ID || `${Date.now()}`;
const JSON_HEADERS = { 'Content-Type': 'application/json' };

function scenario(duration, startTime, phase) {
  return {
    executor: 'constant-arrival-rate',
    rate: RATE,
    timeUnit: '1s',
    duration: duration,
    startTime: startTime,
    preAllocatedVUs: 100,
    maxVUs: 500,
    tags: { phase: phase },
  };
}

const scenarios = { measure: scenario(DURATION, WARMUP === '0s' ? '0s' : WARMUP, 'measure') };
if (WARMUP !== '0s') {
  scenarios.warmup = scenario(WARMUP, '0s', 'warmup');
}

export const options = {
  setupTimeout: '1m',
  scenarios: scenarios,
  thresholds: {
    // Listed so that the summary reports each status on its own.
    'http_reqs{phase:measure,status:200}': ['count>=0'],
    'http_reqs{phase:measure,status:429}': ['count>=0'],
    'http_req_duration{phase:measure,status:200}': ['max>=0'],
    'http_req_duration{phase:measure,status:429}': ['max>=0'],
    // Anything but 200 and 429 is a failure.
    'http_req_failed{phase:measure}': ['rate<0.001'],
    // If k6 itself cannot start iterations on time, the numbers mean nothing.
    dropped_iterations: ['count==0'],
  },
  summaryTrendStats: ['avg', 'min', 'med', 'p(90)', 'p(95)', 'p(99)', 'max'],
};

http.setResponseCallback(http.expectedStatuses(200, 429));

function call(method, path, body, headers) {
  const response = http.request(method, `${BASE_URL}${path}`, body ? JSON.stringify(body) : null, {
    headers: Object.assign({}, JSON_HEADERS, headers || {}),
    tags: { name: 'setup' },
  });
  if (response.status >= 300) {
    exec.test.abort(`${method} ${path} answered ${response.status}: ${response.body}`);
  }
  return response;
}

export function setup() {
  const email = `ratelimit-${RUN_ID}@perf.ledgerly.dev`;
  const password = 'k6-rate-limit-password';
  call('POST', '/v1/auth/register', { email, password });
  const token = call('POST', '/v1/auth/login', { email, password }).json('accessToken');
  const merchant = call('POST', '/v1/merchants', { name: `Rate limit ${RUN_ID}` }, { Authorization: `Bearer ${token}` }).json('id');
  const owner = call('POST', '/v1/auth/switch-merchant', { merchantId: merchant }, { Authorization: `Bearer ${token}` })
    .json('accessToken');
  const key = call('POST', `/v1/merchants/${merchant}/api-keys`, { name: 'load-test', scopes: ['payments:read'] }, {
    Authorization: `Bearer ${owner}`,
  }).json('key');
  return { key: key };
}

export default function (data) {
  http.get(`${BASE_URL}/v1/merchants/current`, {
    headers: { Authorization: `ApiKey ${data.key}` },
    tags: { name: 'current' },
  });
}
