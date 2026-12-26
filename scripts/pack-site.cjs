// Ship the small static page in one response. Photos and fonts stay cacheable.
const fs = require("node:fs");
const path = require("node:path");
const { createHash } = require("node:crypto");
const assert = require("node:assert/strict");
const root = path.join(__dirname, "..");
const source = path.join(root, "site");
const target = path.join(root, ".wrangler", "framemark-home");
const read = file => fs.readFileSync(path.join(source, file), "utf8").replace(/\r\n?/g, "\n");
const cspHash = text => "'sha256-" + createHash("sha256").update(text, "utf8").digest("base64") + "'";
const scripts = [];
const styles = [];
let page = read("index.html")
  .replace(/<link rel="stylesheet" href="([\w.-]+\.css)">/g, (_, name) => {
    styles.push(read(name));
    return "";
  })
  .replace(/<script src="([\w.-]+\.js)" defer><\/script>/g, (_, name) => {
    scripts.push(read(name));
    return "";
  });
assert.ok(styles.length && scripts.length && !page.includes('rel="stylesheet"') && !page.includes("<script src="));
// A real first frame is part of the document, so it also works on a slow
// connection. The selected full-density <picture> covers it after decoding.
function firstFrame(name) {
  const bytes = fs.readFileSync(path.join(source, "prints", "first", name + ".avif"));
  return 'url("data:image/avif;base64,' + bytes.toString("base64") + '")';
}
const css = styles.join("\n") +
  "\n.negative{background:center/cover no-repeat " + firstFrame("dusk") + "}" +
  "\n@media(max-aspect-ratio:9/10){.negative{background-image:" + firstFrame("tower") + "}}";
const js = scripts.join("\n;\n");
assert.ok(!/<\/style/i.test(css) && !/<\/script/i.test(js));
page = page.replace("</head>", () => "<style>" + css + "</style>\n</head>")
  .replace("</body>", () => "<script>" + js + "</script>\n</body>");
const headers = read("_headers")
  .replace("img-src 'self'", "img-src 'self' data:")
  .replace("style-src 'self'", "style-src 'self' " + cspHash(css))
  .replace("script-src 'self'", "script-src 'self' " + cspHash(js));
assert.ok(headers.includes(cspHash(css)) && headers.includes(cspHash(js)));

function files(dir) {
  const list = [];
  for (const item of fs.readdirSync(dir, { withFileTypes: true })) {
    assert.ok(!item.isSymbolicLink() && !item.name.startsWith("."), "Unexpected website entry " + item.name);
    if (item.isDirectory()) {
      for (const name of files(path.join(dir, item.name))) list.push(path.join(item.name, name));
    } else {
      assert.ok(item.isFile() && (item.name === "_headers" || /\.(?:html|js|css|txt|webp|avif|png|woff2|svg)$/.test(item.name)));
      list.push(item.name);
    }
  }
  return list;
}

fs.mkdirSync(target, { recursive: true });
const names = files(source);
// Only remove obsolete build outputs inside this generated directory.
for (const name of files(target)) {
  if (!names.includes(name)) fs.unlinkSync(path.join(target, name));
}
for (const name of names) {
  const to = path.join(target, name);
  fs.mkdirSync(path.dirname(to), { recursive: true });
  if (name === "index.html") fs.writeFileSync(to, page);
  else if (name === "_headers") fs.writeFileSync(to, headers);
  else fs.copyFileSync(path.join(source, name), to);
}
console.log("Static home page ready", names.length, "files,", Buffer.byteLength(page), "bytes HTML");
