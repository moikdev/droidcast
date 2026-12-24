// AI.ask in the Android adapter, with a stand-in for the native host. The device tests use the real one.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const path = require('node:path');
let cases = 0;
async function test(name, body) { await body(); cases++; process.stdout.write(`PASS ${name}\n`); }
function fixture(allowed = true) {
  const calls = [], failures = [];
  const AndroidHost = {
    invoke: (id, api, method, args) => calls.push([id, api, method, JSON.parse(args)]),
    invokeSync: (api, method) => { calls.push([api, method]); return JSON.stringify({ok: true, value: allowed}); },
    failed: message => failures.push(message)
  };
  const rejecting = () => { throw new Error('not supported'); };
  const raw = {AI: {ask: rejecting, refreshModels: rejecting, Model: Object.freeze({})}, BrowserExtension: {}, Toast: class { _serialize() {} },
    environment: {commandName: 'owned', canAccess: () => false}};
  const context = vm.createContext({window: {setTimeout, clearTimeout, setInterval, clearInterval}, AndroidHost});
  vm.runInContext(fs.readFileSync(path.join(__dirname, '../../main/assets/android-runtime.js'), 'utf8'), context);
  const load = () => {
    const module = {exports: {}};
    context.__tinycastCompile('module.exports = require("@raycast/api");', 'owned.js')
      (module.exports, name => name === '@raycast/api' ? raw : name === 'events' ? require('node:events') : {}, module, 'owned.js', '.');
    return module.exports;
  };
  return {api: load(), load, raw, calls, failures, host: context.__androidAi};
}
(async () => {
  await test('ask sends the prompt and creativity, streams pieces and resolves with all of them', async () => {
    const f = fixture(), pieces = [];
    const answer = f.api.AI.ask('Hé', {model: 'openai-gpt-4o', creativity: 'low'});
    assert.equal(answer.on('data', piece => pieces.push(piece)), answer);
    assert.deepEqual(f.calls, [['ai-1', 'ai', 'ask', ['ai-1', 'Hé', 'low']]]);
    f.host.data('ai-1', 'Bon'); f.host.data('ai-1', 'jour'); f.host.settle('ai-1', true, 'null'); f.host.data('ai-1', 'late');
    assert.equal(await answer, 'Bonjour'); assert.deepEqual(pieces, ['Bon', 'jour']);
  });
  await test('parallel requests stay apart and a failure rejects with its message', async () => {
    const f = fixture(), first = f.api.AI.ask('a'), second = f.api.AI.ask('b', {creativity: 1.5});
    assert.deepEqual(f.calls[1][3], ['ai-2', 'b', 1.5]); assert.deepEqual(f.calls[0][3], ['ai-1', 'a', null]);
    f.host.data('ai-2', 'B'); f.host.settle('ai-1', false, 'No answer'); f.host.settle('ai-2', true, 'null');
    await assert.rejects(first, {message: 'No answer'}); assert.equal(await second, 'B');
  });
  await test('a signal cancels the request once, before, during and after it', async () => {
    const f = fixture(), during = new AbortController(), answer = f.api.AI.ask('a', {signal: during.signal});
    during.abort(); f.host.data('ai-1', 'late'); f.host.settle('ai-1', true, 'null');
    await assert.rejects(answer, {name: 'AbortError'});
    assert.deepEqual(f.calls.slice(1), [['ai-1-abort', 'ai', 'abort', ['ai-1']]]);
    await assert.rejects(f.api.AI.ask('b', {signal: AbortSignal.abort()}), {name: 'AbortError'}); assert.equal(f.calls.length, 2);
    const after = new AbortController(), done = f.api.AI.ask('c', {signal: after.signal});
    f.host.settle('ai-3', true, 'null'); after.abort(); assert.equal(await done, ''); assert.equal(f.calls.length, 3);
  });
  await test('an error in a data listener stops the command instead of vanishing', async () => {
    const f = fixture(), answer = f.api.AI.ask('a'); answer.on('data', () => { throw new Error('owned listener'); });
    f.host.data('ai-1', 'x'); assert.match(f.failures[0], /owned listener/); f.host.settle('ai-1', true, 'null'); assert.equal(await answer, 'x');
  });
  await test('only AI asks the host for access, and the rest of both objects is untouched', async () => {
    for (const allowed of [true, false]) {
      const f = fixture(allowed), {environment, BrowserExtension} = f.api;
      assert.equal(environment.canAccess(undefined), false); assert.equal(environment.canAccess(BrowserExtension), false); assert.deepEqual(f.calls, []);
      assert.equal(environment.canAccess(f.api.AI), allowed); assert.deepEqual(f.calls, [['ai', 'canAccess']]);
      assert.equal(environment.commandName, 'owned'); assert.equal(f.api.environment, f.load().environment); assert.equal(f.api.AI, f.load().AI);
      assert.equal(f.api.AI.Model, f.raw.AI.Model); assert.throws(() => f.api.AI.refreshModels(), /not supported/);
    }
  });
  process.stdout.write(`${cases} AI adapter cases passed\n`);
})().catch(error => { console.error(error); process.exit(1); });
