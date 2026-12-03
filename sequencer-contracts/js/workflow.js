// Workflow XML tooling of the npm package "evm-contract-sequencer":
//   loadWorkflow(file)                 parses and validates a workflow definition (same rules as the Java WorkflowXmlParser)
//   publishWorkflow(sequencer, wf)     writes it to a ContractSequencer in one transaction (ethers v6 contract with owner signer)
// The definitions are deployment data: after publishing, the sequencer contract is the only source of the workflow.
const fs = require("fs");
const { XMLParser } = require("fast-xml-parser");
const { ethers } = require("ethers");

const ArgKind = { None: 0, Caller: 1, Constant: 2 };
const Op = { eq: 0, neq: 1, gt: 2, gte: 3, lt: 4, lte: 5 };
const OperandKind = { Constant: 0, Caller: 1, Now: 2 };
const SourceKind = { None: 0, Constant: 1, Read: 2 };

const ARRAYS = new Set(["wf:value", "wf:role", "wf:step", "wf:param", "wf:guard"]);

function parseCall(call) {
  const m = /^(\w+)\(([^()]*)\)\(([^()]*)\)$/.exec(call || "");
  if (!m) throw new Error(`Invalid evmstate:call "${call}", expected name(inputs)(outputs)`);
  const inputs = m[2] ? m[2].split(",") : [];
  if (inputs.length > 1) throw new Error(`At most one argument supported: ${call}`);
  return { selector: ethers.id(`${m[1]}(${m[2]})`).slice(0, 10), inputs, outputs: m[3] ? m[3].split(",") : [] };
}

function parseOperand(value) {
  if (value === "$caller") return { kind: OperandKind.Caller, value: 0n };
  if (value === "$now") return { kind: OperandKind.Now, value: 0n };
  if (value === "true") return { kind: OperandKind.Constant, value: 1n };
  if (value === "false") return { kind: OperandKind.Constant, value: 0n };
  return { kind: OperandKind.Constant, value: BigInt(value) };
}

function parseArg(node, call, inputs) {
  let argKind = ArgKind.None;
  let arg = 0n;
  if (node["@_arg"] !== undefined) {
    if (inputs.length !== 1) throw new Error(`arg given but ${call} takes no argument`);
    if (node["@_arg"] === "$caller") {
      argKind = ArgKind.Caller;
    } else {
      argKind = ArgKind.Constant;
      arg = BigInt(node["@_arg"]);
    }
  } else if (inputs.length !== 0) {
    throw new Error(`${call} needs an arg attribute`);
  }
  return { argKind, arg };
}

function parseParam(node) {
  const param = {
    paramType: node["@_type"], name: node["@_name"], description: node["@_description"] || "",
    sourceKind: SourceKind.None, selector: "0x00000000", argKind: ArgKind.None, arg: 0n, call: "", constantValue: "0x",
    byReference: node["@_reference"] === "true"
  };
  const call = node["@_evmstate:call"];
  if (call !== undefined) {
    const { selector, inputs, outputs } = parseCall(call);
    if (outputs.length !== 1 || outputs[0] !== param.paramType) {
      throw new Error(`${call} must return exactly the parameter type ${param.paramType}`);
    }
    Object.assign(param, { sourceKind: SourceKind.Read, selector, call }, parseArg(node, call, inputs));
    if (param.byReference && param.argKind !== ArgKind.None) {
      throw new Error(`${call}: references must be reads without argument, so that any client can resolve them`);
    }
  } else if (param.byReference) {
    throw new Error(`Parameter ${param.name}: reference="true" needs an evmstate:call`);
  } else if (node["@_value"] !== undefined) {
    param.sourceKind = SourceKind.Constant;
    param.constantValue = ethers.AbiCoder.defaultAbiCoder().encode([param.paramType], [node["@_value"]]);
  }
  return param;
}

function parseCondition(node) {
  const call = node["@_evmstate:call"];
  const { selector, inputs } = parseCall(call);
  const { argKind, arg } = parseArg(node, call, inputs);
  const op = Op[node["@_op"] || "eq"];
  if (op === undefined) throw new Error(`Unknown op ${node["@_op"]}`);
  const operand = parseOperand(node["@_value"] ?? "true");
  return {
    selector, argKind, arg, op,
    operandKind: operand.kind, operand: operand.value,
    call, description: node["@_description"] || ""
  };
}

/** @param file path of a workflow XML file */
function loadWorkflow(file) {
  return parseWorkflow(fs.readFileSync(file, "utf8"));
}

/** @param xml workflow XML as string */
function parseWorkflow(xml) {
  const parser = new XMLParser({ ignoreAttributes: false, attributeNamePrefix: "@_", isArray: (name) => ARRAYS.has(name) });
  const doc = parser.parse(xml);
  if (!doc["wf:workflow"]) throw new Error("Root element must be wf:workflow");
  const wf = doc["wf:workflow"];
  const states = wf["wf:state"]["wf:value"].map((v) => ({
    index: Number(v["@_index"]), name: v["@_name"], final: v["@_final"] === "true"
  }));
  states.forEach((s, i) => { if (s.index !== i) throw new Error(`State indices must be 0..n-1, got ${s.index} at ${i}`); });
  const stateIndex = (name) => {
    const s = states.find((x) => x.name === name);
    if (!s) throw new Error(`Unknown state ${name}`);
    return s.index;
  };
  const roles = ((wf["wf:roles"] || {})["wf:role"] || []).map((r) => ({ name: r["@_name"], condition: parseCondition(r) }));
  const roleIndex = (name) => {
    const i = roles.findIndex((r) => r.name === name);
    if (i < 0) throw new Error(`Unknown role ${name}`);
    return i;
  };
  const steps = (wf["wf:steps"]["wf:step"] || []).map((s) => ({
    id: s["@_id"],
    label: s["@_label"] || s["@_id"],
    transact: s["@_transact"],
    params: (s["wf:param"] || []).map(parseParam),
    fromStateMask: s["@_from"].split(/\s+/).reduce((m, n) => m | (1n << BigInt(stateIndex(n))), 0n),
    toState: stateIndex(s["@_to"]),
    roleMask: (s["@_roles"] ? s["@_roles"].split(/\s+/) : []).reduce((m, n) => m | (1n << BigInt(roleIndex(n))), 0n),
    optional: s["@_optional"] === "true",
    guards: (s["wf:guard"] || []).map(parseCondition)
  }));
  for (const s of steps) {
    const m = /^\w+\(([^()]*)\)$/.exec(s.transact || "");
    if (!m) throw new Error(`Invalid transact "${s.transact}"`);
    const types = m[1] ? m[1].split(",") : [];
    if (types.join(",") !== s.params.map((p) => p.paramType).join(",")) {
      throw new Error(`Step ${s.id}: params do not match ${s.transact}`);
    }
  }
  const stateCall = wf["wf:state"]["@_evmstate:call"];
  return {
    id: wf["@_id"],
    name: wf["@_name"],
    stateCall,
    stateSelector: parseCall(stateCall).selector,
    states,
    finalStateMask: states.reduce((m, s) => (s.final ? m | (1n << BigInt(s.index)) : m), 0n),
    roles,
    steps
  };
}

/** The workflow as IContractSequencer.WorkflowInput (all roles and steps). */
function toWorkflowInput(wf, steps = wf.steps) {
  return {
    id: wf.id,
    name: wf.name,
    stateSelector: wf.stateSelector,
    stateCall: wf.stateCall,
    stateNames: wf.states.map((s) => s.name),
    finalStateMask: wf.finalStateMask,
    roles: wf.roles.map((r) => ({ name: r.name, condition: r.condition })),
    steps: steps.map(toStepInput)
  };
}

function toStepInput(s) {
  return {
    id: s.id, label: s.label, transact: s.transact, fromStateMask: s.fromStateMask, toState: s.toState,
    roleMask: s.roleMask, optional: s.optional, params: s.params, guards: s.guards
  };
}

/**
 * Writes the workflow to the sequencer: one defineWorkflow transaction with all states, roles, steps,
 * parameters and guards. For definitions too large for one block, set maxStepsPerTransaction: the first
 * transaction then carries the first steps, the rest is appended with addSteps.
 * @returns the transaction receipts
 */
async function publishWorkflow(sequencer, wf, { maxStepsPerTransaction = Infinity } = {}) {
  const chunk = Math.max(1, Math.min(maxStepsPerTransaction, wf.steps.length || 1));
  const receipts = [await (await sequencer.defineWorkflow(toWorkflowInput(wf, wf.steps.slice(0, chunk)))).wait()];
  for (let i = chunk; i < wf.steps.length; i += chunk) {
    receipts.push(await (await sequencer.addSteps(wf.id, wf.steps.slice(i, i + chunk).map(toStepInput))).wait());
  }
  return receipts;
}

module.exports = { loadWorkflow, parseWorkflow, publishWorkflow, toWorkflowInput, parseCall, ArgKind, Op, OperandKind, SourceKind };
