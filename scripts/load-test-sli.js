import http from 'k6/http';
import { check, sleep } from 'k6';

// k6 load test verifying AISafe SLIs/SLOs (docs/slis-slos.md).
// Usage:
//   SSL_CERT_FILE=deploy/pki/out/ca.crt k6 run \
//     -e AUTH_URL=https://localhost:10445/realms/aisafe/protocol/openid-connect/token \
//     -e FLIGHT_OPS_URL=https://localhost:10443 \
//     -e AIRPORTS_ROUTES_URL=https://localhost:10442 \
//     -e AIRCRAFT_MAINTENANCE_URL=https://localhost:10441 \
//     -e PASSWORD="$AISAFE_USERS_PASSWORD" \
//     scripts/load-test-sli.js

export const options = {
  stages: [
    { duration: '30s', target: 10 },
    { duration: '1m', target: 20 },
    { duration: '30s', target: 0 },
  ],
  thresholds: {
    http_req_duration: ['p(95)<500'],
    http_req_failed: ['rate<0.005'],
  },
};

export function setup() {
  const authUrl = __ENV.AUTH_URL || 'https://localhost:10445/realms/aisafe/protocol/openid-connect/token';
  const username = __ENV.USERNAME || 'planner';
  const password = __ENV.PASSWORD;
  if (!password) {
    throw new Error('PASSWORD environment variable is required');
  }
  const res = http.post(authUrl, {
    grant_type: 'password',
    client_id: __ENV.CLIENT_ID || 'aisafe-cli',
    username,
    password,
  });
  check(res, { 'keycloak login 200': (r) => r.status === 200 });
  return { token: res.json('access_token') };
}

export default function (data) {
  const headers = { Authorization: `Bearer ${data.token}` };
  const aircraftId = __ENV.AIRCRAFT_ID || 'CS-TKA';
  const foUrl = __ENV.FLIGHT_OPS_URL || 'https://localhost:10443';
  const arUrl = __ENV.AIRPORTS_ROUTES_URL || 'https://localhost:10442';
  const amUrl = __ENV.AIRCRAFT_MAINTENANCE_URL || 'https://localhost:10441';

  const v3Res = http.get(`${foUrl}/api/v3/flights?aircraftId=${aircraftId}`, { headers });
  check(v3Res, {
    'flight-ops v3 status 200': (r) => r.status === 200,
  });

  const v2Res = http.get(`${foUrl}/api/v2/flights?aircraftId=${aircraftId}`, { headers });
  check(v2Res, {
    'flight-ops v2 status 200': (r) => r.status === 200,
    'flight-ops v2 has RFC 9745 Deprecation header': (r) => /^@\d+$/.test(r.headers['Deprecation'] || ''),
    'flight-ops v2 has Sunset header': (r) => Boolean(r.headers['Sunset']),
  });

  const arRes = http.get(`${arUrl}/api/routes`, { headers });
  check(arRes, { 'airports-routes status 200': (r) => r.status === 200 });

  const amRes = http.get(`${amUrl}/api/aircrafts`, { headers });
  check(amRes, { 'aircraft-maintenance status 200': (r) => r.status === 200 });

  sleep(0.5);
}
