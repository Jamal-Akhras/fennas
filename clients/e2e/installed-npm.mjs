import assert from 'node:assert/strict';

import { receipt } from 'fennas';
import { anthropic } from 'fennas/anthropic';
import { openai } from 'fennas/openai';

const requests = [];

async function gateway(input, init) {
  const request = new Request(input, init);
  const url = new URL(request.url);
  requests.push(url.pathname);
  assert.equal(request.method, 'GET');
  assert.equal(url.origin, 'http://127.0.0.1:1');
  assert.equal(request.headers.get('X-Fennas-Data-Class'), 'public');
  const isOpenAI = url.pathname === '/v1/models';
  if (isOpenAI) {
    assert.equal(request.headers.get('Authorization'), 'Bearer test-key');
  } else {
    assert.equal(url.pathname, '/anthropic/v1/models');
    assert.ok(
      request.headers.get('Authorization') === 'Bearer test-key'
      || request.headers.get('X-Api-Key') === 'test-key',
    );
  }
  const body = isOpenAI
    ? { object: 'list', data: [] }
    : { data: [], has_more: false, first_id: null, last_id: null };
  return Response.json(body, { headers: { 'X-Fennas-Trace-Id': 'test-trace' } });
}

for (const factory of [openai, anthropic]) {
  const client = factory({
    baseURL: 'http://127.0.0.1:1/',
    apiKey: 'test-key',
    dataClass: 'public',
    maxRetries: 0,
    fetch: gateway,
  });
  const { data, response } = await client.models.list().withResponse();
  assert.deepEqual(data.data, []);
  assert.equal(receipt(response).traceId, 'test-trace');
}
assert.deepEqual(requests, ['/v1/models', '/anthropic/v1/models']);
