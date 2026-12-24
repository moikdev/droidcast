const {createElement: h, useState} = require('react');
const fs = require('fs'), path = require('path');
const {List, Action, ActionPanel, Icon, Clipboard, environment} = require('@raycast/api');
module.exports.default = function Tips() {
  const [notes] = useState(() => { const file = path.join(environment.supportPath, 'packing.txt'); fs.writeFileSync(file, 'Rain jacket\nTrain tickets\nCamera'); return file; });
  const look = h(ActionPanel, null, h(Action, {title: 'Copy name', onAction: () => Clipboard.copy('row')}), h(Action.ToggleQuickLook));
  return h(List, {searchBarPlaceholder: 'Search trips', searchBarAccessory: h(List.Dropdown, {tooltip: 'Season of the trip'}, h(List.Dropdown.Item, {title: 'All seasons', value: 'all'}), h(List.Dropdown.Item, {title: 'Winter', value: 'winter'}))},
    h(List.Item, {title: {value: 'Kyoto', tooltip: 'Kyoto, Japan'}, subtitle: {value: '4 nights', tooltip: '9 to 13 January'}, icon: {value: Icon.Train, tooltip: 'By train'},
      accessories: [{text: '¥48k', tooltip: 'Budget: ¥48,000'}, {icon: Icon.Star, tooltip: 'Favorite'}], quickLook: {path: notes, name: 'Packing list'}, actions: look}),
    h(List.Item, {title: 'Lisbon', subtitle: 'No tooltips here', accessories: [{text: 'Plain'}], quickLook: {path: '/etc/hosts'}, actions: look}),
    h(List.Item, {title: 'Bandung', quickLook: {path: '~/missing.txt'}, actions: look}),
    h(List.Item, {title: {value: 'Nowhere', tooltip: 'Not planned yet'}, actions: look}));
};
