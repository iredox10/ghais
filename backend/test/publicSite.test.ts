import test from 'node:test';
import assert from 'node:assert/strict';
import Fastify from 'fastify';
import { publicSiteRoutes } from '../src/publicSite.js';

test('product and policy pages are public without exposing protected routes', async () => {
  const app = Fastify();
  await app.register(publicSiteRoutes);
  app.get('/v1/auth/me', (_req, reply) => reply.code(401).send({ message: 'Unauthorized.' }));
  try {
    assert.equal((await app.inject('/')).headers.location, '/ghaith');
    for (const url of ['/ghaith', '/ghaith/', '/ghaith/privacy', '/ghaith/terms']) {
      const response = await app.inject(url);
      assert.equal(response.statusCode, 200, url);
      assert.match(response.headers['content-type']!, /text\/html/);
      assert.equal(response.headers['www-authenticate'], undefined);
      assert.match(response.body, /href="\/ghaith\/privacy"/);
      assert.ok(response.headers['content-security-policy']);
    }
    const css = await app.inject('/ghaith/styles.css');
    assert.equal(css.statusCode, 200);
    assert.match(css.headers['content-type']!, /text\/css/);
    assert.equal((await app.inject('/v1/auth/me')).statusCode, 401);
    assert.equal((await app.inject('/ghaith/unknown')).statusCode, 404);
  } finally {
    await app.close();
  }
});
