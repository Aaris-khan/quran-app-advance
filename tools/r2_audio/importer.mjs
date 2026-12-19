// Temporary import deployment. Never include this handler or its secret in the reader.
async function digest(text) {
  return crypto.subtle.digest('SHA-256', new TextEncoder().encode(text));
}

export default {
  async fetch(request, env) {
    if (request.method !== 'POST' || !env.IMPORT_TOKEN || env.IMPORT_TOKEN.length < 32 ||
        !crypto.subtle.timingSafeEqual(await digest(request.headers.get('Authorization') || ''),
          await digest('Bearer ' + env.IMPORT_TOKEN))) return new Response(null, { status: 403 });
    const url = new URL(request.url);
    const key = url.pathname.slice(1);
    if (url.search || !Object.hasOwn(FILES, key)) return new Response(null, { status: 404 });
    const [size, sha256] = FILES[key];
    const previous = await env.AUDIO.head(key);
    if (previous) {
      if (previous.size !== size || previous.checksums.toJSON().sha256 !== sha256)
        return new Response(null, { status: 409 });
      return Response.json({ key, state: 'verified' });
    }
    // Do not forward request headers, caller data, or credentials to GitHub.
    const source = await fetch(ORIGIN + key, { headers: {
      'User-Agent': 'Aaris-Quran-audio-mirror', 'Accept-Encoding': 'identity'
    }, redirect: 'follow' });
    if (source.status !== 200 || Number(source.headers.get('Content-Length')) !== size ||
        !source.body || !source.url.startsWith('https://')) {
      await source.body?.cancel();
      return new Response(null, { status: 502 });
    }
    // R2 checks the digest before publishing. The largest archive exceeds Worker memory.
    const saved = await env.AUDIO.put(key, source.body, {
      sha256, onlyIf: new Headers({ 'If-None-Match': '*' }), storageClass: 'Standard'
    });
    if (!saved || saved.size !== size || saved.checksums.toJSON().sha256 !== sha256)
      return new Response(null, { status: 409 });
    return Response.json({ key, state: 'copied' });
  }
};
