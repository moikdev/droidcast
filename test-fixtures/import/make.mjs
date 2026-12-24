// Writes the synthetic import fixtures. Needs macOS for Apple's archive encoder: node test-fixtures/import/make.mjs
// Everything here is invented. No real Tinycast or Raycast export was used.
import { createCipheriv, scryptSync } from "node:crypto";
import { execFileSync } from "node:child_process";
import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";
import { gzipSync } from "node:zlib";

const here = dirname(fileURLToPath(import.meta.url));
const output = join(here, "../../app/src/androidTest/assets/import");
const work = mkdtempSync(join(tmpdir(), "import-fixtures-"));
const json = (value) => JSON.stringify(value, null, 2);
const uuid = (n) => `00000000-0000-4000-8000-${String(n).padStart(12, "0")}`;

function seal(name, files) {
  const root = join(work, name);
  mkdirSync(root);
  for (const [path, content] of Object.entries(files)) {
    mkdirSync(dirname(join(root, path)), { recursive: true });
    writeFileSync(join(root, path), content);
  }
  execFileSync(join(work, "seal"), [root, join(output, name + ".tinycast")]);
}
execFileSync("swiftc", ["-O", join(here, "seal.swift"), "-o", join(work, "seal")]);

// Varied text, so Apple's encoder uses its entropy-coded blocks and not only LZVN.
let seed = 7;
const words = "harbor lantern meadow copper violet orbit thistle granite willow ember".split(" ");
const next = () => (seed = (seed * 48271) % 2147483647);
const essay = "# Field notes\n\n" + Array.from({ length: 6000 }, () => words[next() % 10] + (next() % 97)).join(" ") + "\n";

seal("small", { "manifest.json": json({ format: 2, appVersion: "0.0.0", createdAt: "2026-12-01T08:00:00Z", counts: { notes: 1 } }), "notes/Hello.md": "Hi\n" });
seal("sample", {
  "manifest.json": json({ format: 2, appVersion: "0.0.0", createdAt: "2026-12-01T08:00:00Z",
    counts: { configuration: 9, clipboard: 5, snippets: 4, notes: 3, quicklinks: 7, customCommands: 1, windowManagement: 0, learning: 4 } }),
  "quicklinks.json": json({ quicklinks: [
    { id: uuid(1).toUpperCase(), name: "Search docs", link: "https://example.com/search?q={argument}", isEnabled: true, showsInRootSearch: true, pinnedAt: 786000000, createdAt: 786000000 },
    { id: uuid(2).toUpperCase(), name: "Team page", link: "example.com/team", openWithBundleID: "com.example.browser", isEnabled: true, showsInRootSearch: true, createdAt: 786000000 },
    { id: uuid(3).toUpperCase(), name: "Mail support", link: "mailto:help@example.com", isEnabled: true, showsInRootSearch: true, createdAt: 786000000 },
    { id: uuid(4).toUpperCase(), name: "Projects folder", link: "~/Projects", isEnabled: true, showsInRootSearch: true, createdAt: 786000000 },
    { id: uuid(5).toUpperCase(), name: "Look up clipboard", link: "https://example.com/?q={clipboard}", isEnabled: true, showsInRootSearch: true, createdAt: 786000000 },
    { id: uuid(6).toUpperCase(), name: "Old wiki", link: "https://wiki.example.com", isEnabled: false, showsInRootSearch: true, createdAt: 786000000 },
    { id: uuid(7).toUpperCase(), name: "Team page", link: "https://example.com/team", isEnabled: true, showsInRootSearch: true, createdAt: 786000000 },
  ], customCommands: [{ name: "Hidden here", command: "echo no" }] }),
  "settings.json": json({ settings: { clipboardEnabled: true }, favoriteApps: ["command:create-note", "com.example.editor"],
    hotkeys: { togglePalette: { combo: {} }, commands: { "command:show-notes": { combo: {} } } },
    launcherAliases: { ["quicklink:" + uuid(1)]: "Docs", "snippet:/Users/example/Snippets/signature.md": "sign", "com.example.editor": "ed", "command:search-emoji": "calc", "command:create-note": "two words" } }),
  "custom-commands.json": json({ customCommands: [{ name: "Say hi", command: "echo hi" }] }),
  "window-management.json": json({ windowLayouts: [] }),
  "clipboard/items.jsonl": [
    { kind: "text", text: "Pinned address\n12 Example Street", createdAt: "2026-01-01T00:00:00Z", pinnedAt: "2026-01-02T00:00:00Z" },
    { kind: "text", text: "Newest copied text", createdAt: "2026-11-30T10:00:00Z", sourceBundleID: "com.example.editor" },
    { kind: "text", text: "Older copied text", createdAt: "2026-11-01T10:00:00Z" },
    { kind: "image", imageName: "a.png", createdAt: "2026-11-01T10:00:00Z" },
    { kind: "file", text: "/Users/example/report.pdf", createdAt: "2026-11-01T10:00:00Z" },
  ].map((clip) => JSON.stringify(clip) + "\n").join(""),
  "clipboard/images/a.png": Buffer.from(Array.from({ length: 3000 }, () => next() % 256)),
  "snippets/signature.md": '---\nname: "Signature"\nkeyword: "!sig"\nenabled: true\nshow_confirmation: false\npinned: true\n---\nRegards,\n{argument name="Name"}\n',
  "snippets/standup-notes.md": '---\nkeyword: "my standup"\n---\nToday: {date}\n',
  "snippets/broken.md": '---\nname: Broken\n---\nText\n',
  "snippets/retired.md": '---\nname: "Retired"\nenabled: false\n---\nOld text\n',
  "notes/Café plan.md": "# Café plan\n\n- [ ] Book a table\n",
  "notes/Untitled 2.md": "\n## Packing list\n- Charger\n",
  "notes/Field notes.md": essay,
  "learning/ranking.json": json({
    "command:search-files": { anchor: "2027-02-06T08:00:00Z", openedAt: "2026-12-01T07:00:00Z", searchTerms: ["fi"] },
    ["quicklink:" + uuid(1)]: { anchor: "2027-02-20T08:00:00Z", openedAt: "2026-12-01T07:00:00Z", searchTerms: [] },
    "com.example.editor": { anchor: "2027-02-20T08:00:00Z", openedAt: "2026-12-01T07:00:00Z", searchTerms: [] },
    "command:create-snippet": { anchor: "2026-11-01T08:00:00Z", openedAt: "2026-08-01T07:00:00Z", searchTerms: [] } }),
  "learning/emoji.json": "[]", "learning/calculator.json": "[]",
});

const command = (group, name, extra) => ({ extensionId: `e:r:${group}`, id: `c:r:${group}::-::${name}`, ...extra });
const text = (content, extra = {}) => ({ items: [{ representations: [{ mimeType: "text/html", content: `<b>${content}</b>` }, { mimeType: "text/plain;charset=utf-8", content }] }], ...extra });
const payload = {
  settings: { general: { openAtLogin: true }, commands: [
    command("file-search", "searchFiles", { alias: "ff", favoriteOrder: 1 }),
    command("notes", "createNote", { macosHotkey: { kind: {} } }),
    command("third-party", "createNote", { alias: "tp" }),
    { extensionId: "e:evil", id: "c:r:notes::-::createNote", alias: "evil" },
  ] },
  clipboardHistory: { clipboardEntries: [
    text("Raycast pinned text", { pinned: true, createdAt: "2026-01-01T00:00:00.123Z" }),
    text("Raycast recent text", { pinned: false, createdAt: "2026-11-30T00:00:00.123Z" }),
    { items: [{ representations: [{ mimeType: "image/png", contentType: "url", content: "/Users/example/a.png" }] }], createdAt: "2026-11-30T00:00:00.123Z" },
  ] },
  snippets: { snippets: [{ title: "Reply", text: "Thanks {argument}", keyword: "!re" }, { title: "Empty", text: "" }] },
  quicklinks: { openWithPlatforms: [], quicklinks: [
    { id: "01", name: "Search issues", link: "https://example.com/issues?q={Query}", createdAt: "2026-01-01T00:00:00.000Z" },
    { id: "02", name: "Open editor", link: "editor://open", openWith: "/Applications/Example.app" },
  ] },
  extensions: { preferences: { apiToken: "fixture-token-that-must-not-appear" } },
};
const salt = Buffer.alloc(16, 0x22), iv = Buffer.alloc(16, 0x33);
const cipher = createCipheriv("aes-256-gcm", scryptSync("fixture password", salt, 32, { N: 16384, r: 8, p: 1 }), iv);
const header = gzipSync(JSON.stringify({ appVersion: "0.0.0", encryption: { iv: iv.toString("hex"), salt: salt.toString("hex") }, schemaVersion: 3 }));
const length = Buffer.alloc(4);
length.writeUInt32LE(header.length);
writeFileSync(join(output, "sample.rayconfig"), Buffer.concat([Buffer.from("RAYCFG3\n"), length, header,
  cipher.update(gzipSync(JSON.stringify(payload))), cipher.final(), cipher.getAuthTag()]));
rmSync(work, { recursive: true });
