import { check } from 'k6';
import exec from 'k6/execution';
import http from 'k6/http';

const readiness = '/actuator/health/readiness';
const targets = [
  { name: 'web', url: 'http://web:8080/', verify: body => body.includes('<title>RoomScanner | Customer Portal</title>') },
  ...[
    ['gateway', 'api-gateway:8080'],
    ['registry', 'service-registry:8761'],
    ['identity', 'identity-service:8081'],
    ['discovery', 'discovery-service:8082'],
    ['commerce', 'commerce-service:8083'],
    ['event', 'event-service:8084'],
    ['review', 'review-service:8085'],
  ].map(([name, host]) => ({
    name,
    url: 'http://' + host + readiness,
    verify: body => JSON.parse(body).status === 'UP',
  })),
];

const profile = __ENV.ROOMSCANNER_PERF_MODE || 'stress';
if (profile !== 'smoke' && profile !== 'stress') throw new Error('Unknown performance profile: ' + profile);

const smoke = profile === 'smoke';
const pacing = smoke
  ? { executor: 'constant-arrival-rate', rate: 16, duration: '15s', preAllocatedVUs: 8, maxVUs: 20 }
  : {
    executor: 'ramping-arrival-rate',
    startRate: 16,
    preAllocatedVUs: 25,
    maxVUs: 100,
    stages: [
      { duration: '30s', target: 40 },
      { duration: '45s', target: 40 },
      { duration: '30s', target: 80 },
      { duration: '45s', target: 80 },
      { duration: '30s', target: 150 },
      { duration: '45s', target: 150 },
      { duration: '20s', target: 16 },
    ],
  };

const durationLimit = smoke ? 1500 : 750;
export const options = {
  scenarios: {
    readiness: { ...pacing, timeUnit: '1s', gracefulStop: '10s' },
  },
  thresholds: {
    http_req_failed: ['rate<0.01'],
    checks: ['rate>=0.99'],
    dropped_iterations: ['count==0'],
    ...Object.fromEntries(targets.flatMap(({ name }) => [
      ['http_req_duration{component:' + name + '}', ['p(95)<' + durationLimit]],
      ['http_req_failed{component:' + name + '}', ['rate<0.01']],
      ['checks{component:' + name + '}', ['rate>=0.99']],
    ])),
  },
};

export default function () {
  const target = targets[exec.scenario.iterationInTest % targets.length];
  const response = http.get(target.url, { timeout: '3s', tags: { name: target.name, component: target.name } });
  check(response, {
    'component is ready': ({ status, body }) => {
      if (status !== 200 || typeof body !== 'string') return false;
      try {
        return target.verify(body);
      } catch {
        return false;
      }
    },
  }, { component: target.name });
}

export function handleSummary(data) {
  return { stdout: 'ROOMSCANNER_K6_SUMMARY ' + JSON.stringify({ profile, durationLimit, ...data }) + '\n' };
}
