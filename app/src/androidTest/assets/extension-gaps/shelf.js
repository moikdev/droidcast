const {createElement: h} = require('react');
const {Grid, Action, ActionPanel, Icon} = require('@raycast/api');
module.exports.default = () => h(Grid, {columns: 3, inset: Grid.Inset.Large}, ['Harbor', 'Temple', 'Garden'].map((name, i) => h(Grid.Item, {key: name, title: name,
  content: {value: [Icon.Boat, Icon.Building, Icon.Leaf][i], tooltip: name + ', taken in January'}, accessory: {icon: Icon.Star, tooltip: 'Favorite'},
  quickLook: {path: require('path').join(require('@raycast/api').environment.assetsPath, 'harbor.svg')},
  actions: h(ActionPanel, null, h(Action, {title: 'Open', onAction() {}}), h(Action.ToggleQuickLook, {title: 'Preview photo', shortcut: {modifiers: ['cmd', 'shift'], key: 'y'}}))})));
