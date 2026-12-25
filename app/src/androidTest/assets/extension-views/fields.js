const {createElement: h} = require('react');
const {Form, Action, ActionPanel, Clipboard} = require('@raycast/api');
module.exports.default = () => h(Form, {searchBarAccessory: h(Form.LinkAccessory, {text: 'Open the guide', target: 'https://example.com/guide'}),
  actions: h(ActionPanel, null, h(Action.SubmitForm, {title: 'Save', onSubmit: values => Clipboard.copy('saved:' + values.name + ':' + values.city)}))},
  h(Form.Description, {title: 'About', text: 'Everything here stays on this device.'}),
  h(Form.TextField, {id: 'name', title: 'Name', defaultValue: 'Sari'}),
  h(Form.Dropdown, {id: 'city', title: 'City', defaultValue: 'oslo'},
    h(Form.Dropdown.Section, {title: 'Asia'}, h(Form.Dropdown.Item, {title: 'Jakarta', value: 'jakarta'}), h(Form.Dropdown.Item, {title: 'Osaka', value: 'osaka'})),
    h(Form.Dropdown.Section, {title: 'Europe'}, h(Form.Dropdown.Item, {title: 'Oslo', value: 'oslo'}))));
