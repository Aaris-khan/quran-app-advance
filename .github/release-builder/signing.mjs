// One-shot signing transport. The application is always built from a separate,
// immutable checkout. Only an authenticated ciphertext is read from the live branch.
import * as fs from 'node:fs';
import * as path from 'node:path';
import { fileURLToPath } from 'node:url';
import { isDeepStrictEqual, parseArgs } from 'node:util';
import { spawnSync } from 'node:child_process';
import {
  constants, createCipheriv, createDecipheriv, createHash, createPublicKey,
  generateKeyPairSync, privateDecrypt, publicEncrypt, randomBytes,
} from 'node:crypto';

export const REPOSITORY = 'sundamunda299-rok/quran-app-advance';
export const BRANCH = 'build/signed-apk-0.5.3-48fa2e2';
export const CERTIFICATE = '33:0D:16:11:84:9C:7C:9B:1F:9F:59:2C:45:89:32:F2:5A:E6:F3:AB:A1:BC:7E:8A:BF:BC:9E:68:68:EF:00:4F';
const REQUEST_SCHEMA = 'aaris-github-signing-request-v1';
const ENVELOPE_SCHEMA = 'aaris-github-signing-envelope-v1';
const PAYLOAD_SCHEMA = 'aaris-release-keystore-v1';
const REQUEST_KEYS = ['schema', 'repository', 'runId', 'runAttempt', 'builderSha', 'sourceSha', 'nonce', 'publicKeySha256', 'envelopePath'];
const MAX_ENVELOPE = 64 * 1024;
const MAX_PAYLOAD = 40 * 1024;
const MAX_KEYSTORE = 24 * 1024;
const POLL_MILLIS = 15 * 60 * 1000;

function requireValue(value, message) {
  if (!value) throw new Error(message);
}

function exactKeys(value, keys, label) {
  requireValue(value && typeof value === 'object' && !Array.isArray(value), `${label} must be an object`);
  requireValue(JSON.stringify(Object.keys(value).sort()) === JSON.stringify([...keys].sort()), `${label} fields differ`);
}

function parseJson(raw, label, maximum = MAX_ENVELOPE) {
  requireValue(Buffer.byteLength(raw) <= maximum, `${label} exceeds the size limit`);
  try { return JSON.parse(raw); } catch { throw new Error(`Invalid ${label} JSON`); }
}

function base64(value, label, length = null, maximum = MAX_ENVELOPE) {
  requireValue(typeof value === 'string' && value.length > 0 && value.length <= Math.ceil(maximum / 3) * 4, `Invalid ${label}`);
  requireValue(/^(?:[A-Za-z0-9+/]{4})*(?:[A-Za-z0-9+/]{2}==|[A-Za-z0-9+/]{3}=)?$/.test(value), `Invalid ${label} encoding`);
  const bytes = Buffer.from(value, 'base64');
  requireValue(bytes.toString('base64') === value && bytes.length <= maximum && (length === null || bytes.length === length), `Invalid ${label} size`);
  return bytes;
}

export function publicKeyFingerprint(pem) {
  const key = createPublicKey(pem);
  requireValue(key.asymmetricKeyType === 'rsa' && key.asymmetricKeyDetails?.modulusLength === 3072, 'Expected an RSA-3072 public key');
  return createHash('sha256').update(key.export({ type: 'spki', format: 'der' })).digest('hex');
}

export function validateRequest(request, expected = {}) {
  exactKeys(request, REQUEST_KEYS, 'Signing request');
  requireValue(REQUEST_KEYS.every(key => typeof request[key] === 'string'), 'Signing request values must be strings');
  requireValue(request.schema === REQUEST_SCHEMA && request.repository === REPOSITORY, 'Unexpected signing request identity');
  requireValue(/^[1-9][0-9]*$/.test(request.runId) && /^[1-9][0-9]*$/.test(request.runAttempt), 'Invalid run identity');
  requireValue(/^[0-9a-f]{40}$/.test(request.builderSha) && /^[0-9a-f]{40}$/.test(request.sourceSha), 'Invalid source identity');
  requireValue(/^[0-9a-f]{32}$/.test(request.nonce) && /^[0-9a-f]{64}$/.test(request.publicKeySha256), 'Invalid request nonce or key fingerprint');
  requireValue(request.envelopePath === `.signing/${request.runId}-${request.runAttempt}-${request.nonce}.json`, 'Unexpected envelope path');
  for (const [key, value] of Object.entries(expected)) {
    requireValue(REQUEST_KEYS.includes(key) && request[key] === value, `Signing request mismatch: ${key}`);
  }
  return request;
}

export function makeRequest(identity, publicKey) {
  const request = {
    schema: REQUEST_SCHEMA,
    repository: REPOSITORY,
    runId: identity.runId,
    runAttempt: identity.runAttempt,
    builderSha: identity.builderSha,
    sourceSha: identity.sourceSha,
    nonce: randomBytes(16).toString('hex'),
    publicKeySha256: publicKeyFingerprint(publicKey),
    envelopePath: '',
  };
  request.envelopePath = `.signing/${request.runId}-${request.runAttempt}-${request.nonce}.json`;
  return validateRequest(request);
}

// Canonical AAD: a JSON array of [field, value] pairs in REQUEST_KEYS order.
export function requestAad(request) {
  validateRequest(request);
  return Buffer.from(JSON.stringify(REQUEST_KEYS.map(key => [key, request[key]])), 'utf8');
}

function validatePayload(payload) {
  exactKeys(payload, ['schema', 'keystoreBase64', 'storePassword', 'keyPassword', 'alias'], 'Signing payload');
  requireValue(payload.schema === PAYLOAD_SCHEMA && payload.alias === 'upload', 'Unexpected signing payload identity');
  for (const field of ['storePassword', 'keyPassword']) {
    requireValue(typeof payload[field] === 'string' && payload[field].length > 0 && Buffer.byteLength(payload[field]) <= 4096 && !payload[field].includes('\0'), `Invalid ${field}`);
  }
  const keystore = base64(payload.keystoreBase64, 'keystore', null, MAX_KEYSTORE);
  requireValue(keystore.length >= 4 && keystore.readUInt32BE(0) === 0xfeedfeed, 'Expected a JKS keystore');
  return payload;
}

export function encryptEnvelope(request, publicKey, keystore, storePassword, keyPassword = storePassword) {
  validateRequest(request);
  requireValue(publicKeyFingerprint(publicKey) === request.publicKeySha256, 'Public key fingerprint differs from authenticated request');
  const payload = validatePayload({ schema: PAYLOAD_SCHEMA, keystoreBase64: keystore.toString('base64'), storePassword, keyPassword, alias: 'upload' });
  const plaintext = Buffer.from(JSON.stringify(payload));
  requireValue(plaintext.length <= MAX_PAYLOAD, 'Signing payload exceeds the size limit');
  const aesKey = randomBytes(32), iv = randomBytes(12);
  try {
    const cipher = createCipheriv('aes-256-gcm', aesKey, iv, { authTagLength: 16 });
    cipher.setAAD(requestAad(request));
    const ciphertext = Buffer.concat([cipher.update(plaintext), cipher.final()]);
    const envelope = {
      schema: ENVELOPE_SCHEMA, request,
      wrappedKey: publicEncrypt({ key: publicKey, padding: constants.RSA_PKCS1_OAEP_PADDING, oaepHash: 'sha256' }, aesKey).toString('base64'),
      iv: iv.toString('base64'), ciphertext: ciphertext.toString('base64'), tag: cipher.getAuthTag().toString('base64'),
    };
    requireValue(Buffer.byteLength(JSON.stringify(envelope)) <= MAX_ENVELOPE, 'Signing envelope exceeds the size limit');
    return envelope;
  } finally { aesKey.fill(0); plaintext.fill(0); }
}

export function decryptEnvelope(raw, expectedRequest, privateKey) {
  const envelope = parseJson(raw, 'signing envelope');
  exactKeys(envelope, ['schema', 'request', 'wrappedKey', 'iv', 'ciphertext', 'tag'], 'Signing envelope');
  requireValue(envelope.schema === ENVELOPE_SCHEMA, 'Unexpected envelope schema');
  validateRequest(expectedRequest);
  validateRequest(envelope.request, expectedRequest);
  requireValue(publicKeyFingerprint(createPublicKey(privateKey).export({ type: 'spki', format: 'pem' })) === expectedRequest.publicKeySha256, 'Private key does not match this request');
  let aesKey, plaintext;
  try {
    aesKey = privateDecrypt({ key: privateKey, padding: constants.RSA_PKCS1_OAEP_PADDING, oaepHash: 'sha256' }, base64(envelope.wrappedKey, 'wrapped key', 384));
    requireValue(aesKey.length === 32, 'Invalid AES key size');
    const decipher = createDecipheriv('aes-256-gcm', aesKey, base64(envelope.iv, 'IV', 12), { authTagLength: 16 });
    decipher.setAAD(requestAad(expectedRequest));
    decipher.setAuthTag(base64(envelope.tag, 'authentication tag', 16));
    plaintext = Buffer.concat([decipher.update(base64(envelope.ciphertext, 'ciphertext', null, MAX_PAYLOAD)), decipher.final()]);
    return validatePayload(parseJson(plaintext.toString('utf8'), 'signing payload', MAX_PAYLOAD));
  } finally { aesKey?.fill(0); plaintext?.fill(0); }
}

function mask(value) {
  if (value) process.stdout.write(`::add-mask::${value.replace(/%/g, '%25').replace(/\r/g, '%0D').replace(/\n/g, '%0A')}\n`);
}

function maskPayload(payload) {
  mask(payload.storePassword); mask(payload.keyPassword); mask(payload.keystoreBase64);
}

function runnerPaths() {
  const runId = process.env.GITHUB_RUN_ID, runAttempt = process.env.GITHUB_RUN_ATTEMPT;
  requireValue(/^[1-9][0-9]*$/.test(runId ?? '') && /^[1-9][0-9]*$/.test(runAttempt ?? ''), 'Missing GitHub run identity');
  const temp = process.env.RUNNER_TEMP;
  requireValue(temp && path.isAbsolute(temp), 'Missing runner temporary directory');
  return {
    privateDir: path.join(temp, `aaris-signing-private-${runId}-${runAttempt}`),
    publicDir: path.join(temp, `aaris-signing-request-${runId}-${runAttempt}`),
  };
}

function cleanChildEnvironment(extra = {}) {
  const env = { ...process.env };
  for (const name of Object.keys(env)) {
    if (/TOKEN|PASSWORD|SECRET|KEYSTORE|KEY_PASSWORD/.test(name)) delete env[name];
  }
  return { ...env, ...extra };
}

function command(binary, args, options = {}) {
  const result = spawnSync(binary, args, { encoding: 'utf8', env: cleanChildEnvironment(), maxBuffer: 16 * 1024 * 1024, timeout: 60_000, ...options });
  requireValue(!result.error && result.status === 0, `Command failed: ${path.basename(binary)} (${result.signal ?? result.status ?? 'launch error'})`);
  return result.stdout ?? '';
}

function runnerContext() {
  requireValue(process.env.GITHUB_REPOSITORY === REPOSITORY && process.env.GITHUB_REF === `refs/heads/${BRANCH}`, 'Unexpected GitHub repository or builder branch');
  const workspace = process.env.GITHUB_WORKSPACE;
  requireValue(workspace && path.isAbsolute(workspace), 'Missing GitHub workspace');
  const sourceSha = process.env.AARIS_SOURCE_COMMIT, builderSha = process.env.GITHUB_SHA;
  requireValue(/^[0-9a-f]{40}$/.test(sourceSha ?? '') && /^[0-9a-f]{40}$/.test(builderSha ?? ''), 'Fill the immutable source commit before starting this builder');
  const source = path.join(workspace, 'source'), builder = path.join(workspace, 'builder');
  requireValue(command('git', ['rev-parse', 'HEAD'], { cwd: source }).trim() === sourceSha, 'Application checkout differs from validated source');
  requireValue(command('git', ['rev-parse', 'HEAD'], { cwd: builder }).trim() === builderSha, 'Builder checkout differs from triggering commit');
  command('git', ['diff', '--exit-code', 'HEAD', '--'], { cwd: source });
  requireValue(!fs.existsSync(path.join(source, 'keystore.properties')), 'Unexpected local signing properties in immutable source checkout');
  return { ...runnerPaths(), workspace, source, builder, sourceSha, builderSha, runId: process.env.GITHUB_RUN_ID, runAttempt: process.env.GITHUB_RUN_ATTEMPT };
}

const gradleArguments = ['--no-daemon', '--no-parallel', '--max-workers=1', '--no-build-cache', '--no-configuration-cache', '-Dorg.gradle.configuration-cache=false'];

function gradle(context, task, payload, { quiet = false, minutes = 35 } = {}) {
  maskPayload(payload);
  const tasks = Array.isArray(task) ? task : [task];
  return command('./gradlew', [...gradleArguments, ...tasks, '-PrequireReleaseSigning=true'], {
    cwd: context.source, timeout: minutes * 60_000,
    env: cleanChildEnvironment({ AARIS_KEYSTORE_PATH: path.join(context.privateDir, 'release.jks'), AARIS_KEYSTORE_PASSWORD: payload.storePassword, AARIS_KEY_PASSWORD: payload.keyPassword, AARIS_KEY_ALIAS: 'upload' }),
    ...(quiet ? {} : { stdio: 'inherit' }),
  });
}

function existingPayload() {
  if (!process.env.AARIS_KEYSTORE_BASE64 || !process.env.AARIS_KEYSTORE_PASSWORD) return null;
  return validatePayload({ schema: PAYLOAD_SCHEMA, keystoreBase64: process.env.AARIS_KEYSTORE_BASE64.replace(/\s/g, ''), storePassword: process.env.AARIS_KEYSTORE_PASSWORD, keyPassword: process.env.AARIS_KEY_PASSWORD || process.env.AARIS_KEYSTORE_PASSWORD, alias: 'upload' });
}

function writeKeystore(context, payload) {
  maskPayload(payload);
  fs.writeFileSync(path.join(context.privateDir, 'release.jks'), base64(payload.keystoreBase64, 'keystore', null, MAX_KEYSTORE), { mode: 0o600, flag: 'wx' });
}

function output(name, value) {
  requireValue(process.env.GITHUB_OUTPUT, 'Missing GitHub step output file');
  fs.appendFileSync(process.env.GITHUB_OUTPUT, `${name}=${value}\n`);
}

async function prepare() {
  const context = runnerContext();
  fs.mkdirSync(context.privateDir, { mode: 0o700 });
  let payload;
  try {
    payload = existingPayload();
    if (payload) {
      writeKeystore(context, payload);
      const verification = gradle(context, ':app:verifyReleaseSigningIdentity', payload, { quiet: true, minutes: 8 });
      requireValue(verification.includes(`Verified permanent release certificate SHA-256: ${CERTIFICATE}`), 'Existing signing identity was not verified');
      fs.writeFileSync(path.join(context.privateDir, 'state.json'), JSON.stringify({ mode: 'existing' }), { mode: 0o600 });
      output('needs_request', 'false');
      console.log('Existing repository signing credentials match the permanent certificate.');
      return;
    }
  } catch {
    console.log('Existing repository signing credentials could not be verified; requesting one-time signing material.');
  }
  fs.rmSync(path.join(context.privateDir, 'release.jks'), { force: true });
  const keys = generateKeyPairSync('rsa', { modulusLength: 3072, publicExponent: 65537 });
  const publicKey = keys.publicKey.export({ type: 'spki', format: 'pem' });
  const request = makeRequest(context, publicKey);
  fs.writeFileSync(path.join(context.privateDir, 'private-key.pem'), keys.privateKey.export({ type: 'pkcs8', format: 'pem' }), { mode: 0o600, flag: 'wx' });
  fs.writeFileSync(path.join(context.privateDir, 'state.json'), JSON.stringify({ mode: 'ephemeral', request }), { mode: 0o600, flag: 'wx' });
  fs.mkdirSync(context.publicDir, { mode: 0o700 });
  fs.writeFileSync(path.join(context.publicDir, 'public-key.pem'), publicKey, { mode: 0o600, flag: 'wx' });
  fs.writeFileSync(path.join(context.publicDir, 'request.json'), JSON.stringify(request, null, 2) + '\n', { mode: 0o600, flag: 'wx' });
  output('needs_request', 'true'); output('request_directory', context.publicDir);
  console.log(`Public signing request prepared for run ${context.runId}, attempt ${context.runAttempt}.`);
}

async function pollEnvelope(request) {
  const token = process.env.GITHUB_TOKEN;
  requireValue(token, 'Missing read-only GitHub token');
  const url = new URL(`https://api.github.com/repos/${REPOSITORY}/contents/${request.envelopePath}`);
  url.searchParams.set('ref', BRANCH);
  const deadline = Date.now() + POLL_MILLIS;
  console.log(`Waiting at most 15 minutes for encrypted signing material for run ${request.runId}, attempt ${request.runAttempt}.`);
  while (Date.now() < deadline) {
    let response;
    try {
      response = await fetch(url, { headers: { Authorization: `Bearer ${token}`, Accept: 'application/vnd.github+json', 'X-GitHub-Api-Version': '2022-11-28' }, redirect: 'error', signal: AbortSignal.timeout(Math.min(15_000, deadline - Date.now())) });
    } catch {
      await new Promise(resolve => setTimeout(resolve, 5000));
      continue;
    }
    if (response.ok) {
      const chunks = [];
      let responseBytes = 0;
      for await (const chunk of response.body) {
        responseBytes += chunk.length;
        requireValue(responseBytes <= 2 * MAX_ENVELOPE, 'GitHub file response exceeds the size limit');
        chunks.push(chunk);
      }
      const metadata = parseJson(Buffer.concat(chunks).toString('utf8'), 'GitHub file response', 2 * MAX_ENVELOPE);
      requireValue(metadata.type === 'file' && metadata.path === request.envelopePath && metadata.encoding === 'base64' && Number.isInteger(metadata.size) && metadata.size > 0 && metadata.size <= MAX_ENVELOPE, 'Unexpected signing envelope file metadata');
      const raw = base64(typeof metadata.content === 'string' ? metadata.content.replace(/\n/g, '') : '', 'GitHub file content');
      requireValue(raw.length === metadata.size, 'Signing envelope file size mismatch');
      return raw.toString('utf8');
    }
    requireValue(response.status === 404 || response.status === 429 || response.status >= 500, `GitHub envelope lookup failed (${response.status})`);
    await new Promise(resolve => setTimeout(resolve, 5000));
  }
  throw new Error('Timed out waiting for this run’s encrypted signing envelope');
}

async function hashFile(file) {
  const hash = createHash('sha256');
  for await (const chunk of fs.createReadStream(file)) hash.update(chunk);
  return hash.digest('hex');
}

async function verifyBuiltSource(context) {
  const generatedManifest = 'app/src/main/assets/content-manifest.json';
  const changes = command('git', ['diff', '--name-only', '-z', 'HEAD', '--'], { cwd: context.source }).split('\0').filter(Boolean);
  requireValue(changes.every(name => name === generatedManifest), 'Application source changed during the build');
  if (!changes.length) return;
  const original = parseJson(command('git', ['show', `HEAD:${generatedManifest}`], { cwd: context.source }), 'committed content manifest');
  const actual = parseJson(fs.readFileSync(path.join(context.source, generatedManifest), 'utf8'), 'generated content manifest');
  requireValue(Object.hasOwn(original, 'sqlite_sha256') && Object.hasOwn(actual, 'sqlite_sha256'), 'Missing generated database digest');
  const digest = actual.sqlite_sha256;
  delete original.sqlite_sha256; delete actual.sqlite_sha256;
  requireValue(isDeepStrictEqual(original, actual), 'Content manifest changed beyond the generated SQLite digest');
  requireValue(typeof digest === 'string' && /^[0-9a-f]{64}$/.test(digest) && digest === await hashFile(path.join(context.source, 'app/src/main/assets/quran.sqlite')), 'Generated content manifest does not match its SQLite database');
}

async function build() {
  const context = runnerContext();
  const state = parseJson(fs.readFileSync(path.join(context.privateDir, 'state.json'), 'utf8'), 'local signing state');
  let payload;
  if (state.mode === 'existing') {
    exactKeys(state, ['mode'], 'Local signing state');
    payload = existingPayload();
    requireValue(payload, 'Previously verified repository signing credentials are no longer available');
  } else {
    exactKeys(state, ['mode', 'request'], 'Local signing state');
    requireValue(state.mode === 'ephemeral', 'Unexpected signing mode');
    validateRequest(state.request, { repository: REPOSITORY, runId: context.runId, runAttempt: context.runAttempt, builderSha: context.builderSha, sourceSha: context.sourceSha });
    payload = decryptEnvelope(await pollEnvelope(state.request), state.request, fs.readFileSync(path.join(context.privateDir, 'private-key.pem')));
    writeKeystore(context, payload);
  }
  gradle(context, [':core:lint', ':app:lintDebug', ':app:lintRelease'], payload, { minutes: 20 });
  gradle(context, ':app:assembleRelease', payload);
  const apk = path.join(context.source, 'app/build/outputs/apk/release/app-release.apk');
  requireValue(fs.statSync(apk).size > 0, 'Signed APK is missing');
  const sdk = process.env.ANDROID_HOME || process.env.ANDROID_SDK_ROOT;
  requireValue(sdk && path.isAbsolute(sdk), 'Android SDK path is missing');
  const tools = path.join(sdk, 'build-tools/35.0.0');
  const signature = command(path.join(tools, 'apksigner'), ['verify', '--verbose', '--print-certs', apk]);
  const signers = [...signature.matchAll(/^Signer #[0-9]+ certificate SHA-256 digest: (.+)$/gm)];
  requireValue(signers.length === 1 && signers[0][1].trim().replace(/:/g, '').toUpperCase() === CERTIFICATE.replace(/:/g, ''), 'APK signing certificate does not match the permanent identity');
  command(path.join(tools, 'zipalign'), ['-c', '4', apk]);
  const badging = command(path.join(tools, 'aapt'), ['dump', 'badging', apk]);
  requireValue(/^package: name='com\.aaris\.quran' versionCode='9' versionName='0\.5\.3'/m.test(badging), 'Unexpected APK package or version');
  requireValue(/^sdkVersion:'26'$/m.test(badging) && /^targetSdkVersion:'35'$/m.test(badging), 'Unexpected APK SDK levels');
  requireValue(!/^application-debuggable/m.test(badging), 'Release APK must not be debuggable');
  requireValue(!/^native-code:/m.test(badging), 'Unexpected native ABI dependency in this universal APK');
  await verifyBuiltSource(context);
  const destination = path.join(context.workspace, 'deliverables');
  fs.mkdirSync(destination, { mode: 0o755 });
  const filename = 'Aaris-Quran-v0.5.3-48fa2e2.apk', target = path.join(destination, filename);
  fs.copyFileSync(apk, target, fs.constants.COPYFILE_EXCL);
  const sha256 = await hashFile(target);
  fs.writeFileSync(target + '.sha256', `${sha256}  ${filename}\n`, { flag: 'wx' });
  fs.writeFileSync(path.join(destination, 'build-info.json'), JSON.stringify({
    repository: REPOSITORY, sourceCommit: context.sourceSha, builderCommit: context.builderSha,
    runId: context.runId, runAttempt: context.runAttempt,
    runUrl: `https://github.com/${REPOSITORY}/actions/runs/${context.runId}/attempts/${context.runAttempt}`,
    packageName: 'com.aaris.quran', versionCode: 9, versionName: '0.5.3', minSdk: 26, targetSdk: 35,
    debuggable: false, nativeLibraries: false, certificateSha256: CERTIFICATE,
    apk: filename, apkBytes: fs.statSync(target).size, apkSha256: sha256,
    verification: ['core, debug and release Android lint', 'Gradle permanent signing identity', 'apksigner signature and certificate', 'zipalign', 'aapt package/version/SDK/debug flags', 'unchanged source and authenticated generated database digest'],
  }, null, 2) + '\n', { flag: 'wx' });
  console.log(`Verified ${filename}; SHA-256 ${sha256}`);
}

function encryptLocal() {
  const { values } = parseArgs({ args: process.argv.slice(3), options: Object.fromEntries(['request', 'public-key', 'keystore', 'output', 'repository', 'run', 'attempt', 'builder-sha', 'source-sha'].map(name => [name, { type: 'string' }])) });
  for (const name of ['request', 'public-key', 'keystore', 'output', 'repository', 'run', 'attempt', 'builder-sha', 'source-sha']) requireValue(values[name], `Missing --${name}`);
  const request = validateRequest(parseJson(fs.readFileSync(values.request, 'utf8'), 'signing request'), {
    repository: values.repository, runId: values.run, runAttempt: values.attempt, builderSha: values['builder-sha'], sourceSha: values['source-sha'],
  });
  const key = fs.readFileSync(values.keystore);
  try {
    const envelope = encryptEnvelope(request, fs.readFileSync(values['public-key'], 'utf8'), key, process.env.AARIS_LOCAL_STORE_PASSWORD, process.env.AARIS_LOCAL_KEY_PASSWORD || process.env.AARIS_LOCAL_STORE_PASSWORD);
    fs.writeFileSync(values.output, JSON.stringify(envelope) + '\n', { mode: 0o600, flag: 'wx' });
    console.log(`Encrypted envelope ready for ${request.envelopePath}. No signing credentials were printed.`);
  } finally { key.fill(0); }
}

export function cleanup() {
  const { privateDir, publicDir } = runnerPaths();
  fs.rmSync(privateDir, { recursive: true, force: true });
  fs.rmSync(publicDir, { recursive: true, force: true });
}

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  try {
    const mode = process.argv[2];
    if (mode === 'prepare') await prepare();
    else if (mode === 'build') await build();
    else if (mode === 'cleanup') cleanup();
    else if (mode === 'encrypt') encryptLocal();
    else throw new Error('Choose prepare, build, cleanup, or encrypt');
  } catch (error) {
    console.error(`Signing builder failed: ${error.message}`);
    process.exitCode = 1;
  }
}
