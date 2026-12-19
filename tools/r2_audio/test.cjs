// Run after mirror.py audit and bundle. Miniflare isolates both Workers from production.
const { Miniflare } = require('miniflare');
const { readFileSync, createReadStream, existsSync } = require('node:fs');
const { join } = require('node:path');
const { createHash, randomBytes } = require('node:crypto');
const assert = require('node:assert/strict');

const folder = process.argv[2];
const build = join(__dirname, '../../build/r2-audio');
const code = name => readFileSync(join(build, name + '.mjs'), 'utf8');
const files = JSON.parse(/^const FILES=(.*);$/m.exec(code('reader'))[1]);
const origin = JSON.parse(/^const ORIGIN=(.*);$/m.exec(code('importer'))[1]);
const token = randomBytes(32).toString('hex');
const headers = { Authorization: 'Bearer ' + token };
const base = 'https://audio.example.org/';
const worker = { modules: true, compatibilityDate: '2026-07-30', r2Buckets: { AUDIO: 'test-audio' } };
const mf = new Miniflare({
  workers: [
    { ...worker, name: 'reader', script: code('reader') },
    { ...worker, name: 'importer', script: code('importer'), bindings: { IMPORT_TOKEN: token },
      outboundService: { node(req, res) {
        assert(!req.headers.authorization);
        const prefix = new URL(origin).pathname;
        assert(req.url.startsWith(prefix));
        const key = req.url.slice(prefix.length);
        assert(Object.hasOwn(files, key));
        res.writeHead(200, { 'Content-Length': files[key][0], 'Content-Type': 'application/octet-stream' });
        createReadStream(join(folder, key)).pipe(res);
      } } }
  ]
});

async function check() {
  const from = await mf.getWorker('importer');
  const to = await mf.getWorker('reader');
  const bucket = await mf.getR2Bucket('AUDIO', 'reader');
  const upload = key => from.fetch(base + key, { method: 'POST', headers });
  const get = (key, Range, validator) => to.fetch(base + key, {
    headers: { Range, ...(validator && { 'If-Range': validator }) }
  });
  assert.equal((await from.fetch(base + 'anything', { method: 'POST' })).status, 403);
  assert.equal((await upload('other/file')).status, 404);
  assert.equal((await to.fetch(base + 'anything')).status, 404);
  assert.equal((await to.fetch(base + 'anything', { method: 'PUT' })).status, 405);
  const keys = Object.keys(files).filter(k => !process.argv[3] || k.includes(process.argv[3]));
  assert(keys.length);
  let count = 0, bytes = 0;
  for (const key of keys) {
    const [size, sha] = files[key];
    assert(existsSync(join(folder, key)), key);
    if (!count) {
      assert.equal((await to.fetch(base + key)).status, 404);
      await bucket.put(key, 'conflict');
      assert.equal((await upload(key)).status, 409);
      assert.equal((await to.fetch(base + key)).status, 502);
      await bucket.delete(key);
    }
    const imported = await upload(key);
    assert.equal(imported.status, 200, 'import ' + key + ' ' + (await imported.text()).slice(0, 150));
    assert.equal((await (await upload(key)).json()).state, 'verified');
    const head = await to.fetch(base + key, { method: 'HEAD' });
    assert.equal(head.status, 200, 'head ' + key);
    assert.equal(head.headers.get('Content-Length'), String(size));
    const etag = head.headers.get('etag');
    assert.equal(etag, '"' + sha + '"');
    const full = await to.fetch(base + key);
    assert.equal(full.status, 200);
    const hash = createHash('sha256');
    for await (const chunk of full.body) hash.update(chunk);
    assert.equal(hash.digest('hex'), sha, key);
    const start = Math.max(0, size - 257);
    const partial = await get(key, 'bytes=' + start + '-', etag);
    assert.equal(partial.status, 206);
    assert.equal(partial.headers.get('Content-Range'), 'bytes ' + start + '-' + (size - 1) + '/' + size);
    const resumed = Buffer.from(await partial.arrayBuffer());
    const tail = [];
    for await (const chunk of createReadStream(join(folder, key), { start })) tail.push(chunk);
    assert.deepEqual(resumed, Buffer.concat(tail), key);
    const middle = await get(key, 'bytes=38-89');
    assert.equal(middle.status, 206);
    const bounded = Buffer.from(await middle.arrayBuffer());
    const first = [];
    for await (const chunk of createReadStream(join(folder, key), { start: 38, end: 89 })) first.push(chunk);
    assert.deepEqual(bounded, Buffer.concat(first), key);
    if (!count) {
      for (const range of ['bytes=2-1', 'bytes=' + size + '-', 'bytes=1-3,5-6']) {
        assert.equal((await get(key, range)).status, 416);
      }
      const reset = await get(key, 'bytes=8-', '"stale"');
      assert.equal(reset.status, 200);
      await reset.body.cancel();
    }
    // Only the isolated simulator's copy is removed between fixtures.
    await bucket.delete(key);
    count++;
    bytes += size;
    if (count % 50 === 0) console.log('Verified', count);
  }
  console.log('PASS', count, 'objects,', bytes, 'bytes in local R2');
}
check().catch(err => { console.error(err); process.exitCode = 1; }).finally(() => mf.dispose());
