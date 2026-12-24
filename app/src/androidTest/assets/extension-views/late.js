const {createElement: h, useState} = require('react');
const {List, Action, ActionPanel, Icon, Clipboard} = require('@raycast/api');
module.exports.default = function Late() {
  const [names, setNames] = useState(['One', 'Two', 'Three']);
  const later = change => () => { setTimeout(() => setNames(change), 1500); };
  return h(List, {searchBarPlaceholder: 'Search late rows'}, names.map(name => h(List.Item, {key: name, title: name,
    icon: name === 'One' ? {value: Icon.Star, tooltip: 'Favourite'} : Icon.Circle, accessories: [{text: '42', tooltip: 'Votes'}],
    actions: h(ActionPanel, null, h(Action, {title: 'Copy name', onAction: () => Clipboard.copy('late:' + name)}),
      h(Action, {title: 'Add a row above in a moment', shortcut: {modifiers: ['cmd'], key: 'e'}, onAction: later(all => ['New', ...all])}),
      h(Action, {title: 'Remove this row in a moment', shortcut: {modifiers: ['cmd'], key: 'r'}, onAction: later(all => all.filter(other => other !== name))}))})));
};
