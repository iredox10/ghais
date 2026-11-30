import { test } from 'node:test';
import assert from 'node:assert/strict';

test('login shell is public while credentials and APIs remain protected under /admin', async () => {
  process.env.ADMIN_USERNAME = 'login-test';
  process.env.ADMIN_PASSWORD = 'login-test-password-123';
  process.env.DATABASE_URL = 'postgres://test:test@127.0.0.1:1/login_test';
  const { app } = await import('../server/index.js');
  const { default: express } = await import('express');
  const host = express();
  host.use('/admin', app);
  const server = host.listen(0, '127.0.0.1');
  await new Promise(resolve => server.once('listening', resolve));
  const url = `http://127.0.0.1:${server.address().port}/admin`;
  const auth = 'Basic ' + Buffer.from('login-test:login-test-password-123').toString('base64');
  try {
    for (const page of ['/', '/users', '/analytics', '/settings']) {
      const shell = await fetch(url + page);
      assert.equal(shell.status, 200, page);
      assert.equal(shell.headers.get('www-authenticate'), null, page);
      assert.match(await shell.text(), /<div id="root"><\/div>/);
    }
    for (const endpoint of ['/api/auth', '/api/overview', '/api/export/users']) {
      const response = await fetch(url + endpoint);
      assert.equal(response.status, 401, endpoint);
      assert.equal(response.headers.get('www-authenticate'), null);
    }
    assert.equal((await fetch(url + '/api/auth', {headers:{Authorization:'Basic invalid'}})).status, 401);
    const signedIn = await fetch(url + '/api/auth', {headers:{Authorization:auth}});
    assert.equal(signedIn.status, 200);
    assert.deepEqual(await signedIn.json(), {authenticated:true});
    const signedOut = await fetch(url + '/api/auth');
    assert.equal(signedOut.status, 401, 'authentication must not depend on shared server state');
  } finally {
    await new Promise(resolve => server.close(resolve));
  }
});
