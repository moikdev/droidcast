const {createElement: h} = require('react');
const {Detail, Icon, Color} = require('@raycast/api');
const markdown = `# Formula page

The area is \\(A = \\pi r^2\\), and a [reference link](https://example.com/circle "Circle geometry, chapter 2") explains it.

$$
x = \\frac{-b \\pm \\sqrt{b^2 - 4ac}}{2a}
$$

It costs $5 and $6. A matrix has no plain form:

\\[ \\begin{pmatrix} 1 & 2 \\\\ 3 & 4 \\end{pmatrix} \\]

![Badge](badge.svg?raycast-width=96&raycast-height=96)
`;
module.exports.default = () => h(Detail, {markdown, metadata: h(Detail.Metadata, null,
  h(Detail.Metadata.Label, {title: 'Status', text: 'Checked', icon: {source: Icon.CheckCircle, tintColor: Color.Green}}),
  h(Detail.Metadata.TagList, {title: 'Topics'}, h(Detail.Metadata.TagList.Item, {text: 'Geometry', icon: Icon.Compass, color: Color.Blue}), h(Detail.Metadata.TagList.Item, {text: 'Ink', color: '#000'})))});
