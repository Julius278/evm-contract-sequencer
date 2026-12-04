#!/usr/bin/env node
// Validates workflow XML files for the ContractSequencer and prints a summary.
//   npx sequencer-validate-workflow path/to/workflow.xml [more.xml ...]
//   --abi path/to/Contract.abi.json   additionally checks that every evmstate:call and transact
//                                    exists in the contract ABI (Hardhat artifact or plain ABI array)
//   --target-abi path/to/Other.abi.json   ABI of the contract that steps with evmstate:target are sent to
//                                    (reads with on="target" and their transact); without it they are skipped
const fs = require("fs");
const { loadWorkflow, parseCall } = require("../js/workflow");

const args = process.argv.slice(2);
const abiIndex = args.indexOf("--abi");
const abiFile = abiIndex >= 0 ? args.splice(abiIndex, 2)[1] : null;
const targetAbiIndex = args.indexOf("--target-abi");
const targetAbiFile = targetAbiIndex >= 0 ? args.splice(targetAbiIndex, 2)[1] : null;
if (args.length === 0) {
  console.error("usage: sequencer-validate-workflow <workflow.xml>... [--abi <abi.json>] [--target-abi <abi.json>]");
  process.exit(2);
}

function abiSignatures(file) {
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
    if (abiFile) {
      const abi = abiSignatures(abiFile);
      const targetAbi = targetAbiFile ? abiSignatures(targetAbiFile) : null;
      const checkRead = (signatures, call, where) => {
        const m = /^(\w+\([^()]*\))\(([^()]*)\)$/.exec(call);
        const fn = signatures.get(m[1]);
        if (!fn) problems.push(`read ${call}: function not in the ${where} ABI`);
        else if (fn.outputs.join(",") !== m[2]) problems.push(`read ${call}: ${where} ABI returns (${fn.outputs.join(",")})`);
        else if (!["view", "pure"].includes(fn.mutability)) problems.push(`read ${call}: not a view function`);
      };
      const product = new Set([wf.stateCall, ...wf.roles.map((r) => r.condition.call)]);
      const target = new Set();
      for (const s of wf.steps) {
        if (s.targetCall) product.add(s.targetCall);
        for (const x of [...s.guards, ...[...s.params, ...(s.api ? s.api.params : [])].filter((p) => p.call)]) {
          (x.onTarget ? target : product).add(x.call);
        }
      }
      // argument reads (arg="view()(type)") always run on the product
      const argReads = loadArgReads(file);
      argReads.forEach((c) => product.add(c));
      product.forEach((c) => checkRead(abi, c, "product"));
      if (targetAbi) target.forEach((c) => checkRead(targetAbi, c, "target"));
      for (const s of wf.steps) {
        const signatures = s.targetCall ? targetAbi : abi;
        if (!signatures) continue;
        const fn = signatures.get(s.transact);
        if (!fn) problems.push(`step ${s.id}: transact ${s.transact} not in the ${s.targetCall ? "target" : "product"} ABI`);
        else if (["view", "pure"].includes(fn.mutability)) problems.push(`step ${s.id}: ${s.transact} is a view function`);
      }
      if (!targetAbi && wf.steps.some((s) => s.targetCall)) {
        console.log(`${file}: note: steps with evmstate:target not checked (no --target-abi)`);
      }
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
      problems.forEach((p) => console.log(`  ERROR:  ${p}`));
    } else {
      console.log("  OK");
    }
  } catch (e) {
    failed = true;
    console.log(`${file}: ERROR ${e.message}`);
  }
}
process.exit(failed ? 1 : 0);
