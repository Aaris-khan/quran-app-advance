// The bundle prepends the reviewed FILES map. A request uses at most one R2 read.
function interval(header, size) {
  const match = /^bytes=(\d+)-(\d*)$/.exec(header);
  if (!match) return null;
  const offset = Number(match[1]);
  const end = match[2] ? Number(match[2]) : size - 1;
  if (!Number.isSafeInteger(offset) || !Number.isSafeInteger(end) ||
      offset > end || end >= size) return null;
  return { offset, length: end - offset + 1 };
}

export default {
  async fetch(request, env) {
    const head = request.method === 'HEAD';
    if (!head && request.method !== 'GET') return new Response(null, { status: 405 });
    const url = new URL(request.url);
    const key = url.pathname.slice(1);
    if (url.search || !Object.hasOwn(FILES, key)) return new Response(null, { status: 404 });
    const [size, sha256] = FILES[key];
    const etag = '"' + sha256 + '"';
    const validator = request.headers.get('If-Range');
    let range;
    if (!head && request.headers.has('Range') && (validator === null || validator === etag)) {
      range = interval(request.headers.get('Range'), size);
      if (!range) return new Response(null, {
        status: 416, headers: { 'Content-Range': 'bytes */' + size }
      });
    }
    const object = head ? await env.AUDIO.head(key) : await env.AUDIO.get(key, { range });
    if (!object) return new Response(null, { status: 404 });
    if (object.size !== size || object.checksums.toJSON().sha256 !== sha256 ||
        (range && (object.range?.offset !== range.offset || object.range.length !== range.length))) {
      await object.body?.cancel();
      return new Response(null, { status: 502 });
    }
    const headers = new Headers({
      'Accept-Ranges': 'bytes', 'ETag': etag,
      'Cache-Control': 'public, max-age=31536000, immutable, no-transform',
      'Content-Length': String(range ? range.length : size),
      'Content-Type': key.endsWith('.m4a') ? 'audio/mp4' : key.endsWith('.zip') ?
        'application/zip' : 'application/octet-stream',
      'X-Content-Type-Options': 'nosniff'
    });
    if (range) headers.set('Content-Range',
      'bytes ' + range.offset + '-' + (range.offset + range.length - 1) + '/' + size);
    return new Response(head ? null : object.body, { status: range ? 206 : 200, headers });
  }
};
