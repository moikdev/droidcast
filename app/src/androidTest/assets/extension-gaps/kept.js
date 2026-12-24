const {createElement: h, useState} = require('react');
const {Form, Action, ActionPanel, Clipboard} = require('@raycast/api');
module.exports.default = function Kept() {
  const [owned, setOwned] = useState('mine');
  return h(Form, {actions: h(ActionPanel, null, h(Action.SubmitForm, {title: 'Log ride', onSubmit: values => Clipboard.copy(JSON.stringify(values))}))},
    h(Form.TextField, {id: 'bike', title: 'Bike', storeValue: true, defaultValue: 'City bike'}),
    h(Form.TextField, {id: 'note', title: 'Note'}),
    h(Form.TextField, {id: 'owned', title: 'Controlled', storeValue: true, value: owned, onChange: setOwned}),
    h(Form.PasswordField, {id: 'pin', title: 'Lock code', storeValue: true}),
    h(Form.Checkbox, {id: 'helmet', label: 'Helmet', storeValue: true, defaultValue: false}),
    h(Form.DatePicker, {id: 'day', title: 'Day', storeValue: true, type: Form.DatePicker.Type.Date, defaultValue: new Date(2027, 0, 9, 0, 0, 0, 1)}));
};
