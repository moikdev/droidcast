const {createElement: h, useState} = require('react');
const {List, Action, ActionPanel, Icon, Color, Image, Clipboard, Keyboard} = require('@raycast/api');
const copy = (title, text, extra) => h(Action, {key: title, title, onAction: () => Clipboard.copy(text), ...extra});
const people = Array.from({length: 60}, (_, i) => 'Person ' + String(i + 1).padStart(2, '0'));
module.exports.default = function Rows() {
  const [count, setCount] = useState(12), [kind, setKind] = useState('all'), [priority, setPriority] = useState('none'), [due, setDue] = useState('no date');
  const panel = name => h(ActionPanel, null,
    h(ActionPanel.Section, null,
      copy('Copy name', name, {icon: Icon.CopyClipboard}),
      copy('Copy link', 'link:' + name, {icon: Icon.Link, shortcut: {modifiers: ['cmd', 'shift'], key: 'l'}})),
    h(ActionPanel.Section, null,
      h(ActionPanel.Submenu, {title: 'Set priority', icon: Icon.Flag, shortcut: {modifiers: ['cmd'], key: 'e'}},
        ...['High', 'Medium', 'Low'].map(p => h(Action, {key: p, title: p, icon: {source: Icon.CircleFilled, tintColor: {High: Color.Red, Medium: Color.Orange, Low: Color.Blue}[p]}, onAction: () => setPriority(p)}))),
      h(Action.PickDate, {title: 'Set due date', type: Action.PickDate.Type.Date, onChange: date => setDue(date ? date.toISOString().slice(0, 4) : 'no date')})),
    h(ActionPanel.Section, null, copy('Remove', 'removed:' + name, {icon: Icon.Trash, style: Action.Style.Destructive, shortcut: Keyboard.Shortcut.Common.RemoveAll})));
  const day = 86400000;
  return h(List, {searchBarPlaceholder: 'Search fixture rows', pagination: {hasMore: count < 60, pageSize: 12, onLoadMore: () => setCount(n => n + 12)},
    searchBarAccessory: h(List.Dropdown, {tooltip: 'Kind', storeValue: true, onChange: setKind},
      h(List.Dropdown.Item, {title: 'Everything', value: 'all', icon: Icon.List}),
      h(List.Dropdown.Section, {title: 'Only'}, h(List.Dropdown.Item, {title: 'Pictures', value: 'pictures', icon: Icon.Image}), h(List.Dropdown.Item, {title: 'People', value: 'people', icon: Icon.Person})))},
    kind !== 'people' && h(List.Section, {title: 'Pictures', subtitle: '7'},
      h(List.Item, {title: 'Built-in icon', subtitle: 'Tinted with a Raycast color', icon: {source: Icon.Heart, tintColor: Color.Red}, actions: panel('Built-in icon'),
        accessories: [{tag: {value: priority, color: Color.Green}}, {text: due}, {icon: Icon.Star, tooltip: 'Starred'}]}),
      h(List.Item, {title: 'Package SVG', subtitle: 'Clip path, mask and reused shapes', icon: 'badge.svg', actions: panel('Package SVG'), accessories: [{date: new Date(Date.now() - 3 * day)}, {tag: new Date(Date.now() + 9 * day)}]}),
      h(List.Item, {title: 'Dark variant', subtitle: 'Picks the @dark file', icon: 'theme.svg', actions: panel('Dark variant'), accessories: [{text: {value: 'dark', color: Color.Purple}, icon: Icon.Moon}]}),
      h(List.Item, {title: 'Round picture', subtitle: 'Circle mask', icon: {source: 'photo.svg', mask: Image.Mask.Circle}, actions: panel('Round picture')}),
      h(List.Item, {title: 'Missing picture', subtitle: 'Uses its fallback', icon: {source: 'missing.png', fallback: Icon.Person}, actions: panel('Missing picture')}),
      h(List.Item, {title: 'Unsafe SVG', subtitle: 'A script is refused', icon: 'script.svg', actions: panel('Unsafe SVG')}),
      h(List.Item, {title: 'Number and emoji', icon: Icon.Number42, actions: panel('Number and emoji'), accessories: [{icon: '🌱', text: 'emoji'}]})),
    kind !== 'pictures' && h(List.Section, {title: 'People'}, people.slice(0, count).map((name, i) => h(List.Item, {key: name, id: name, title: name, icon: Icon.PersonCircle, actions: panel(name), accessories: [{text: String(i + 1)}]}))));
};
