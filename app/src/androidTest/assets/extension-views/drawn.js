const React = require("react"), fs = require("fs"), { Action, ActionPanel, Grid, environment } = require("@raycast/api");
const file = environment.supportPath + "/drawn.svg", other = environment.supportPath + "/../other-fixture/drawn.svg";
const draw = (color) => fs.writeFileSync(file, `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 10 10"><rect width="10" height="10" fill="${color}"/></svg>`);
draw("#1e5096");
module.exports.default = () => {
  const [times, setTimes] = React.useState(0);
  const again = React.createElement(ActionPanel, null, React.createElement(Action, { title: "Draw again", onAction: () => { draw("#96501e"); setTimes(times + 1); } }));
  return React.createElement(Grid, { inset: Grid.Inset.Zero },
    React.createElement(Grid.Item, { title: "Own file", subtitle: `Drawn again: ${times}`, content: file, accessory: { icon: file }, actions: again }),
    React.createElement(Grid.Item, { title: "Another extension's file", content: other }));
};
