import assert from "node:assert/strict";
import { readFile, readdir } from "node:fs/promises";
import { dirname, relative, resolve, sep } from "node:path";
import { fileURLToPath } from "node:url";
import { test } from "node:test";
import ts from "typescript";

async function sourceFiles(directory) {
  const entries = await readdir(directory, { withFileTypes: true });
  const paths = await Promise.all(entries.map(async (entry) => {
    const path = resolve(directory, entry.name);
    if (entry.isDirectory()) return sourceFiles(path);
    return /\.(ts|vue)$/.test(entry.name) ? [path] : [];
  }));
  return paths.flat();
}

function valueImport(statement) {
  if (ts.isImportDeclaration(statement)) {
    const clause = statement.importClause;
    if (!clause) return true;
    if (clause.isTypeOnly) return false;
    if (clause.name || !clause.namedBindings || ts.isNamespaceImport(clause.namedBindings)) return true;
    const members = clause.namedBindings.elements;
    return !members.length || members.some((member) => !member.isTypeOnly);
  }
  if (!ts.isExportDeclaration(statement) || statement.isTypeOnly) return false;
  const clause = statement.exportClause;
  return !clause || !ts.isNamedExports(clause) || clause.elements.some((member) => !member.isTypeOnly);
}

function firstCycle(dependencies) {
  const active = [];
  const checked = new Set();
  function visit(feature) {
    const index = active.indexOf(feature);
    if (index !== -1) return [...active.slice(index), feature];
    if (checked.has(feature)) return null;
    active.push(feature);
    for (const dependency of dependencies.get(feature) ?? []) {
      const cycle = visit(dependency);
      if (cycle) return cycle;
    }
    active.pop();
    checked.add(feature);
    return null;
  }
  for (const feature of dependencies.keys()) {
    const cycle = visit(feature);
    if (cycle) return cycle.join(" → ");
  }
  return null;
}

test("feature directories have no cyclic static value imports", async () => {
  const root = fileURLToPath(new URL("../src/features/", import.meta.url));
  const dependencies = new Map();
  for (const path of await sourceFiles(root)) {
    const feature = relative(root, path).split(sep)[0];
    let text = await readFile(path, "utf8");
    if (path.endsWith(".vue")) {
      text = Array.from(text.matchAll(/<script\b[^>]*>([\s\S]*?)<\/script>/g), (match) => match[1]).join("\n");
    }
    const source = ts.createSourceFile(path, text, ts.ScriptTarget.Latest, false, ts.ScriptKind.TS);
    for (const statement of source.statements) {
      const specifier = statement.moduleSpecifier?.text;
      if (!specifier?.startsWith(".") || !valueImport(statement)) continue;
      const target = relative(root, resolve(dirname(path), specifier)).split(sep)[0];
      if (!target || target === ".." || target === feature) continue;
      if (!dependencies.has(feature)) dependencies.set(feature, new Set());
      dependencies.get(feature).add(target);
    }
  }
  assert.equal(firstCycle(dependencies), null);
});
