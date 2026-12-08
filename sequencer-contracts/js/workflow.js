// Workflow XML tooling of the npm package "evm-contract-sequencer":
//   loadWorkflow(file)                 parses and validates a workflow definition (same rules as the Java WorkflowXmlParser)
//   publishWorkflow(sequencer, wf)     writes it to a ContractSequencer with as few transactions as fit into the
//                                      gas budget, usually one (ethers v6 contract with owner signer)
//   updateStepApi(sequencer, id, step, api)  replaces the API endpoint of one step (setStepApi);
//                                            sequencer.getStepApi(id, step) reads the current one
// The definitions are deployment data: after publishing, the sequencer contract is the only source of the workflow.
// Also exported (js/artifacts.js): loadArtifact(name), deployArtifact(name, args, signer) for the canonical bytecode.
const fs = require("fs");
const { XMLParser } = require("fast-xml-parser");
const { ethers } = require("ethers");

const ArgKind = { None: 0, Caller: 1, Constant: 2, Self: 3, ProductRead: 4 };
const Op = { eq: 0, neq: 1, gt: 2, gte: 3, lt: 4, lte: 5 };
const OperandKind = { Constant: 0, Caller: 1, Now: 2 };
const SourceKind = { None: 0, Constant: 1, Read: 2, Self: 3 };

const ARRAYS = new Set(["wf:value", "wf:role", "wf:step", "wf:param", "wf:guard"]);
const NO_API = { method: "", url: "", description: "", params: [] };
/** 32-byte return types a view may have when its result is used as argument or step callee. */
const WORD = /^(u?int\d*|bytes32|address|bool)$/;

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

/**
 * arg: "$caller", "$self" (the product address), a constant, or the evmstate:call of a view without arguments
 * on the product whose 32-byte result is passed, e.g. arg="currentTransferId()(uint256)". A definition read back
 * from the chain keeps only the selector of that view: arg="selector:0x..." (written by the Java WorkflowXmlWriter).
 */
function parseArg(node, call, inputs) {
  let argKind = ArgKind.None;
  let arg = 0n;
  if (node["@_arg"] !== undefined) {
    if (inputs.length !== 1) throw new Error(`arg given but ${call} takes no argument`);
    const value = String(node["@_arg"]);
    if (value === "$caller") {
      argKind = ArgKind.Caller;
    } else if (value === "$self") {
      argKind = ArgKind.Self;
    } else if (/^selector:0x[0-9a-fA-F]{8}$/.test(value)) {
      argKind = ArgKind.ProductRead;
      arg = BigInt(value.slice(9));
    } else if (value.includes("(")) {
      const read = parseCall(value);
      if (read.inputs.length !== 0 || read.outputs.length !== 1 || !WORD.test(read.outputs[0])) {
        throw new Error(`arg ${value} of ${call}: must be a view without arguments returning one 32-byte value`);
      }
      argKind = ArgKind.ProductRead;
      arg = BigInt(read.selector);
    } else {
      argKind = ArgKind.Constant;
      arg = BigInt(value);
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
    byReference: node["@_reference"] === "true",
    required: node["@_required"] === "true",
    onCallee: parseOn(node),
    // the client shows the suggested value but must not let the user change it (e.g. an identifier of the product)
    readOnly: node["@_readonly"] === "true"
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
  } else if (param.onCallee) {
    throw new Error(`Parameter ${param.name}: on="callee" needs an evmstate:call`);
  } else if (node["@_value"] === "$self") {
    if (param.paramType !== "address") throw new Error(`Parameter ${param.name}: value="$self" needs type address`);
    param.sourceKind = SourceKind.Self;
  } else if (node["@_value"] !== undefined) {
    param.sourceKind = SourceKind.Constant;
    param.constantValue = ethers.AbiCoder.defaultAbiCoder().encode([param.paramType], [node["@_value"]]);
  }
  if (param.readOnly && (param.byReference || param.sourceKind === SourceKind.None)) {
    throw new Error(`Parameter ${param.name}: readonly="true" needs a suggested value (evmstate:call or value), not a reference or user input`);
  }
  return param;
}

const API_METHODS = new Set(["GET", "POST", "PUT", "PATCH", "DELETE"]);

/** Optional API endpoint of a step: method, URL template ({target}, {caller}, {apiParamName}), own parameters. */
function parseApi(node, stepId) {
  const method = String(node["@_method"] || "").toUpperCase();
  if (!API_METHODS.has(method)) throw new Error(`Step ${stepId}: api method must be one of ${[...API_METHODS].join(", ")}`);
  const url = node["@_url"];
  if (!url) throw new Error(`Step ${stepId}: api needs a url`);
  const params = (node["wf:param"] || []).map(parseParam);
  const names = new Set(["target", "caller", ...params.map((p) => p.name)]);
  for (const m of url.matchAll(/\{([^}]*)\}/g)) {
    if (!names.has(m[1])) throw new Error(`Step ${stepId}: api url placeholder {${m[1]}} is neither target, caller nor an api parameter`);
  }
  return { method, url, description: node["@_description"] || "", params };
}

/** on="callee": read on the step's callee (evmstate:callee of the step) instead of the product. */
function parseOn(node) {
  const on = node["@_on"];
  if (on !== undefined && on !== "product" && on !== "callee") throw new Error(`on must be product or callee, got ${on}`);
  return on === "callee";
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
    call, description: node["@_description"] || "",
    onCallee: parseOn(node)
  };
}

/** evmstate:callee of a step: view without arguments on the product returning the contract to send the step to. */
function parseCallee(node) {
  const calleeCall = node["@_evmstate:callee"];
  if (calleeCall === undefined) return { calleeSelector: "0x00000000", calleeCall: "" };
  const { selector, inputs, outputs } = parseCall(calleeCall);
  if (inputs.length !== 0 || outputs.join(",") !== "address") {
    throw new Error(`Step ${node["@_id"]}: evmstate:callee ${calleeCall} must be a view without arguments returning address`);
  }
  return { calleeSelector: selector, calleeCall };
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
  const roles = ((wf["wf:roles"] || {})["wf:role"] || []).map((r) => {
    const condition = parseCondition(r);
    if (condition.onCallee) throw new Error(`Role ${r["@_name"]}: roles are read on the product, on="callee" is not possible`);
    return { name: r["@_name"], condition };
  });
  const roleIndex = (name) => {
    const i = roles.findIndex((r) => r.name === name);
    if (i < 0) throw new Error(`Unknown role ${name}`);
    return i;
  };
  const steps = (wf["wf:steps"]["wf:step"] || []).map((s) => ({
    id: s["@_id"],
    label: s["@_label"] || s["@_id"],
    transact: s["@_transact"],
    // transaction parameters are always required (ABI)
    params: (s["wf:param"] || []).map((p) => ({ ...parseParam(p), required: true })),
    fromStateMask: s["@_from"].split(/\s+/).reduce((m, n) => m | (1n << BigInt(stateIndex(n))), 0n),
    toState: stateIndex(s["@_to"]),
    roleMask: (s["@_roles"] ? s["@_roles"].split(/\s+/) : []).reduce((m, n) => m | (1n << BigInt(roleIndex(n))), 0n),
    optional: s["@_optional"] === "true",
    guards: (s["wf:guard"] || []).map(parseCondition),
    api: s["wf:api"] ? parseApi(s["wf:api"], s["@_id"]) : null,
    ...parseCallee(s)
  }));
  for (const s of steps) {
    const onCallee = [...s.params, ...s.guards, ...(s.api ? s.api.params : [])].some((x) => x.onCallee);
    if (onCallee && !s.calleeCall) throw new Error(`Step ${s.id}: on="callee" needs evmstate:callee on the step`);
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
    roleMask: s.roleMask, optional: s.optional, params: s.params, guards: s.guards, api: s.api || NO_API,
    calleeSelector: s.calleeSelector || "0x00000000", calleeCall: s.calleeCall || ""
  };
}

/** Revert reason of a failed call/estimate (ethers v6 or Hardhat provider), null if it is not a revert (e.g. out of gas). */
function revertReason(e, contractInterface) {
  if (e.reason) return e.reason;
  if (e.revert?.args?.length) return String(e.revert.args[0]);
  const data = typeof e.data === "string" ? e.data : e.info?.error?.data;
  if (typeof data === "string" && data.startsWith("0x08c379a0")) {
    return ethers.AbiCoder.defaultAbiCoder().decode(["string"], "0x" + data.slice(10))[0];
  }
  if (typeof data === "string" && data.length > 2) {
    // custom error of the contract, e.g. OwnableUnauthorizedAccount(0x...) from Ownable2Step
    const error = contractInterface?.parseError(data);
    return error ? `${error.name}(${error.args.map(String).join(", ")})` : `custom error ${data.slice(0, 10)}`;
  }
  const message = String(e.shortMessage || e.message || "");
  return /revert/i.test(message) ? message : null;
}

/**
 * Writes the workflow to the sequencer with as few transactions as possible, without running out of gas:
 *  - every transaction is estimated first; a revert (e.g. OwnableUnauthorizedAccount) is reported before anything is sent,
 *  - as long as it fits into the gas budget, everything goes into one defineWorkflow transaction; otherwise
 *    each transaction takes as many of the remaining steps as fit (defineWorkflow, then addSteps),
 *  - each transaction is sent with the estimate plus gasMarginPercent as gas limit (which must fit into the budget).
 * @param options.maxGasPerTransaction gas budget per transaction (default: 90 % of the block gas limit)
 * @param options.maxStepsPerTransaction upper bound of steps per transaction (default: no bound)
 * @param options.gasMarginPercent margin on top of the estimate (default 20)
 * @returns the transaction receipts (first defineWorkflow, then addSteps)
 */
async function publishWorkflow(sequencer, wf, { maxStepsPerTransaction = Infinity, maxGasPerTransaction, gasMarginPercent = 20 } = {}) {
  const provider = sequencer.runner.provider;
  const maxGas = maxGasPerTransaction != null
    ? BigInt(maxGasPerTransaction)
    : ((await provider.getBlock("latest")).gasLimit * 90n) / 100n;

  const attempt = async (index, count, first) => {
    const steps = wf.steps.slice(index, index + count);
    const name = first ? "defineWorkflow" : "addSteps";
    const args = first ? [toWorkflowInput(wf, steps)] : [wf.id, steps.map(toStepInput)];
    let estimate = null;
    try {
      estimate = await sequencer[name].estimateGas(...args);
    } catch (e) {
      const reason = revertReason(e, sequencer.interface);
      if (reason) throw new Error(`Workflow '${wf.id}': ${name} would revert: ${reason}`);
      // otherwise the node could not estimate it within its limits: too much gas
    }
    const gasLimit = estimate === null ? null : (estimate * BigInt(100 + gasMarginPercent)) / 100n;
    return { name, args, count, gasLimit, fits: gasLimit !== null && gasLimit <= maxGas };
  };

  // as many of the remaining steps as fit (binary search over estimates): minimal number of transactions
  const largestFitting = async (index, first) => {
    const upper = Math.min(maxStepsPerTransaction, wf.steps.length - index);
    const all = await attempt(index, upper, first);
    if (all.fits) return all;
    let best = null;
    let low = 1;
    let high = upper - 1;
    while (low <= high) {
      const mid = Math.floor((low + high) / 2);
      const candidate = await attempt(index, mid, first);
      if (candidate.fits) {
        best = candidate;
        low = mid + 1;
      } else {
        high = mid - 1;
      }
    }
    if (!best) {
      throw new Error(`Workflow '${wf.id}': ${all.name} with ${Math.min(1, upper)} step(s) needs more than the gas budget of ${maxGas}`);
    }
    return best;
  };

  const receipts = [];
  let index = 0;
  let first = true;
  while (first || index < wf.steps.length) {
    const tx = await largestFitting(index, first);
    receipts.push(await (await sequencer[tx.name](...tx.args, { gasLimit: tx.gasLimit })).wait());
    index += tx.count;
    first = false;
  }
  return receipts;
}

/**
 * Replaces the API endpoint of one step on chain (setStepApi), e.g. after the backend endpoint got an additional
 * required parameter. api: the step's api from loadWorkflow (or null to remove the API endpoint).
 * The transaction is estimated first and sent with estimate + gasMarginPercent as gas limit. Reads with
 * on="callee" in the api need a step with evmstate:callee (the contract rejects them otherwise).
 */
async function updateStepApi(sequencer, workflowId, stepId, api, { gasMarginPercent = 20 } = {}) {
  const input = api || NO_API;
  let estimate;
  try {
    estimate = await sequencer.setStepApi.estimateGas(workflowId, stepId, input);
  } catch (e) {
    const reason = revertReason(e, sequencer.interface);
    if (reason) throw new Error(`Workflow '${workflowId}': setStepApi(${stepId}) would revert: ${reason}`);
    // not a revert: e.g. the node is not reachable or could not estimate within its limits
    throw new Error(`Workflow '${workflowId}': setStepApi(${stepId}) could not be estimated: ${e.shortMessage || e.message}`, { cause: e });
  }
  const gasLimit = (estimate * BigInt(100 + gasMarginPercent)) / 100n;
  return (await sequencer.setStepApi(workflowId, stepId, input, { gasLimit })).wait();
}

const { loadArtifact, deployArtifact, ARTIFACT_NAMES, INTERFACE_NAMES } = require("./artifacts");

module.exports = {
  loadWorkflow, parseWorkflow, publishWorkflow, updateStepApi, toWorkflowInput, parseCall,
  ArgKind, Op, OperandKind, SourceKind,
  loadArtifact, deployArtifact, ARTIFACT_NAMES, INTERFACE_NAMES
};
