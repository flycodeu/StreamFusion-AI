import { sourceStub } from "./sourceStubs.mjs";
import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import { test } from "node:test";
import * as vue from "vue";
import ts from "typescript";
class ApiError extends Error {
  constructor(message, code, status) { super(message); this.code = code; this.status = status; }
}
const compile = (s) =>
  ts.transpileModule(s, {
    compilerOptions: {
      target: ts.ScriptTarget.ES2022,
      module: ts.ModuleKind.CommonJS,
    },
  }).outputText;
function load(s, imports = {}, props = {}, emit = () => {}) {
  const module = { exports: {} };
  new Function(
    "require",
    "module",
    "exports",
    "defineProps",
    "defineEmits",
    "setTimeout",
    "clearTimeout",
    "document",
    compile(s),
  )(
    (n) => sourceStub(imports, n),
    module,
    module.exports,
    () => props,
    () => emit,
    () => 1,
    () => {},
    { hidden: true },
  );
  return module.exports;
}
const model = load(
  await readFile(new URL("../src/features/node-environments/nodeEnvironment.ts", import.meta.url), "utf8"),
);
const pagination = load(await readFile(new URL("../src/shared/pagination/pagination.ts", import.meta.url), "utf8"), { vue });
test("Node preview follows the frozen recipe order and selected operation", async () => {
  const component = await readFile(new URL("../src/features/node-environments/NodeVersionDialog.vue", import.meta.url), "utf8");
  const script = component.split('<script setup lang="ts">')[1].split("</script>")[0];
  const installation = load(await readFile(new URL("../src/features/service-installation/serviceInstallation.ts", import.meta.url), "utf8"));
  const steps = [
    { id: "download", phase: "INSTALL" }, { id: "verify", phase: "VERIFY" },
    { id: "configure", phase: "INSTALL" }, { id: "remove", phase: "UNINSTALL" },
    { id: "data", phase: "DELETE_DATA" },
    { id: "offline", phase: "INSTALL", sourceModes: ["ARCHIVE"] },
  ];
  const props = vue.reactive({ draft: { action: "INITIALIZE", source: "OFFICIAL", deleteData: false },
    plan: { change: { definition: { commands: { steps } }, source: { type: "OFFICIAL" } } },
  });
  const form = load(script + "\nexport { plannedSteps };", {
    vue, "element-plus": {}, "./nodeEnvironment": model, "./serviceInstallation": installation,
  }, props);
  assert.deepEqual(form.plannedSteps.value.map(step => step.id), ["download", "verify", "configure"]);
  props.draft.action = "REMOVE_ENVIRONMENT";
  assert.deepEqual(form.plannedSteps.value.map(step => step.id), ["remove"]);
  props.draft.deleteData = true;
  assert.deepEqual(form.plannedSteps.value.map(step => step.id), ["remove", "data"]);
});
const preparationUpdate = load(await readFile(new URL("../src/features/hosts/preparationUpdate.ts", import.meta.url), "utf8"));
const source = (
  await readFile(
    new URL("../src/features/node-environments/NodeEnvironmentPanel.vue", import.meta.url),
    "utf8",
  )
)
  .split('<script setup lang="ts">')[1]
  .split("</script>")[0];
const recipe = {
  key: "node",
  name: "Node.js",
  version: "v24.11.0",
  revision: "node24",
  runtimeModes: ["NATIVE"],
  sourceModes: ["OFFICIAL", "ARCHIVE"],
};
const base = {
  id: "env",
  hostId: "host",
  name: "Node test",
  account: "ubuntu",
  rootPath: "/home/ubuntu/node/env",
  version: "4",
  managementMode: "MANAGED",
  observation: { versions: [] },
  versions: [],
};
async function flush() {
  for (let i = 0; i < 10; i++) {
    await Promise.resolve();
    await vue.nextTick();
  }
}
function harness(options = {}) {
  const calls = [], events = [], deactivated = [],
    stops = [],
    props = vue.reactive({
      host: { id: "host", version: "2", sshUser: "ubuntu", kind: options.hostKind },
    });
  const env = structuredClone({ ...base, ...options.env });
  const request = async (path, method = "GET", data) => {
    calls.push({
      path,
      method,
      data: data === undefined ? undefined : JSON.parse(JSON.stringify(data)),
    });
    if (options.request) {
      const out = options.request(path, method, data);
      if (out !== undefined) return out;
    }
    if (path.endsWith("/node-environments")) return [env];
    if (path === "/node-environments/env") return env;
    if (path.includes("/jobs?")) return { items: [], total: 0 };
    if (path === "/node-environment-recipes")
      return {
        node: [recipe],
        tools: [{ ...recipe, key: "nvm", version: "0.40.8" }],
      };
    if (path === "/installation-materials") return [];
    if (path.endsWith("-plans"))
      return { id: "plan", expiresAt: "2099-01-01T00:00:00Z" };
    if (path.endsWith("/submit")) throw new Error("response lost");
    throw new Error(path);
  };
  const scope = vue.effectScope();
  const flow = scope.run(
    () =>
      load(
        source +
          "\nexport const flow={draft,plan,environment,error,attempted,openAction,closeAction,actionOpen,selectRegistry,preflight,submit,source,matchingMaterials,job,initialIntent,continuationRetry,continueInitialInstallation,automaticUpdate,preparationOpen,updatedPreparation,loadHistory,historyPage,historyPageSize,historyTotal,jobs,logs,logsJobId};",
        {
          vue: { ...vue, onDeactivated: (fn) => deactivated.push(fn), onUnmounted: (fn) => stops.push(fn) },
          "./api": { request, ApiError },
          "./nodeEnvironment": model,
          "./preparationUpdate": preparationUpdate,
          "./pagination": pagination,
          "./hosts": {},
        },
        props,
        (...args) => events.push(args),
      ).flow,
  );
  return {
    flow,
    calls,
    events,
    deactivate() { deactivated.forEach(fn => fn()); },
    props,
    dispose() {
      stops.forEach((fn) => fn());
      scope.stop();
    },
  };
}
test("Node online preflight sends no material operations and freezes environment version", async () => {
  const h = harness();
  await flush();
  h.flow.openAction("INSTALL_NODE");
  await h.flow.preflight();
  const call = h.calls.at(-1);
  assert.deepEqual(call.data.source, { type: "OFFICIAL" });
  assert.deepEqual(call.data.node, {
    environmentId: "env",
    environmentVersion: "4",
    makeDefault: true, connectTerminal: true,
  });
  assert.equal(
    h.calls.some((c) => c.method === "POST" && c.path.includes("materials")),
    false,
  );
  h.dispose();
});
test("Node offline empty materials blocks preflight without downloading", async () => {
  const h = harness();
  await flush();
  h.flow.openAction("INSTALL_NODE");
  h.flow.draft.value.source = "ARCHIVE";
  await h.flow.preflight();
  assert.match(h.flow.error.value.message, /离线材料/);
  assert.equal(
    h.calls.some((c) => c.path.endsWith("-plans")),
    false,
  );
  h.dispose();
});
test("lost Node software submission retries original body and idempotency key", async () => {
  const h = harness();
  await flush();
  h.flow.openAction("INSTALL_NODE");
  await h.flow.preflight();
  await h.flow.submit();
  h.flow.environment.value.version = "99";
  await h.flow.submit();
  const posts = h.calls.filter((c) => c.path.endsWith("/submit"));
  assert.equal(posts.length, 2);
  assert.deepEqual(posts[0], posts[1]);
  assert.deepEqual(Object.keys(posts[0].data), ["idempotencyKey"]);
  assert.equal(h.flow.attempted.value, true);
  h.dispose();
});
test("confirmed Node plan conflicts release the pending state and preserve the draft", async () => {
  for (const code of ["NODE_REGISTRY_CHANGED", "NODE_PLAN_STALE", "HOST_CHANGED", "NODE_ENVIRONMENT_DRIFT"]) {
    const h = harness({request: path => {
      if (path.endsWith("/submit")) throw new ApiError("请重新预检", code, 409);
    }});
    await flush();
    h.flow.selectRegistry({id: "mirror", version: "1"});
    const draft = JSON.parse(JSON.stringify(h.flow.draft.value));
    await h.flow.preflight(); await h.flow.submit();
    assert.equal(h.flow.attempted.value, false);
    assert.equal(h.flow.plan.value, undefined);
    assert.deepEqual(h.flow.draft.value, draft);
    assert.equal(h.flow.error.value.code, code);
    await h.flow.preflight();
    assert.equal(h.flow.plan.value.id, "plan");
    assert.equal(h.calls.filter(c => c.path.endsWith("/submit")).length, 1);
    await h.flow.submit();
    const posts = h.calls.filter(c => c.path.endsWith("/submit"));
    assert.notEqual(posts[0].data.idempotencyKey, posts[1].data.idempotencyKey);
    h.dispose();
  }
});
test("uncertain registry submissions retain their exact original request", async () => {
  for (const failure of [new Error("response lost"), new ApiError("server failure", "NODE_REGISTRY_CHANGED", 500), new ApiError("unknown conflict", "NODE_RESULT_UNCONFIRMED", 409)]) {
    const h = harness({request: path => {
      if (path.endsWith("/submit")) throw failure;
    }});
    await flush();h.flow.selectRegistry({id: "mirror", version: "1"});
    await h.flow.preflight();await h.flow.submit();await h.flow.submit();
    const posts = h.calls.filter(c => c.path.endsWith("/submit"));
    assert.equal(posts.length, 2);
    assert.deepEqual(posts[0], posts[1]);
    assert.equal(h.flow.attempted.value, true);
    h.dispose();
  }
});
test("Node software installation conflicts do not reuse environment-plan rejection rules", async () => {
  const h = harness({request: path => {
    if (path.endsWith("/submit")) throw new ApiError("conflict", "HOST_CHANGED", 409);
  }});
  await flush();h.flow.openAction("INSTALL_NODE");await h.flow.preflight();await h.flow.submit();await h.flow.submit();
  const posts = h.calls.filter(c => c.path.endsWith("/submit"));
  assert.deepEqual(posts[0], posts[1]);assert.equal(h.flow.attempted.value, true);
  h.dispose();
});
test("default change requires explicit submit and never installs Node implicitly", async () => {
  const h = harness();
  await flush();
  h.flow.openAction("SET_DEFAULT", "v24.11.0");
  await h.flow.preflight();
  assert.equal(h.calls.at(-1).data.action, "SET_DEFAULT");
  assert.equal(
    h.calls.some((c) => c.path.endsWith("/submit")),
    false,
  );
  h.dispose();
});
test("external Node registration is read only for mutation flows", async () => {
  const h = harness({ env: { managementMode: "OBSERVE" } });
  await flush();
  h.flow.openAction("UPDATE_NVM");
  await h.flow.preflight();
  assert.match(h.flow.error.value.message, /仅支持检测/);
  assert.equal(
    h.calls.some((c) => c.method === "POST"),
    false,
  );
  h.dispose();
});
test("uninstall default Node blocks until explicit clear-default and only exact version record", async () => {
  const row = {
    id: "node-row",
    installationStatus: "READY",
    name: "Node.js v24.11.0",
    softwareVersion: "v24.11.0",
    version: "8",
    installationPaths: {
      root: "/env/nvm/versions/node/v24.11.0",
      data: "/env/cache/v24.11.0",
      logs: "/env/backups/v24.11.0",
    },
  };
  const h = harness({
    env: {
      observedDefaultVersion: "v24.11.0",
      observation: { versions: [{ version: "v24.11.0" }] },
      versions: [row],
    },
    request: (p) =>
      p.endsWith("/actions") ? Promise.reject(new Error("lost")) : undefined,
  });
  await flush();
  h.flow.openAction("UNINSTALL_NODE", "v24.11.0");
  h.flow.draft.value.confirmationName = row.name;
  await h.flow.submit();
  assert.equal(
    h.calls.some((c) => c.path.endsWith("/actions")),
    false,
  );
  h.flow.draft.value.clearNodeDefault = true;
  await h.flow.submit();
  const call = h.calls.at(-1);
  assert.equal(call.path, "/software-instances/node-row/actions");
  assert.equal(call.data.clearNodeDefault, true);
  assert.equal(call.data.deleteData, false);
  assert.equal(call.data.confirmationName, row.name);
  h.dispose();
});
test("late host response cannot overwrite a new host environment", async () => {
  let release;
  const wait = new Promise((r) => (release = r));
  const h = harness({
    request: (p) => (p === "/hosts/host/node-environments" ? wait : undefined),
  });
  await flush();
  h.props.host = { id: "second", version: "1" };
  await flush();
  release([{ ...base, id: "old-host-env" }]);
  await flush();
  assert.notEqual(h.flow.environment.value?.id, "old-host-env");
  h.dispose();
});
test("material matching excludes stale revisions and Docker archives", () => {
  const values = [
    {
      id: "ready",
      available: true,
      recipeKey: "node",
      recipeVersion: recipe.version,
      recipeRevision: recipe.revision,
      runtimeMode: "NATIVE",
    },
    {
      id: "old",
      available: true,
      recipeKey: "node",
      recipeVersion: recipe.version,
      recipeRevision: "old",
      runtimeMode: "NATIVE",
    },
  ];
  assert.deepEqual(
    model.nodeMaterials(values, recipe).map((x) => x.id),
    ["ready"],
  );
  assert.equal(model.nodeJobPending({ status: "UNKNOWN" }), true);
});

test("initial sequence accepts only the confirmed exact identity and Node plan", () => {
  const context = {
    account: "ubuntu",
    accountUid: "1000",
    rootPath: "/env",
    nvmVersion: "0.40.8",
    nvmHash: "nvmhash",
  };
  const intent = {
    hostId: "host",
    hostVersion: "2",
    environmentId: "env",
    context,
    definition: recipe,
    source: { type: "OFFICIAL" },
    makeDefault: true, connectTerminal: true,
    expiresAt: "2099-01-01T00:00:00Z",
  };
  const env = {
    ...base,
    ...context,
    observation: { nvmHash: "nvmhash", versions: [] },
    observedDefaultVersion: "",
  };
  const plan = {
    definition: recipe,
    source: { type: "OFFICIAL" },
    config: {
      name: "Node.js " + recipe.version,
      runtimeMode: "NATIVE",
      memoryMiB: 512,
    },
    node: {
      ...context,
      environmentId: "env",
      environmentVersion: env.version,
      makeDefault: true, connectTerminal: true,
    },
    paths: { root: "/env/nvm/versions/node/" + recipe.version },
    checks: [{ status: "PASSED" }],
    expiresAt: "2099-01-01T00:00:00Z",
  };
  const host = { id: "host", version: "2" };
  assert.equal(model.nodeInitialPlanMatches(intent, plan, env, host), true);
  for (const changed of [
    { ...plan, definition: { ...recipe, revision: "changed" } },
    { ...plan, node: { ...plan.node, makeDefault: false } },
    { ...plan, paths: { root: "/other" } },
    { ...plan, source: { type: "ARCHIVE" } },
    { ...plan, checks: [{ status: "WARNING" }] },
  ])
    assert.equal(
      model.nodeInitialPlanMatches(intent, changed, env, host),
      false,
    );
  assert.equal(
    model.nodeInitialPlanMatches(
      intent,
      plan,
      { ...env, accountUid: "2000" },
      host,
    ),
    false,
  );
  assert.equal(
    model.nodeInitialPlanMatches(intent, plan, env, { ...host, version: "3" }),
    false,
  );
  assert.equal(
    model.nodeInitialPlanMatches(
      { ...intent, expiresAt: "2000-01-01" },
      plan,
      env,
      host,
    ),
    false,
  );
});

test("first-install continuation stops on drift and preserves a lost second submission for same-key retry", async () => {
  const context = {
    account: "ubuntu",
    accountUid: "1000",
    rootPath: "/env",
    nvmVersion: "0.40.8",
    nvmHash: "hash",
  };
  const env = {
    ...base,
    ...context,
    observedDefaultVersion: "",
    observation: { versions: [], nvmHash: "hash" },
  };
  const intent = {
    hostId: "host",
    hostVersion: "2",
    environmentId: "env",
    context,
    definition: recipe,
    source: { type: "OFFICIAL" },
    makeDefault: true, connectTerminal: true,
    expiresAt: "2099-01-01",
    initializationJobId: "init-job",
    submitKey: "stable-second-key",
  };
  const makePlan = () => ({
    id: "second",
    expiresAt: "2099-01-01",
    definition: recipe,
    source: { type: "OFFICIAL" },
    config: {
      name: "Node.js " + recipe.version,
      runtimeMode: "NATIVE",
      memoryMiB: 512,
    },
    node: {
      ...context,
      environmentId: "env",
      environmentVersion: "4",
      makeDefault: true, connectTerminal: true,
    },
    paths: { root: "/env/nvm/versions/node/" + recipe.version },
    checks: [{ status: "PASSED" }],
  });
  for (const drift of [true, false]) {
    const h = harness({
      env,
      request: (p) =>
        p.endsWith("/software-install-plans")
          ? Promise.resolve({
              ...makePlan(),
              ...(drift
                ? { definition: { ...recipe, revision: "changed" } }
                : {}),
            })
          : undefined,
    });
    await flush();
    h.flow.job.value = { id: "init-job", status: "SUCCEEDED" };
    h.flow.initialIntent.value = structuredClone(intent);
    await h.flow.continueInitialInstallation();
    const submitted = h.calls.filter((c) => c.path.endsWith("/submit"));
    assert.equal(submitted.length, drift ? 0 : 1);
    assert.equal(h.flow.initialIntent.value, undefined);
    if (!drift)
      assert.deepEqual(
        JSON.parse(JSON.stringify(h.flow.continuationRetry.value)),
        {
          path: "/software-install-plans/second/submit",
          key: "stable-second-key",
        },
      );
    else assert.match(h.flow.error.value.message, /不一致/);
    h.dispose();
  }
});

test("version selection ignores uninstalled history when the same version is installed again", () => {
  const old = {
    softwareVersion: "v24.11.0",
    installationStatus: "UNINSTALLED",
    id: "old",
  };
  const active = { ...old, installationStatus: "READY", id: "active" };
  assert.equal(
    model.nodeVersionRow({ ...base, versions: [old, active] }, "v24.11.0").id,
    "active",
  );
});

test("offline Node preflight reuses selected archive and performs no material network mutation", async () => {
  const material = {
    id: "node-archive",
    available: true,
    recipeKey: "node",
    recipeVersion: recipe.version,
    recipeRevision: recipe.revision,
    runtimeMode: "NATIVE",
  };
  const h = harness({
    request: (p) =>
      p === "/installation-materials" ? Promise.resolve([material]) : undefined,
  });
  await flush();
  h.flow.openAction("INSTALL_NODE");
  await flush();
  h.flow.draft.value.source = "ARCHIVE";
  await h.flow.preflight();
  assert.deepEqual(h.calls.at(-1).data.source, {
    type: "ARCHIVE",
    materialId: "node-archive",
  });
  assert.equal(
    h.calls.some((c) => c.method === "POST" && c.path.includes("materials")),
    false,
  );
  h.dispose();
});

test("cancelled first initialization stops the continuation without submitting Node", async () => {
  const h = harness();
  await flush();
  h.flow.job.value = { id: "cancelled-init", status: "CANCELLED" };
  h.flow.initialIntent.value = { initializationJobId: "cancelled-init" };
  await h.flow.continueInitialInstallation();
  assert.equal(h.flow.initialIntent.value, undefined);
  assert.equal(
    h.calls.some((c) => c.method === "POST"),
    false,
  );
  h.dispose();
});

test("Node preflight resumes after component update without submitting its operation", async () => {
  let updated=false;
  const h=harness({hostKind:"SSH",request:(path)=>{
    if(path.endsWith('-plans')&&!updated) throw new ApiError('更新组件','NODE_CAPABILITY_REQUIRED');
    if(path.includes("?checkUpdate=1")) return {hostId:"host",expectedHostVersion:"2",update:updated?{status:"CURRENT"}:{status:"AVAILABLE",currentSHA256:"a".repeat(64),packageSHA256:"b".repeat(64)}};
    if(path==="/hosts")return [{id:"host",version:"2",kind:"SSH",capabilities:{mutation:{status:"AVAILABLE"}}}];
  }});
  await flush();h.flow.openAction("INSTALL_NODE");await h.flow.preflight();
  assert.equal(h.flow.preparationOpen.value,true);
  assert.equal(h.flow.plan.value,undefined);
  const version=h.flow.draft.value.nodeVersion;
  updated=true;await h.flow.updatedPreparation();
  assert.equal(h.flow.draft.value.nodeVersion,version);
  assert.equal(h.flow.plan.value.id,"plan");
  assert.equal(h.calls.some(c=>c.path.endsWith("/submit")),false);
  h.dispose();
});

test("supported registry capability skips package hash checks and component updates", async () => {
  const h=harness({hostKind:"SSH"});await flush();
  h.flow.selectRegistry({id:'mirror',version:'1'});await h.flow.preflight();
  assert.equal(h.flow.plan.value.id,'plan');
  assert.equal(h.calls.some(c=>c.path.includes('/preparation')),false);
  h.dispose();
});

test("registry business and identity failures never trigger component update", async () => {
  for (const code of ['NODE_REGISTRY_CHANGED','EXECUTOR_IDENTITY_MISMATCH','SSH_CONNECT_FAILED']) {
    const h=harness({hostKind:'SSH',request:(path)=>{
      if(path.endsWith('-plans')) throw new ApiError('预检失败',code);
    }});await flush();h.flow.selectRegistry({id:'mirror',version:'1'});await h.flow.preflight();
    assert.equal(h.calls.some(c=>c.path.includes('/preparation')),false);
    assert.equal(h.flow.preparationOpen.value,false);h.dispose();
  }
});

test("terminal connection preflight preserves no-default choice and never submits automatically", async () => {
  const h=harness(); await flush();
  h.flow.openAction("CONNECT_TERMINAL"); await h.flow.preflight();
  const call=h.calls.at(-1);
  assert.equal(call.data.action,"CONNECT_TERMINAL");
  assert.equal(call.data.environmentId,"env");
  assert.equal(call.data.source,undefined);
  assert.equal(call.data.nodeVersion,undefined);
  assert.equal(call.data.packageVersion,undefined);
  assert.equal(h.calls.some(c=>c.path.endsWith("/submit")),false);
  h.flow.openAction("INSTALL_NODE"); h.flow.draft.value.makeDefault=false; await h.flow.preflight();
  assert.equal(h.calls.at(-1).data.node.makeDefault,false);
  assert.equal(h.calls.at(-1).data.node.connectTerminal,true);
  h.dispose();
});

test("npm registries accept intranet HTTP paths but never credentials or URL parameters", () => {
  for (const url of ["https://registry.npmjs.org/", "http://192.0.2.5:4873/repository/npm/", "https://npm.internal/path"]) assert.equal(model.nodeRegistryURLValid(url), true, url);
  for (const url of ["", "https:registry.example", "ftp://registry.example/", "https://user:secret@example/", "https://@example/", "https://example/?token=x", "https://example/#x", "https://example/?", " https://example/", "https://example/with space", "http://npm.internal:0/", "http://npm.internal:65536/", "https://example/${TOKEN}", "https://example/%24%7BTOKEN%7D"]) assert.equal(model.nodeRegistryURLValid(url), false, url);
});
test("npm registry switch freezes list identity and never adds a source or version selection", async () => {
 const h=harness(); await flush();
 h.flow.selectRegistry({id:"mirror",version:"3",name:"内网",url:"http://npm.internal/repo/",builtIn:false});
 await h.flow.preflight(); const data=h.calls.at(-1).data;
 assert.equal(data.action,"SET_NPM_REGISTRY"); assert.equal(data.registryId,"mirror"); assert.equal(data.expectedRegistryVersion,"3");
 assert.equal(data.nodeVersion,undefined); assert.equal(data.source,undefined);
 assert.equal(h.calls.some(c=>c.path.endsWith("/submit")),false); h.dispose();
});
test("Node drawer closes pending work without discarding its request and confirms only unsaved edits", async () => {
 const text=await readFile(new URL("../src/features/node-environments/NodeVersionDialog.vue",import.meta.url),"utf8");
 const script=text.split('<script setup lang="ts">')[1].split("</script>")[0];
 const props={draft:{action:"INSTALL_NODE",nodeVersion:"v22",makeDefault:true},busy:false,attempted:false};
 let confirmations=0, accepted=false, closed=0;
 const flow=load(script+"\nexport const flow={confirmClose};",{vue,"element-plus":{ElMessageBox:{confirm:async()=>{confirmations++;if(!accepted)throw new Error("cancel");}}},"./nodeEnvironment":model},props).flow;
 await flow.confirmClose(()=>closed++); assert.equal(closed,1); assert.equal(confirmations,0);
 props.draft.makeDefault=false; await flow.confirmClose(()=>closed++); assert.equal(closed,1); assert.equal(confirmations,1);
 accepted=true; await flow.confirmClose(()=>closed++); assert.equal(closed,2);
 props.attempted=true; await flow.confirmClose(()=>closed++); assert.equal(closed,3);
 props.attempted=false;props.busy=true;await flow.confirmClose(()=>closed++);assert.equal(closed,4);
});

test("Node history pages beyond 100 entries and clamps refresh without clearing selected output",async()=>{
 let entries=Array.from({length:125},(_,index)=>({id:`history-${index}`})),failed=false;
 const h=harness({request(path){if(!path.includes('/jobs?'))return;if(failed)throw new Error('network');const query=new URL(path,'http://test').searchParams;const size=Number(query.get('pageSize')),page=Number(query.get('page'));return {items:entries.slice((page-1)*size,page*size),total:entries.length};}});
 await flush();assert.equal(h.flow.jobs.value.length,10);assert.equal(h.flow.historyTotal.value,125);
 h.flow.logs.value='保留已读取的输出';h.flow.logsJobId.value='history-0';
 await h.flow.loadHistory(13);assert.equal(h.flow.jobs.value.length,5);
 failed=true;await assert.rejects(h.flow.loadHistory(1,20),/network/);assert.equal(h.flow.historyPage.value,13);assert.equal(h.flow.historyPageSize.value,10);failed=false;
 entries=entries.slice(0,11);await h.flow.loadHistory();
 assert.equal(h.flow.historyPage.value,2);assert.equal(h.flow.jobs.value.length,1);
 assert.equal(h.flow.logs.value,'保留已读取的输出');assert.equal(h.flow.logsJobId.value,'history-0');h.dispose();
});

test("closing a Node submit preserves same-key reconciliation after a lost receipt",async()=>{
 let finish,attempts=0;
 const h=harness({request(path){if(path.endsWith('/submit'))return ++attempts===1?new Promise((resolve,reject)=>{finish=reject;}):{jobId:'confirmed'};}});
 await flush();h.flow.openAction('INSTALL_NODE');await h.flow.preflight();
 const draft=h.flow.draft.value, pending=h.flow.submit();await flush();
 h.deactivate();assert.equal(h.flow.actionOpen.value,false);assert.equal(h.flow.draft.value,draft);
 finish(new Error('response lost'));await pending;
 assert.equal(h.flow.draft.value,draft);h.flow.actionOpen.value=true;await h.flow.submit();
 const requests=h.calls.filter(call=>call.path.endsWith('/submit'));
 assert.equal(requests.length,2);assert.deepEqual(requests[0].data,requests[1].data);
 assert.equal(h.flow.draft.value,undefined);h.dispose();
});

test("Node continuation host lock updates and releases after the final retry clears",async()=>{
 const h=harness();await flush();
 const state=()=>h.events.filter(event=>event[0]==='closeState').at(-1)[1];
 const intent={initializationJobId:'pending'};h.flow.initialIntent.value=intent;await flush();h.deactivate();assert.equal(h.flow.initialIntent.value.initializationJobId,intent.initializationJobId);assert.equal(state().hostChangeBlocked,true);assert.equal(state().blocked,false);
 h.flow.continuationRetry.value={path:'/plans/pending/submit',key:'same-key'};h.flow.initialIntent.value=undefined;await flush();assert.equal(state().hostChangeBlocked,true);
 h.flow.continuationRetry.value=undefined;await flush();assert.equal(state().hostChangeBlocked,false);h.dispose();
});
