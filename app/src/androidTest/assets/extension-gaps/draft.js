const {createElement: h, useEffect, useRef, useState} = require('react');
const {Form, Action, ActionPanel, Clipboard, Icon, Color, useNavigation, popToRoot} = require('@raycast/api');
const Nested = () => {
  const first = useRef(), text = useRef();
  useEffect(() => text.current.focus(), []);
  return h(Form, {navigationTitle: 'Nested', enableDrafts: true}, h(Form.TextField, {id: 'first', ref: first, title: 'First text'}), h(Form.TextField, {id: 'nested', ref: text, title: 'Nested text'}));
};
module.exports.default = function Draft(props) {
  const draft = props.draftValues, place = useRef(), notes = useRef(), flag = useRef(), by = useRef(), {push} = useNavigation();
  const [checked] = useState(draft ? 'Draft opened, date is ' + (draft.day instanceof Date ? 'a date' : typeof draft.day) : 'New trip');
  return h(Form, {enableDrafts: true, actions: h(ActionPanel, null,
      h(Action.SubmitForm, {title: 'Save trip', onSubmit: values => Clipboard.copy(JSON.stringify(values))}),
      h(Action, {title: 'Focus notes', onAction: () => notes.current.focus()}),
      h(Action, {title: 'Focus travel choice', onAction: () => by.current.focus()}),
      h(Action, {title: 'Reset fields', onAction: () => [place, notes, flag, by].forEach(field => field.current.reset())}),
      h(Action, {title: 'Open nested form', onAction: () => push(h(Nested))}),
      h(Action, {title: 'Leave without a draft', onAction: () => popToRoot()}))},
    h(Form.Description, {text: checked}),
    h(Form.TextField, {id: 'place', ref: place, title: 'Destination', defaultValue: draft?.place ?? 'Bandung'}),
    h(Form.TextArea, {id: 'notes', ref: notes, title: 'Notes', defaultValue: draft?.notes}),
    h(Form.PasswordField, {id: 'secret', title: 'Booking password', defaultValue: draft?.secret}),
    h(Form.Dropdown, {id: 'by', ref: by, title: 'Travel by', defaultValue: draft?.by ?? 'train'},
      h(Form.Dropdown.Item, {title: 'Train', value: 'train', icon: {source: Icon.Train, tintColor: Color.Blue}}),
      h(Form.Dropdown.Item, {title: 'Plane', value: 'plane', icon: {source: Icon.Airplane, tintColor: Color.Orange}}),
      h(Form.Dropdown.Item, {title: 'On foot', value: 'foot', icon: '🥾'}), h(Form.Dropdown.Item, {title: 'Undecided', value: 'none'})),
    h(Form.DatePicker, {id: 'day', title: 'Leaving on', type: Form.DatePicker.Type.Date, defaultValue: draft ? draft.day : new Date(2027, 0, 9, 0, 0, 0, 1)}),
    h(Form.Checkbox, {id: 'flag', ref: flag, title: 'Extras', label: 'Travel insurance', defaultValue: draft?.flag ?? false}));
};
