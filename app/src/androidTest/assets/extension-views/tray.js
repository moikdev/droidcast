const {createElement: h} = require('react');
const {MenuBarExtra} = require('@raycast/api');
module.exports.default = () => h(MenuBarExtra, {title: 'Tray'}, h(MenuBarExtra.Item, {title: 'Item'}));
