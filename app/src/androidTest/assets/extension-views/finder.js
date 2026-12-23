const {createElement: h, useState} = require('react');
const {List} = require('@raycast/api');
const busy = () => { const until = performance.now() + 120; while (performance.now() < until); };
module.exports.default = function Finder() {
  const [text, setText] = useState('');
  return h(List, {searchText: text, searchBarPlaceholder: 'Search in upper case', onSearchTextChange: value => { busy(); setText(value.toUpperCase().slice(0, 10)); }},
    h(List.Item, {title: 'Searching ' + text}));
};
