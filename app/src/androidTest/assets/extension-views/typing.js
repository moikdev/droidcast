// A form whose extension answers slowly, as a busy one does, and records what it was given and what it published.
const {createElement: h, useState} = require('react');
const {Form, Action, ActionPanel, Clipboard} = require('@raycast/api');
const trace = [], busy = () => { const until = performance.now() + 120; while (performance.now() < until); };
const host = globalThis.__tinycastHost, render = host.render;
host.render = (id, tree) => {
  const find = node => node?.props?.id === 'name' ? node.props.value : (node?.children || []).map(find).find(v => v !== undefined);
  trace.push('returned ' + JSON.stringify(find(JSON.parse(tree)))); return render(id, tree);
};
module.exports.default = function Typing() {
  const [name, setName] = useState(''), [upper, setUpper] = useState(''), [secret, setSecret] = useState(''), [notes, setNotes] = useState('');
  const slow = set => value => { busy(); set(value); };
  return h(Form, {actions: h(ActionPanel, null,
    h(Action.SubmitForm, {title: 'Save', onSubmit: values => Clipboard.copy('saved:' + JSON.stringify([values.name, values.upper, values.secret, values.notes, values.free, values.fixed]))}),
    h(Action, {title: 'Clear name', onAction: () => setName('')}),
    h(Action, {title: 'Copy trace', onAction: () => Clipboard.copy('trace:' + JSON.stringify(trace))}))},
    h(Form.TextField, {id: 'name', title: 'Name', value: name, onChange: value => { trace.push('sent ' + JSON.stringify(value)); busy(); setName(value); }}),
    h(Form.TextField, {id: 'upper', title: 'Upper case', value: upper, onChange: slow(value => setUpper(value.toUpperCase()))}),
    h(Form.PasswordField, {id: 'secret', title: 'Secret', value: secret, onChange: slow(setSecret)}),
    h(Form.TextArea, {id: 'notes', title: 'Notes', value: notes, onChange: slow(setNotes)}),
    h(Form.TextField, {id: 'free', title: 'Free', defaultValue: '', onChange: busy}),
    h(Form.TextField, {id: 'fixed', title: 'Fixed', value: 'fixed', onChange: busy}));
};
