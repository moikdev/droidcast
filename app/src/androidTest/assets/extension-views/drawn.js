const React = require("react"), fs = require("fs"), { Grid, environment } = require("@raycast/api");
const file = environment.supportPath + "/drawn.svg", other = environment.supportPath + "/../other-fixture/drawn.svg";
fs.writeFileSync(file, `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 10 10"><rect width="10" height="10" fill="#1e5096"/></svg>`);
module.exports.default = () => React.createElement(Grid, { inset: Grid.Inset.Zero },
  React.createElement(Grid.Item, { title: "Own file", content: file }),
  React.createElement(Grid.Item, { title: "Another extension's file", content: other }));
