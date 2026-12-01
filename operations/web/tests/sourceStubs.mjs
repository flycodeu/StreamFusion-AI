import { basename } from "node:path/posix";

export function sourceModuleName(specifier) {
  return specifier.startsWith(".") ? `./${basename(specifier)}` : specifier;
}

// Tests that execute a component's script supply stubs for its application dependencies.
export function sourceStub(imports, specifier) {
  if (Object.hasOwn(imports, specifier)) return imports[specifier];
  if (!specifier.startsWith(".")) return undefined;
  const targets = Object.keys(imports).filter(
    (name) => name.startsWith(".") && basename(name) === basename(specifier),
  );
  if (targets.length > 1) throw Error(`Ambiguous source stub for ${specifier}`);
  return imports[targets[0]];
}
