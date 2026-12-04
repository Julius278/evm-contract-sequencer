#!/usr/bin/env node
// Validates workflow XML files for the ContractSequencer and prints a summary.
//   npx sequencer-validate-workflow path/to/workflow.xml [more.xml ...]
//   --abi path/to/Contract.abi.json   additionally checks that every evmstate:call and transact
//                                    exists in the contract ABI (Hardhat artifact or plain ABI array)
//   --target-abi path/to/Other.abi.json   ABI of the contract that steps with evmstate:target are sent to
//                                    (reads with on="target" and their transact); without it they are skipped
//   --target-abi "paymentContract()(address)=path/to/Payment.abi.json"   the same for the steps with this
//                                    evmstate:target only (repeatable, for workflows with several target contracts)
const fs = require("fs");
const { loadWorkflow, parseCall } = require("../js/workflow");

const args = process.argv.slice(2);
const abiIndex = args.indexOf("--abi");
const abiFile = abiIndex >= 0 ? args.splice(abiIndex, 2)[1] : null;
// --target-abi: one ABI for all step targets and/or one per evmstate:target ("view()(address)=file")
let defaultTargetAbiFile = null;
const targetAbiFiles = new Map();
for (let i = args.indexOf("--target-abi"); i >= 0; i = args.indexOf("--target-abi")) {
  const value = args.splice(i, 2)[1] || "";
  const m = /^(\w+\(\)\(address\))=(.+)$/.exec(value);
  if (m) targetAbiFiles.set(m[1], m[2]);
  else defaultTargetAbiFile = value;
}
if (args.length === 0 || args.some((a) => a.startsWith("--")) || abiFile === undefined || defaultTargetAbiFile === "") {
  console.error("usage: sequencer-validate-workflow <workflow.xml>... [--abi <abi.json>] [--target-abi [<target view>=]<abi.json>]...");
  process.exit(2);
}

const abiCache = new Map();
function abiSignatures(file) {
  if (!abiCache.has(file)) abiCache.set(file, readAbiSignatures(file));
  return abiCache.get(file);
}

function readAbiSignatures(file) {
  const json = JSON.parse(fs.readFileSync(file, "utf8"));
  const abi = Array.isArray(json) ? json : json.abi;
  const signatures = new Map();
  for (const item of abi.filter((i) => i.type === "function")) {
    const type = (p) => (p.type.startsWith("tuple") ? `(${p.components.map(type).join(",")})${p.type.slice(5)}` : p.type);
    signatures.set(`${item.name}(${item.inputs.map(type).join(",")})`, {
      outputs: item.outputs.map(type), mutability: item.stateMutability
    });
  }
  return signatures;
}

/** arg="view()(type)" attributes of a workflow file (the parsed workflow keeps only their selectors). */
function loadArgReads(file) {
  return [...fs.readFileSync(file, "utf8").replace(/<!--[\s\S]*?-->/g, "").matchAll(/\barg="([^"$][^"]*\([^"]*)"/g)].map((m) => m[1]);
}

let failed = false;
for (const file of args) {
  try {
    const wf = loadWorkflow(file);
    const problems = [];
    const checkRead = (signatures, call, where) => {
      const m = /^(\w+\([^()]*\))\(([^()]*)\)$/.exec(call);
      const fn = signatures.get(m[1]);
      if (!fn) problems.push(`read ${call}: function not in the ${where} ABI`);
      else if (fn.outputs.join(",") !== m[2]) problems.push(`read ${call}: ${where} ABI returns (${fn.outputs.join(",")})`);
      else if (!["view", "pure"].includes(fn.mutability)) problems.push(`read ${call}: not a view function`);
    };
    const checkTransact = (signatures, s, where) => {
      const fn = signatures.get(s.transact);
      if (!fn) problems.push(`step ${s.id}: transact ${s.transact} not in the ${where} ABI`);
      else if (["view", "pure"].includes(fn.mutability)) problems.push(`step ${s.id}: ${s.transact} is a view function`);
    };
    const reads = (s) => [...s.guards, ...[...s.params, ...(s.api ? s.api.params : [])].filter((p) => p.call)];
    if (abiFile) {
      const abi = abiSignatures(abiFile);
      // argument reads (arg="view()(type)") and step targets always run on the product
      const product = new Set([wf.stateCall, ...wf.roles.map((r) => r.condition.call), ...loadArgReads(file)]);
      for (const s of wf.steps) {
        if (s.targetCall) product.add(s.targetCall);
        reads(s).filter((x) => !x.onTarget).forEach((x) => product.add(x.call));
      }
      product.forEach((c) => checkRead(abi, c, "product"));
      wf.steps.filter((s) => !s.targetCall).forEach((s) => checkTransact(abi, s, "product"));
    } else if (targetAbiFiles.size || defaultTargetAbiFile) {
      console.log(`${file}: note: reads and steps on the product not checked (no --abi)`);
    }
    // steps with evmstate:target: transact and on="target" reads against the ABI of their target
    const unused = new Set(targetAbiFiles.keys());
    const unchecked = new Set();
    for (const s of wf.steps.filter((x) => x.targetCall)) {
      unused.delete(s.targetCall);
      const targetFile = targetAbiFiles.get(s.targetCall) || defaultTargetAbiFile;
      if (!targetFile) {
        unchecked.add(s.targetCall);
        continue;
      }
      const targetAbi = abiSignatures(targetFile);
      const where = `target ${s.targetCall}`;
      reads(s).filter((x) => x.onTarget).forEach((x) => checkRead(targetAbi, x.call, where));
      checkTransact(targetAbi, s, where);
    }
    unused.forEach((t) => problems.push(`--target-abi ${t}: no step has this evmstate:target`));
    if (unchecked.size && (abiFile || targetAbiFiles.size)) {
      console.log(`${file}: note: steps with evmstate:target ${[...unchecked].join(", ")} not checked (no --target-abi)`);
    }
    // states without any step that are not final would be dead ends
    const offered = new Set(wf.steps.flatMap((s) => wf.states.filter((st) => (s.fromStateMask >> BigInt(st.index)) & 1n).map((st) => st.name)));
    const deadEnds = wf.states.filter((st) => !st.final && !offered.has(st.name)).map((st) => st.name);

    console.log(`${file}: workflow "${wf.id}" (${wf.name})`);
    console.log(`  state:  ${wf.stateCall} -> ${wf.states.map((s) => s.name + (s.final ? "*" : "")).join(", ")}  (* final)`);
    console.log(`  roles:  ${wf.roles.map((r) => r.name).join(", ") || "-"}`);
    console.log(`  steps:  ${wf.steps.length} (${wf.steps.filter((s) => s.optional).length} optional), ` +
      `${wf.steps.reduce((n, s) => n + s.guards.length, 0)} guards, ` +
      `${wf.steps.reduce((n, s) => n + s.params.filter((p) => p.byReference).length, 0)} parameters by reference, ` +
      `${wf.steps.filter((s) => s.api).length} API endpoints, ${wf.steps.filter((s) => s.targetCall).length} steps on another contract`);
    if (deadEnds.length) console.log(`  note:   non-final states without steps: ${deadEnds.join(", ")}`);
    if (problems.length) {
      failed = true;
      // the same read in several steps is reported once
      new Set(problems).forEach((p) => console.log(`  ERROR:  ${p}`));
    } else {
      console.log("  OK");
    }
  } catch (e) {
    failed = true;
    console.log(`${file}: ERROR ${e.message}`);
  }
}
process.exit(failed ? 1 : 0);
