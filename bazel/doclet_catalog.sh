#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0 OR MIT
# Combines doclet module sites into one version catalog (see bazel/doclet.bzl) whose root redirects to latest/HOME.
set -euo pipefail
[[ $# -ge 10 && $(( $# % 2 )) -eq 0 ]] || { echo 'usage: doclet_catalog.sh JAVA NODE DOCLET OUT TITLE VERSION HOME THEME (MODULE DIR)...' >&2; exit 2; }
java=$1 node=$2 doclet=$3 out=$4 title=$5 version=$6 home=$7 theme=$8
shift 8
root=$PWD
work=$(mktemp -d "${TMPDIR:-/tmp}/trufflecel-catalog.XXXXXX")
trap 'rm -rf "$work"' EXIT

# The catalog refuses symbolic links, which sandboxed inputs are: copy each module's files.
args=()
while [[ $# -gt 0 ]]; do
  mkdir -p "$work/modules/$1"
  cp -RL "$root/$2/." "$work/modules/$1/"
  args+=("$1")
  shift 2
done
"$root/$node" - "$work/catalog.json" "$title" "$version" "${args[@]}" <<'JS'
const fs = require("node:fs");
const [output, title, version, ...ids] = process.argv.slice(2);
const modules = Object.fromEntries(ids.map((id) => [id, "modules/" + id]));
fs.writeFileSync(output, JSON.stringify({ title, latest: version, versions: [{ id: version, modules }] }));
JS

TMPDIR=$work APIDOCS_JS_RUNTIME=$root/$node "$root/$java" -Djava.io.tmpdir="$work" \
  -cp "$root/$doclet" dev.elide.apidocs.render.Catalog build "$work/catalog.json" "$work/site"

# The catalog's own root lists versions; keep it as versions.html and send the site root to the latest reference.
mv "$work/site/index.html" "$work/site/versions.html"
"$root/$node" - "$work/site" "$root/$theme" "$title" "$home" "${args[@]}" <<'JS'
const fs = require("node:fs");
const path = require("node:path");
const [site, themeFile, title, home, ...ids] = process.argv.slice(2);
const { baseUrl } = JSON.parse(fs.readFileSync(themeFile, "utf8"));
if (!/^https:\/\/.+\/$/.test(baseUrl ?? "")) throw new Error("The theme needs an https baseUrl ending in /");
const escape = (value) => String(value).replace(/[&<>"']/g, (c) => `&#${c.charCodeAt(0)};`);
const target = "latest/" + home;
if (!fs.existsSync(path.join(site, target.endsWith("/") ? target + "index.html" : target))) throw new Error("Missing " + target);
fs.writeFileSync(path.join(site, "index.html"), `<!doctype html>
<html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>${escape(title)}</title><link rel="canonical" href="${escape(new URL(target, baseUrl).href)}">
<meta http-equiv="refresh" content="0; url=${escape(target)}"></head>
<body><p><a href="${escape(target)}">${escape(title)}: latest release</a> · <a href="versions.html">All versions</a></p></body></html>
`);
for (const dir of fs.readdirSync(site, { withFileTypes: true })) {
  const page = path.join(site, dir.name, "index.html");
  if (!dir.isDirectory() || !fs.existsSync(page)) continue;
  const html = fs.readFileSync(page, "utf8");
  const link = '<a href="../index.html">All versions</a>';
  if (!html.includes(link)) throw new Error("Unexpected version index: " + page);
  fs.writeFileSync(page, html.replace(link, '<a href="../versions.html">All versions</a>'));
}
const sitemaps = [];
for (const id of ids) {
  const file = "latest/api/" + id + "/sitemap.xml";
  if (!fs.existsSync(path.join(site, file))) throw new Error("Missing " + file);
  sitemaps.push(`  <sitemap><loc>${escape(new URL(file, baseUrl).href)}</loc></sitemap>`);
}
fs.writeFileSync(path.join(site, "sitemap.xml"), `<?xml version="1.0" encoding="UTF-8"?>
<sitemapindex xmlns="http://www.sitemaps.org/schemas/sitemap/0.9">
${sitemaps.join("\n")}
</sitemapindex>
`);
JS
cp -R "$work/site/." "$root/$out/"
