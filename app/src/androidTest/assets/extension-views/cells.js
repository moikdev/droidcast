const {createElement: h, useState} = require('react');
const {Grid, Action, ActionPanel, Icon, Color, Image, Clipboard} = require('@raycast/api');
const icons = ['Airplane', 'Bell', 'Calendar', 'Cloud', 'Code', 'Heart', 'Lock', 'Moon', 'Number07', 'Star'];
module.exports.default = function Cells() {
  const [count, setCount] = useState(6);
  const item = (title, content, extra) => h(Grid.Item, {key: title, id: title, title, content, ...extra,
    actions: h(ActionPanel, null, h(Action, {title: 'Copy title', onAction: () => Clipboard.copy('cell:' + title)}))});
  return h(Grid, {columns: 5, inset: Grid.Inset.Large, searchBarPlaceholder: 'Search fixture cells', pagination: {hasMore: count < 18, pageSize: 6, onLoadMore: () => setCount(n => n + 6)}},
    h(Grid.Section, {title: 'Built-in icons', subtitle: 'Five columns'}, icons.map((name, i) => item(name, {source: Icon[name], tintColor: i % 2 ? Color.Blue : Color.Orange}))),
    h(Grid.Section, {title: 'Wide pictures', subtitle: 'Two columns, 16:9, filled', columns: 2, aspectRatio: '16/9', fit: Grid.Fit.Fill, inset: Grid.Inset.Zero},
      item('Filled', 'photo.svg'), item('With accessory', 'photo.svg', {accessory: {icon: Icon.CheckCircle, tooltip: 'Saved'}})),
    h(Grid.Section, {title: 'Masks and fallbacks', subtitle: 'Three columns', columns: 3},
      item('Circle', {source: 'photo.svg', mask: Image.Mask.Circle}), item('Fallback', {source: 'missing.png', fallback: Icon.Image}), item('File icon', {fileIcon: '/Applications/Safari.app'})),
    h(Grid.Section, {title: 'More', columns: 3}, Array.from({length: count}, (_, i) => item('More ' + (i + 1), 'badge.svg'))));
};
