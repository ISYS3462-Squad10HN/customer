// Customer sign-in while parts of Identity are down (#95), on two real Identity instances.
// Usage: node verification/identity-failover.mjs [scenario ...]   See 95-identity-failover.md.
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { randomBytes } from 'node:crypto';
import { fileURLToPath } from 'node:url';

const gateway = 'http://127.0.0.1:18095/api';
const password = 'Synthetic1!';
const instances = ['identity-1', 'identity-2'];
const env = {
  ...process.env,
  REGISTRY_PASSWORD: randomBytes(16).toString('hex'),
  IDENTITY_PASSWORD: randomBytes(16).toString('hex'),
  SEALING_KEY: randomBytes(32).toString('base64'),
  ACCESS_KEY: randomBytes(32).toString('base64'),
};
const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

function run(command, ...args) {
  const options = {
    env,
    encoding: 'utf8',
    maxBuffer: 2 ** 28,
    stdio: ['ignore', 'pipe', 'pipe'],
  };
  return execFileSync(command, args, options).trim();
}
const file = fileURLToPath(new URL('identity-failover.yml', import.meta.url));
const compose = (...args) => run('docker', 'compose', '-f', file, ...args);
const container = (service) => `roomscanner-identity-failover-${service}-1`;
const docker = (action, service) => run('docker', action, container(service));
const sql = (store, query) =>
  run(
    'docker',
    'exec',
    container(store),
    'psql',
    '-U',
    'identity',
    '-Atc',
    query,
  );
const redis = (...args) =>
  run(
    'docker',
    'exec',
    '-e',
    `REDISCLI_AUTH=${env.IDENTITY_PASSWORD}`,
    container('redis'),
    'redis-cli',
    ...args,
  );
const address = (service) =>
  run(
    'docker',
    'inspect',
    '-f',
    '{{range .NetworkSettings.Networks}}{{.IPAddress}}{{end}}',
    container(service),
  );

async function call(method, path, body, headers = {}) {
  const start = performance.now();
  const response = await fetch(gateway + path, {
    method,
    headers: { 'content-type': 'application/json', ...headers },
    body: body && JSON.stringify(body),
    signal: AbortSignal.timeout(20_000),
  });
  const text = await response.text();
  const json = text ? JSON.parse(text) : {};
  const ms = Math.round(performance.now() - start);
  if (path === '/auth/sessions' && response.status !== 200) {
    assert.equal(
      json.accessToken,
      undefined,
      'a refused sign-in must not return a token',
    );
    assert.equal(
      response.headers.get('set-cookie'),
      null,
      'a refused sign-in must not set a cookie',
    );
  }
  return {
    status: response.status,
    code: json.code,
    json,
    ms,
    cookie: response.headers.get('set-cookie'),
  };
}
const signIn = (login, secret = password) =>
  call('POST', '/auth/sessions', { ...login, password: secret });
const many = (count, work) =>
  Promise.all(Array.from({ length: count }, (_, i) => work(i)));

let next = Number.parseInt(randomBytes(3).toString('hex'), 16) % 10_000_000;
/** A new active customer. Japan is stored on shard A and South Korea on shard B. */
async function customer(country) {
  next += 1;
  const digits = String(next).padStart(8, '0');
  const [dialCode, number, shard] =
    country === 'JP'
      ? ['+81', `90${digits}`, 'shard-a']
      : ['+82', `10${digits}`, 'shard-b'];
  const byEmail = { email: `failover-${next}@example.test` };
  const byPhone = { phone: { dialCode, number } };
  const created = await call('POST', '/auth/registrations', {
    ...byEmail,
    ...byPhone,
    countryOfResidence: country,
    birthday: '1998-04-12',
    passportNumber: null,
    password,
    repeatPassword: password,
  });
  assert.equal(
    created.status,
    201,
    `registration answered ${created.status} ${created.code}`,
  );
  // No mail server here, so the activation link is replaced by its result.
  const id = sql(
    shard,
    `UPDATE customer_account SET status = 'ACTIVE' WHERE email = '${byEmail.email}' RETURNING customer_id`,
  );
  return { byEmail, byPhone, id: id.split('\n')[0] };
}

/** Sign-in reads so far, by store and by the Identity instance that asked. */
function reads() {
  const pattern =
    /client=(\S+) .*execute .*(?:SELECT customer_id, email, dial_code|SELECT r\.customer_id, r\.shard_id FROM login)/;
  return Object.fromEntries(
    ['directory', 'shard-a', 'shard-b'].map((store) => {
      const log = run('sh', '-c', `docker logs ${container(store)} 2>&1`);
      const clients = log.split('\n').map((line) => pattern.exec(line)?.[1]);
      return [store, clients.filter(Boolean)];
    }),
  );
}
async function countReads(work) {
  const before = reads();
  const result = await work();
  const after = reads();
  return {
    result,
    reads: ['directory', 'shard-a', 'shard-b']
      .map((s) => after[s].length - before[s].length)
      .join('/'),
  };
}

/** Repeats until the work succeeds several times in a row, so that both instances have answered. */
async function recovers(work, limit) {
  const start = Date.now();
  for (let inARow = 0; inARow < 8; await sleep(100)) {
    assert.ok(Date.now() - start < limit, `no recovery within ${limit} ms`);
    inARow = (await work()).status === 200 ? inARow + 1 : 0;
  }
  return Date.now() - start;
}
const range = (answers) => {
  const times = answers.map((answer) => answer.ms);
  return `${Math.min(...times)}-${Math.max(...times)} ms`;
};
const all = (answers, status, code) =>
  assert.deepEqual(
    [...new Set(answers.map((a) => `${a.status} ${a.code}`))],
    [`${status} ${code}`],
  );

const scenarios = {
  async routing(a, b) {
    for (const [name, login, cold, hot] of [
      ['email on shard A', a.byEmail, '1/1/0', '0/1/0'],
      ['phone on shard A', a.byPhone, '1/1/0', '0/1/0'],
      ['email on shard B', b.byEmail, '1/0/1', '0/0/1'],
      ['phone on shard B', b.byPhone, '1/0/1', '0/0/1'],
    ]) {
      redis('FLUSHALL');
      const first = await countReads(() => signIn(login));
      const second = await countReads(() => signIn(login));
      assert.deepEqual([first.result.status, second.result.status], [200, 200]);
      assert.deepEqual(
        [first.reads, second.reads],
        [cold, hot],
        'reads of directory/A/B',
      );
      console.log(
        `  ${name}: directory/A/B reads ${cold} cold, ${hot} from Redis`,
      );
    }
    await many(8, () => signIn(b.byEmail));
    const served = new Set(reads()['shard-b']);
    assert.ok(
      instances.every((i) => served.has(address(i))),
      'both instances must take part',
    );
    console.log('  both instances answered sign-ins');
  },

  async refusals(a) {
    const wrong = await signIn(a.byEmail, 'Wrong1!');
    const unknown = await signIn({ email: 'nobody@example.test' });
    all([wrong, unknown], 401, 'UNAUTHENTICATED');
    assert.equal(
      wrong.json.message,
      unknown.json.message,
      'the answer must not reveal which accounts exist',
    );
    const incomplete = [
      { ...a.byEmail },
      { ...a.byEmail, password: '' },
      { password },
      {},
      { ...a.byEmail, ...a.byPhone, password },
    ];
    all(
      await Promise.all(
        incomplete.map((body) => call('POST', '/auth/sessions', body)),
      ),
      400,
      'VALIDATION_FAILED',
    );
    for (const headers of [{}, { authorization: 'Bearer x.y.z' }]) {
      assert.equal(
        (await call('GET', '/customers/me', undefined, headers)).status,
        401,
      );
    }
    console.log(
      '  wrong password and unknown account: the same 401; incomplete: 400; no or false token: 401',
    );
  },

  async lockout() {
    const victim = await customer('KR');
    const answers = [];
    for (let i = 0; i < 5; i += 1)
      answers.push(
        (await signIn(i % 2 ? victim.byEmail : victim.byPhone, 'Wrong1!'))
          .status,
      );
    assert.deepEqual(answers, [401, 401, 401, 401, 423]);
    all(await many(4, () => signIn(victim.byEmail)), 423, 'ACCOUNT_LOCKED');
    console.log(
      '  five wrong passwords across both instances lock the account on both',
    );
  },

  async staleRoute(a, b) {
    redis('FLUSHALL');
    await signIn(a.byEmail);
    const [key] = redis('--scan', '--pattern', 'identity:route:*').split('\n');
    const foreign = redis('GET', key);
    const ttl = Number(redis('TTL', key));
    assert.ok(ttl > 0 && ttl <= 86_400, `the route must expire, TTL ${ttl}`);
    redis('FLUSHALL');
    await signIn(b.byEmail);
    const [target] = redis('--scan', '--pattern', 'identity:route:*').split(
      '\n',
    );
    redis('SET', target, foreign);
    const answer = await signIn(b.byEmail);
    assert.equal(answer.status, 200);
    assert.equal(
      answer.json.customer.customerId,
      b.id,
      'a stale route must not open another account',
    );
    assert.notEqual(
      redis('GET', target),
      foreign,
      'the stale route must be replaced',
    );
    console.log(
      "  a route that points to another customer's account opens the right account and is replaced",
    );
  },

  async residenceChange() {
    const mover = await customer('JP');
    const session = await signIn(mover.byEmail);
    const headers = {
      authorization: `Bearer ${session.json.accessToken}`,
      'content-type': 'application/merge-patch+json',
    };
    const moved = await call(
      'PATCH',
      '/customers/me',
      { countryOfResidence: 'KR' },
      headers,
    );
    assert.equal(
      moved.status,
      200,
      `profile edit answered ${moved.status} ${moved.code}`,
    );
    const first = await signIn(mover.byEmail);
    assert.deepEqual(
      [first.status, first.json.customer.customerId],
      [200, mover.id],
    );
    const second = await countReads(() => signIn(mover.byEmail));
    assert.equal(second.reads, '0/0/1');
    console.log(
      '  after a move from Japan to South Korea, sign-in reads only shard B',
    );
  },

  async frozenShard(a, b) {
    await shardOutage(a, b, 'pause', 'unpause');
  },
  async stoppedShard(a, b) {
    await shardOutage(a, b, 'kill', 'start');
  },

  async frozenDirectory(a) {
    redis('FLUSHALL');
    docker('pause', 'directory');
    const answers = await many(4, () => signIn(a.byEmail));
    docker('unpause', 'directory');
    all(answers, 503, 'SERVICE_UNAVAILABLE');
    console.log(
      `  no route: 503 in ${range(answers)}; back after ${await recovers(() => signIn(a.byEmail), 60_000)} ms`,
    );
  },

  async stoppedRedis(a) {
    docker('kill', 'redis');
    const right = await many(4, () => signIn(a.byEmail));
    const wrong = await many(4, () => signIn(a.byEmail, 'Wrong1!'));
    docker('start', 'redis');
    all([...right, ...wrong], 503, 'SERVICE_UNAVAILABLE');
    console.log(
      `  no lockout store: 503 in ${range([...right, ...wrong])}; back after ${await recovers(() => signIn(a.byEmail), 60_000)} ms`,
    );
  },

  async killedInstance(a, b) {
    await instanceOutage(a, b, 'kill', 'start');
  },
  async frozenInstance(a, b) {
    await instanceOutage(a, b, 'pause', 'unpause');
  },

  async noInstance(a) {
    for (const instance of instances) docker('kill', instance);
    await sleep(6000);
    const answers = await many(6, () => signIn(a.byEmail));
    all(answers, 503, 'SERVICE_UNAVAILABLE');
    for (const instance of instances) docker('start', instance);
    console.log(
      `  no instance: 503 in ${range(answers)}; back after ${await recovers(() => signIn(a.byEmail), 90_000)} ms`,
    );
  },
};

async function shardOutage(a, b, down, up) {
  await Promise.all([signIn(a.byEmail), signIn(b.byEmail)]);
  docker(down, 'shard-a');
  const others = [];
  let over = false;
  const watch = (async () => {
    for (; !over; await sleep(200)) others.push(await signIn(b.byEmail));
  })();
  // Four for each instance. Three failures in a row open a breaker.
  const slow = await many(8, () => signIn(a.byEmail));
  const fast = await many(8, (i) =>
    signIn(a.byEmail, i % 2 ? password : 'Wrong1!'),
  );
  over = true;
  await watch;
  docker(up, 'shard-a');
  all([...slow, ...fast], 503, 'SERVICE_UNAVAILABLE');
  assert.ok(
    slow.every((answer) => answer.ms < 6000),
    `too slow: ${range(slow)}`,
  );
  assert.ok(
    fast.every((answer) => answer.ms < 1000),
    `not refused at once: ${range(fast)}`,
  );
  assert.ok(
    others.length > 3 && others.every((answer) => answer.status === 200),
    'shard B must not notice',
  );
  const back = await recovers(() => signIn(a.byEmail), 45_000);
  console.log(
    `  shard A: 503 in ${range(slow)}, then at once in ${range(fast)}; shard B: ${others.length} of ${others.length} signed in; A back after ${back} ms`,
  );
}

async function instanceOutage(a, b, down, up) {
  const answers = [];
  const start = Date.now();
  let over = false;
  const customers = many(4, async (i) => {
    for (await sleep(i * 75); !over; await sleep(300)) {
      const sent = Date.now() - start;
      answers.push({ sent, ...(await signIn(i % 2 ? a.byEmail : b.byEmail)) });
    }
  });
  const lostAddress = address('identity-1');
  const served = () =>
    reads()['shard-b'].filter((client) => client === lostAddress).length;
  const earlier = served();
  await sleep(1500);
  assert.ok(
    served() > earlier,
    'the instance must serve customers when it is lost',
  );
  const lost = Date.now() - start;
  docker(down, 'identity-1');
  await sleep(18_000);
  over = true;
  await customers;
  docker(up, 'identity-1');
  const failed = answers.filter((answer) => answer.status !== 200);
  const last = Math.max(0, ...failed.map((answer) => answer.sent - lost));
  assert.ok(
    failed.every((answer) => [503, 504].includes(answer.status)),
    'only 503 or 504',
  );
  assert.ok(last < 10_000, `the lost instance was still used after ${last} ms`);
  assert.ok(
    failed.every((answer) => answer.ms < 13_000),
    'the gateway must answer within 12 seconds',
  );
  const count = reads()['shard-b'].filter(
    (client) => client === address('identity-1'),
  ).length;
  const again = Date.now();
  while (
    reads()['shard-b'].filter((client) => client === address('identity-1'))
      .length === count
  ) {
    assert.ok(Date.now() - again < 90_000, 'the instance never came back');
    assert.equal(
      (await signIn(b.byEmail)).status,
      200,
      'its return must not fail a sign-in',
    );
    await sleep(200);
  }
  const loss = failed.length
    ? `${failed.length} of ${answers.length} sign-ins failed (${[...new Set(failed.map((answer) => answer.status))].join(' and ')}), the last one sent ${last} ms after the loss`
    : `none of ${answers.length} sign-ins failed`;
  console.log(
    `  ${loss}; the instance served again after ${Date.now() - again} ms`,
  );
}

const chosen = process.argv.slice(2);
const unknown = chosen.filter((name) => !(name in scenarios));
if (unknown.length)
  throw new Error(
    `Unknown: ${unknown}. Choose from ${Object.keys(scenarios).join(', ')}`,
  );
let failures = 0;
try {
  compose('down', '-v');
  compose('up', '-d');
  const start = Date.now();
  for (
    let serving = [];
    !instances.every((i) => serving.includes(address(i)));
    await sleep(500)
  ) {
    assert.ok(Date.now() - start < 120_000, 'the stack did not start');
    const answer = await signIn({ email: 'nobody@example.test' }).catch(
      () => undefined,
    );
    if (answer?.status === 401) serving = reads().directory;
  }
  const [a, b] = [await customer('JP'), await customer('KR')];
  for (const name of chosen.length ? chosen : Object.keys(scenarios)) {
    console.log(name);
    try {
      await scenarios[name](a, b);
    } catch (error) {
      failures += 1;
      console.error(`  FAILED: ${error.message}`);
      break;
    }
  }
} finally {
  if (process.env.KEEP_STACK !== '1') compose('down', '-v');
}
console.log(
  failures
    ? 'Failed.'
    : 'All scenarios passed. Local stack, synthetic customers.',
);
process.exitCode = failures ? 1 : 0;
