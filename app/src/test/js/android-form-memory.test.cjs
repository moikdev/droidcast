// Drafts, remembered values, focus() and the submit report, without the generated runtime.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const path = require('node:path');
let cases = 0;
function test(name, body) { body(); cases++; process.stdout.write(`PASS ${name}\n`); }
function fixture() {
  const Form = props => props;
  for (const kind of ['TextField', 'PasswordField', 'DatePicker', 'Checkbox']) Form[kind] = props => props;
  const refs = {}, react = {field: '', useReducer: () => [0, () => {}], useRef: value => refs[react.field] ||= {current: value}};
  const calls = [], context = vm.createContext({window: {setTimeout, clearTimeout, setInterval, clearInterval}, AndroidHost: {focusField: id => calls.push(id)}});
  vm.runInContext(fs.readFileSync(path.join(__dirname, '../../main/assets/android-runtime.js'), 'utf8'), context);
  const module = {exports: {}};
  context.__tinycastCompile('module.exports = require("@raycast/api");', 'owned.js')(module.exports, name => name === 'react' ? react : {Form, Toast: class { _serialize() {} }}, module, 'owned.js', '.');
  return {context, calls, render: (kind, props) => { react.field = props.id; return module.exports.Form[kind](props); }};
}
const start = (f, launchProps) => {
  let seen; const original = vm.runInContext('JSON.parse', f.context);
  f.context.__tinycast = {start(session, config) { seen = vm.runInContext('JSON', f.context).parse(config).launchProps; assert.equal(vm.runInContext('JSON.parse', f.context), original); }};
  f.context.__androidStart('session', JSON.stringify({launchProps})); assert.equal(vm.runInContext('JSON.parse', f.context), original); return seen;
};
test('a draft reaches the command with real dates and the JSON object is left as it was', () => {
  const props = start(fixture(), {arguments: {}, draftValues: {place: 'Kyoto', day: {$date: '2027-01-09T00:00:00.001Z'}, none: null}});
  assert.equal(Object.prototype.toString.call(props.draftValues.day), '[object Date]'); assert.equal(props.draftValues.day.getTime(), Date.UTC(2027, 0, 9, 0, 0, 0, 1));
  assert.equal(props.draftValues.place, 'Kyoto'); assert.equal(props.draftValues.none, null); assert.equal(start(fixture(), {arguments: {}}).draftValues, undefined);
});
test('a remembered value replaces the default only, and stays for reset()', () => {
  const f = fixture(); f.context.__androidFormStored(JSON.stringify({name: 'Sari', pin: '4711', day: {$date: '2027-01-09T00:00:00.001Z'}, off: false}));
  assert.equal(f.render('TextField', {id: 'name', storeValue: true, defaultValue: 'x'}).defaultValue, 'Sari');
  f.context.__androidFormStored('{"name":"Later"}');
  assert.equal(f.render('TextField', {id: 'name', storeValue: true, defaultValue: 'x'}).defaultValue, 'Sari');
  f.context.__androidFormStored(JSON.stringify({name: 'Sari', pin: '4711', day: {$date: '2027-01-09T00:00:00.001Z'}, off: false}));
  assert.equal(f.render('DatePicker', {id: 'day', storeValue: true}).defaultValue.getUTCFullYear(), 2027);
  assert.equal(f.render('Checkbox', {id: 'off', storeValue: true, defaultValue: true}).defaultValue, false);
  assert.equal(f.render('PasswordField', {id: 'pin', storeValue: true}).defaultValue, undefined);
});
test('fields that do not ask, that the extension controls or that a draft fills keep their own value', () => {
  const f = fixture(); start(f, {draftValues: {drafted: 'From the draft'}});
  f.context.__androidFormStored('{"plain":"old","held":"old","drafted":"old"}');
  assert.equal(f.render('TextField', {id: 'plain', defaultValue: 'own'}).defaultValue, 'own');
  const held = f.render('TextField', {id: 'held', storeValue: true, value: ''}); assert.equal(held.value, ''); assert.equal(held.defaultValue, undefined);
  assert.equal(f.render('TextField', {id: 'drafted', storeValue: true, defaultValue: 'From the draft'}).defaultValue, 'From the draft');
});
test('focus() reaches Android and other commands do not', () => {
  const f = fixture(); f.context.__tinycastHost.fieldCommand('focus', 'name'); f.context.__tinycastHost.fieldCommand('other', 'name'); assert.deepEqual(f.calls, ['name']);
});
process.stdout.write(`${cases} form memory cases passed\n`);
