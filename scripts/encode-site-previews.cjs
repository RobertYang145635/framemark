// Run when a cover or sample is replaced. Deployment only needs the committed files.
const fs = require("node:fs");
const path = require("node:path");
const sharp = require("sharp");
const { strict: assert } = require("node:assert");
const prints = path.join(__dirname, "..", "site", "prints");
const out = path.join(prints, "light");
const first = path.join(prints, "first");

async function main() {
  fs.mkdirSync(out, { recursive: true });
  fs.mkdirSync(first, { recursive: true });
  for (const [scene, width, quality] of [["tower", 864, 42], ["dusk", 1280, 38]]) {
    await sharp(path.join(prints, scene + ".webp"))
      .resize({ width, withoutEnlargement: true })
      .avif({ quality, effort: 6, chromaSubsampling: "4:2:0" })
      .toFile(path.join(first, scene + ".avif"));
  }
  for (const name of fs.readdirSync(prints).sort()) {
    if (!/^(tower|dusk|lotus)(-(hi|xl|oppo|xiaomi|film|instant|sign))?\.webp$/.test(name)) continue;
    const input = path.join(prints, name);
    const cover = /^(tower|dusk)(-(hi|xl))?\.webp$/.test(name);
    const quality = name.startsWith("dusk") ? (cover ? 57 : 58) : 61;
    // Use full chroma resolution on lettering, signatures and brand marks.
    const image = sharp(input);
    const original = await image.metadata();
    const bytes = await image.avif({
      quality, effort: 5, chromaSubsampling: cover ? "4:2:0" : "4:4:4"
    }).toBuffer();
    const encoded = await sharp(bytes).metadata();
    assert.equal(encoded.width, original.width);
    assert.equal(encoded.height, original.height);
    assert.ok(!encoded.exif && !encoded.xmp);
    fs.writeFileSync(path.join(out, name.replace(".webp", ".avif")), bytes);
    console.log(name, original.width, original.height, bytes.length);
  }
}
main().catch(error => { console.error(error); process.exitCode = 1; });
