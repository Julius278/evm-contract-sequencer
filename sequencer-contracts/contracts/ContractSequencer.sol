// SPDX-License-Identifier: Apache-2.0
pragma solidity ^0.8.20;

/*
 * Origin / provenance:
 *   Own implementation for this repository (no copied code). Conceptually inspired by the state machine
 *   of ERC-6123 / SDC.sol (finmath-smart-derivative-contract) and the evmstate:call notation of the
 *   ERC-8100 product term templates in the same repository. Ownership: OpenZeppelin Ownable2Step (MIT,
 *   imported from @openzeppelin/contracts 5.1.0, not copied into this file).
 */

import "@openzeppelin/contracts/access/Ownable2Step.sol";
import "./IContractSequencer.sol";
import "./ISequencerXmlRenderer.sol";

/**
 * @title ContractSequencer - generic next-step resolver for state-machine contracts
 * @notice Deployed once and referenced by product factories. It holds workflow definitions
 * (states, roles, steps, guards, parameter sources) and evaluates them against a target contract by
 * reading its state through staticcalls. Products therefore need no sequencing logic of their own and
 * the sequencer can be replaced (factory.setSequencer) without touching product code. Backends and
 * frontends need no product knowledge: the result contains the state, the status, every possible step
 * with role and guard results, and suggested ABI-encoded argument values read from the product.
 *
 * Roles and guards read view functions on the target that return a single 32-byte word
 * (uint, bool, address, enum). Parameter sources may return any single ABI value (also string).
 * A read may take no argument, the caller address, or a constant. The notation of reads follows the
 * evmstate:call convention, e.g. "balanceOf(address)(uint256)". Comparisons are unsigned.
 */
contract ContractSequencer is IContractSequencer, Ownable2Step {

    /// @notice Parameter of a step and where its suggested value comes from.
    struct Role {
        string name;
        Condition condition;
    }

    struct Step {
        string id;
        string label;
        string transact;          // function signature to send, e.g. "subscribe(uint256)"
        uint256 fromStateMask;    // bit i set: step is offered in state i
        uint8 toState;
        uint256 roleMask;         // bit i set: role i may execute; 0 = anybody
        bool optional;            // optional actions are listed but never proposed as next step
        Param[] params;
        Condition[] guards;
        Api api;
        bytes4 calleeSelector;    // 0 = the product
        string calleeCall;
    }

    struct Api {
        string method;            // empty = no API endpoint
        string url;
        string description;
        Param[] params;
    }

    struct Workflow {
        bool exists;
        string id;
        string name;
        bytes4 stateSelector;
        string stateCall;
        string[] stateNames;
        uint256 finalStateMask;
        Role[] roles;
        Step[] steps;
    }


    string public constant VERSION = "1.11.0";

    address public xmlRenderer;

    mapping(bytes32 => Workflow) private workflows;
    string[] private workflowIds;
    mapping(address => bytes32) private contractWorkflow;
    mapping(bytes32 => bytes32) private codehashWorkflow;
    bytes32 private defaultWorkflow;                    // fallback for targets without a binding (0 = none)
    mapping(bytes32 => uint256) private versions;       // per workflow: number of definition changes
    mapping(bytes32 => uint256) private changedAt;      // per workflow: block of the last change

    /// @dev Ownership changes in two steps: transferOwnership(newOwner) by the owner, then acceptOwnership()
    /// by the new owner. A mistyped address therefore never takes over the sequencer.
    constructor() Ownable(msg.sender) {
    }

    /// @dev Disabled: without an owner all workflows and bindings would be frozen for good, in one transaction
    /// and without the second step that protects transferOwnership. Before the change to Ownable2Step the
    /// ownership could not be given up either (transferOwnership required a non-zero owner); Ownable2Step alone
    /// would allow renounceOwnership as a way to freeze the sequencer. Remove this override if freezing is wanted.
    function renounceOwnership() public view override onlyOwner {
        revert("Renouncing disabled");
    }

    function owner() public view override(Ownable, IContractSequencer) returns (address) {
        return super.owner();
    }

    function pendingOwner() public view override(Ownable2Step, IContractSequencer) returns (address) {
        return super.pendingOwner();
    }

    function setXmlRenderer(address renderer) external onlyOwner {
        emit XmlRendererUpdated(xmlRenderer, renderer);
        xmlRenderer = renderer;
    }

    /*
     * Definition: the complete workflow in one transaction. Nested calldata structs are copied into
     * storage field by field.
     */

    /// @notice Creates a workflow or replaces an existing one with the same id.
    function defineWorkflow(WorkflowInput calldata input) external onlyOwner {
        require(input.stateNames.length > 0 && input.stateNames.length <= 256, "Invalid state count");
        require(input.roles.length <= 256, "Too many roles");
        bytes32 key = _key(input.id);
        if (workflows[key].exists) {
            delete workflows[key];
        } else {
            workflowIds.push(input.id);
        }
        Workflow storage wf = workflows[key];
        wf.exists = true;
        wf.id = input.id;
        wf.name = input.name;
        wf.stateSelector = input.stateSelector;
        wf.stateCall = input.stateCall;
        for (uint256 i = 0; i < input.stateNames.length; i++) {
            wf.stateNames.push(input.stateNames[i]);
        }
        wf.finalStateMask = input.finalStateMask;
        for (uint256 i = 0; i < input.roles.length; i++) {
            Role storage role = wf.roles.push();
            role.name = input.roles[i].name;
            _store(role.condition, input.roles[i].condition);
        }
        _addSteps(wf, input.steps);
        _touch(key);
        emit WorkflowDefined(input.id);
    }

    function addSteps(string calldata workflowId, StepInput[] calldata steps) external onlyOwner {
        bytes32 key = _key(workflowId);
        _addSteps(_workflow(key), steps);
        _touch(key);
    }

    function _addSteps(Workflow storage wf, StepInput[] calldata steps) internal {
        for (uint256 i = 0; i < steps.length; i++) {
            _addStep(wf, steps[i]);
        }
    }

    function _addStep(Workflow storage wf, StepInput calldata input) internal {
        require(input.toState < wf.stateNames.length, "Unknown target state");
        require(input.roleMask >> wf.roles.length == 0, "Unknown role");
        Step storage step = wf.steps.push();
        step.id = input.id;
        step.label = input.label;
        step.transact = input.transact;
        step.fromStateMask = input.fromStateMask;
        step.toState = input.toState;
        step.roleMask = input.roleMask;
        step.optional = input.optional;
        step.calleeSelector = input.calleeSelector;
        step.calleeCall = input.calleeCall;
        for (uint256 i = 0; i < input.params.length; i++) {
            _storeParam(step, step.params.push(), input.params[i]);
        }
        for (uint256 i = 0; i < input.guards.length; i++) {
            _requireCallee(step, input.guards[i].onCallee);
            _store(step.guards.push(), input.guards[i]);
        }
        if (bytes(input.api.method).length > 0) {
            _storeApi(step, input.api);
        }
    }

    function _storeApi(Step storage step, ApiInput calldata input) internal {
        Api storage api = step.api;
        api.method = input.method;
        api.url = input.url;
        api.description = input.description;
        for (uint256 i = 0; i < input.params.length; i++) {
            _storeParam(step, api.params.push(), input.params[i]);
        }
    }

    /// @dev Reads on the step's callee (onCallee) need a step with calleeCall; otherwise they would silently
    /// run on the product.
    function _requireCallee(Step storage step, bool onCallee) internal view {
        require(!onCallee || step.calleeSelector != bytes4(0), "onCallee without step callee");
    }

    /// @notice Replaces the API endpoint of one step; empty method removes it.
    function setStepApi(string calldata workflowId, string calldata stepId, ApiInput calldata api) external onlyOwner {
        bytes32 key = _key(workflowId);
        Workflow storage wf = _workflow(key);
        Step storage step = wf.steps[_stepIndex(wf, stepId)];
        delete step.api;
        if (bytes(api.method).length > 0) {
            _storeApi(step, api);
        }
        _touch(key);
        emit StepApiUpdated(workflowId, stepId);
    }

    function _stepIndex(Workflow storage wf, string calldata stepId) internal view returns (uint256) {
        bytes32 id = keccak256(bytes(stepId));
        for (uint256 i = 0; i < wf.steps.length; i++) {
            if (keccak256(bytes(wf.steps[i].id)) == id) return i;
        }
        revert("Unknown step");
    }

    function _storeParam(Step storage step, Param storage p, Param calldata param) internal {
        _requireCallee(step, param.onCallee);
        p.paramType = param.paramType;
        p.name = param.name;
        p.description = param.description;
        p.sourceKind = param.sourceKind;
        p.selector = param.selector;
        p.argKind = param.argKind;
        p.arg = param.arg;
        p.call = param.call;
        p.constantValue = param.constantValue;
        p.byReference = param.byReference;
        p.required = param.required;
        p.onCallee = param.onCallee;
        p.readOnly = param.readOnly;
    }

    /// @notice All contracts with this runtime code follow the workflow (e.g. every bond of a factory).
    function bindCodehash(bytes32 codehash, string calldata workflowId) external onlyOwner {
        bytes32 key = _key(workflowId);
        _workflow(key);
        codehashWorkflow[codehash] = key;
        emit CodehashBound(codehash, workflowId);
    }

    /// @notice Explicit binding for a single contract, takes precedence over the codehash binding.
    function bindContract(address target, string calldata workflowId) external onlyOwner {
        bytes32 key = _key(workflowId);
        _workflow(key);
        contractWorkflow[target] = key;
        emit ContractBound(target, workflowId);
    }

    /// @notice Workflow for all targets without a contract or codehash binding; empty id removes it.
    function setDefaultWorkflow(string calldata workflowId) external onlyOwner {
        bytes32 key;
        if (bytes(workflowId).length > 0) {
            key = _key(workflowId);
            _workflow(key);
        }
        defaultWorkflow = key;
        emit DefaultWorkflowSet(workflowId);
    }

    function defaultWorkflowId() external view returns (string memory) {
        return workflows[defaultWorkflow].id;
    }

    /*
     * Lookup
     */

    function workflowCount() external view returns (uint256) {
        return workflowIds.length;
    }

    function workflowIdAt(uint256 index) external view returns (string memory) {
        return workflowIds[index];
    }

    function hasWorkflow(address target) external view returns (bool) {
        return _resolve(target) != bytes32(0);
    }

    function workflowOf(address target) external view returns (string memory) {
        return workflows[_resolved(target)].id;
    }

    /// @notice Static description of the workflow bound to the target (e.g. for a lifecycle timeline).
    function describe(address target) external view returns (
        string memory id, string memory name, string memory stateCall, string[] memory stateNames,
        uint256 finalStateMask, string[] memory roleNames, string[] memory stepIds
    ) {
        return _describe(workflows[_resolved(target)]);
    }

    /// @notice Static description of a workflow by id (e.g. for an admin UI).
    function describeWorkflow(string calldata workflowId) external view returns (
        string memory id, string memory name, string memory stateCall, string[] memory stateNames,
        uint256 finalStateMask, string[] memory roleNames, string[] memory stepIds
    ) {
        return _describe(_workflow(_key(workflowId)));
    }

    /// @notice Number of definition changes (defineWorkflow, addSteps, setStepApi) and block of the last change.
    function workflowVersion(string calldata workflowId) external view returns (uint256 version, uint256 changedAtBlock) {
        bytes32 key = _key(workflowId);
        _workflow(key);
        return (versions[key], changedAt[key]);
    }

    /// @notice The complete API endpoint of one step (method empty = none), in the format setStepApi takes.
    function getStepApi(string calldata workflowId, string calldata stepId) external view returns (ApiInput memory) {
        Workflow storage wf = _workflow(_key(workflowId));
        Api storage api = wf.steps[_stepIndex(wf, stepId)].api;
        return ApiInput(api.method, api.url, api.description, api.params);
    }

    function _describe(Workflow storage wf) internal view returns (
        string memory id, string memory name, string memory stateCall, string[] memory stateNames,
        uint256 finalStateMask, string[] memory roleNames, string[] memory stepIds
    ) {
        roleNames = new string[](wf.roles.length);
        for (uint256 i = 0; i < wf.roles.length; i++) {
            roleNames[i] = wf.roles[i].name;
        }
        stepIds = new string[](wf.steps.length);
        for (uint256 i = 0; i < wf.steps.length; i++) {
            stepIds[i] = wf.steps[i].id;
        }
        return (wf.id, wf.name, wf.stateCall, wf.stateNames, wf.finalStateMask, roleNames, stepIds);
    }

    /*
     * Evaluation
     */

    /// @notice All steps offered in the target's current state, evaluated for the caller
    /// (address(0) = no role check), the status and the index of the next (first enabled) step.
    function evaluate(address target, address caller) external view returns (SequencerResult memory) {
        return _evaluate(workflows[_resolved(target)], target, caller);
    }

    /// @notice Same result as evaluate() as XML document (evmstate:call style), rendered by the xmlRenderer.
    /// All steps offered in the current state are included (enabled and blocked ones).
    function evaluateXml(address target, address caller) external view returns (string memory) {
        return _xml(target, caller, false);
    }

    /// @param onlyEnabled true: only steps the caller can execute now (less XML, less gas);
    /// lifecycle, state, status and next step are the same as without the filter
    function evaluateXml(address target, address caller, bool onlyEnabled) external view returns (string memory) {
        return _xml(target, caller, onlyEnabled);
    }

    function _xml(address target, address caller, bool onlyEnabled) internal view returns (string memory) {
        require(xmlRenderer != address(0), "No XML renderer set");
        return ISequencerXmlRenderer(xmlRenderer).render(address(this), target, caller, onlyEnabled);
    }

    function evaluateWith(string calldata workflowId, address target, address caller) external view returns (SequencerResult memory) {
        return _evaluate(_workflow(_key(workflowId)), target, caller);
    }

    /// @notice evaluateXml() with an explicitly chosen workflow: read-only, the target needs no binding
    /// (e.g. for products whose code differs per instance because of immutables).
    function evaluateXmlWith(string calldata workflowId, address target, address caller, bool onlyEnabled) external view returns (string memory) {
        require(xmlRenderer != address(0), "No XML renderer set");
        return ISequencerXmlRenderer(xmlRenderer).renderWith(address(this), workflowId, target, caller, onlyEnabled);
    }

    function nextStep(address target, address caller) external view returns (bool found, StepResult memory step) {
        return _next(_evaluate(workflows[_resolved(target)], target, caller));
    }

    /// @notice nextStep() with an explicitly chosen workflow (ignores the binding of the target).
    function nextStepWith(string calldata workflowId, address target, address caller) external view returns (bool found, StepResult memory step) {
        return _next(_evaluate(_workflow(_key(workflowId)), target, caller));
    }

    function _next(SequencerResult memory result) internal pure returns (bool found, StepResult memory step) {
        if (result.hasNextStep) {
            return (true, result.steps[result.nextStep]);
        }
        return (false, step);
    }

    function _evaluate(Workflow storage wf, address target, address caller) internal view returns (SequencerResult memory r) {
        r.workflowId = wf.id;
        r.workflowName = wf.name;
        r.target = target;
        r.caller = caller;
        r.timestamp = block.timestamp;
        r.stateCall = wf.stateCall;

        (bool ok, uint256 state) = _read(target, target, wf.stateSelector, ArgKind.None, 0, caller);
        require(ok, "State read failed");
        require(state < wf.stateNames.length, "Unknown state value");
        r.state = uint8(state);
        r.stateName = wf.stateNames[state];
        r.finalState = (wf.finalStateMask >> state) & 1 == 1;

        uint256 count = 0;
        for (uint256 i = 0; i < wf.steps.length; i++) {
            if ((wf.steps[i].fromStateMask >> state) & 1 == 1) count++;
        }
        r.steps = new StepResult[](count);
        uint256 j = 0;
        bool otherParty = false;
        for (uint256 i = 0; i < wf.steps.length; i++) {
            if ((wf.steps[i].fromStateMask >> state) & 1 == 0) continue;
            StepResult memory s = _evaluateStep(wf, i, target, caller);
            r.steps[j] = s;
            if (!r.hasNextStep && s.enabled && !s.optional) {
                r.hasNextStep = true;
                r.nextStep = j;
            }
            if (!s.optional && s.callee != address(0) && s.guardsSatisfied && s.roleChecked && !s.roleSatisfied) {
                otherParty = true;
            }
            j++;
        }
        r.status = uint8(r.finalState ? Status.Final
            : r.hasNextStep ? Status.ActionAvailable
            : otherParty ? Status.WaitingForOtherParty
            : Status.WaitingForCondition);
    }

    function _evaluateStep(Workflow storage wf, uint256 index, address product, address caller) internal view returns (StepResult memory s) {
        Step storage step = wf.steps[index];
        s.stepIndex = index;
        s.id = step.id;
        s.label = step.label;
        s.transact = step.transact;
        s.toState = step.toState;
        s.toStateName = wf.stateNames[step.toState];
        s.optional = step.optional;
        s.callee = product;
        if (step.calleeSelector != bytes4(0)) {
            s.calleeCall = step.calleeCall;
            (bool ok, uint256 value) = _read(product, product, step.calleeSelector, ArgKind.None, 0, caller);
            // an address without code would accept any transaction as a no-op: treated like an unreadable callee
            address stepCallee = address(uint160(value));
            s.callee = ok && stepCallee.code.length > 0 ? stepCallee : address(0);
        }

        (s.allowedRoles, s.roleSatisfied) = _checkRoles(wf, step.roleMask, product, caller);
        s.roleChecked = caller != address(0);

        s.guards = new GuardResult[](step.guards.length);
        s.guardsSatisfied = true;
        for (uint256 g = 0; g < step.guards.length; g++) {
            s.guards[g] = _check(step.guards[g], product, s.callee, caller);
            s.guardsSatisfied = s.guardsSatisfied && s.guards[g].satisfied;
        }
        s.enabled = s.callee != address(0) && s.guardsSatisfied && (!s.roleChecked || s.roleSatisfied);
        s.params = _evaluateParams(step.params, product, s.callee, caller);
        if (bytes(step.api.method).length > 0) {
            s.api.method = step.api.method;
            s.api.url = step.api.url;
            s.api.description = step.api.description;
            s.api.params = _evaluateParams(step.api.params, product, s.callee, caller);
        }
    }

    function _evaluateParams(Param[] storage list, address product, address stepCallee, address caller)
        internal view returns (ParamResult[] memory params)
    {
        params = new ParamResult[](list.length);
        for (uint256 i = 0; i < list.length; i++) {
            Param storage p = list[i];
            params[i].paramType = p.paramType;
            params[i].name = p.name;
            params[i].description = p.description;
            params[i].required = p.required;
            params[i].onCallee = p.onCallee;
            params[i].readOnly = p.readOnly;
            if (p.sourceKind == SourceKind.Constant) {
                params[i].source = "constant";
                params[i].hasValue = true;
                params[i].value = p.constantValue;
            } else if (p.sourceKind == SourceKind.Self) {
                params[i].source = "$self";
                params[i].hasValue = true;
                params[i].value = abi.encode(product);
            } else if (p.sourceKind == SourceKind.Read && p.byReference) {
                params[i].source = p.call;
                params[i].byReference = true;
            } else if (p.sourceKind == SourceKind.Read) {
                params[i].source = p.call;
                (bool ok, bytes memory ret) = _readRaw(p.onCallee ? stepCallee : product, product, p.selector, p.argKind, p.arg, caller);
                params[i].hasValue = ok && ret.length >= 32;
                if (params[i].hasValue) params[i].value = ret;
            }
        }
    }

    function _checkRoles(Workflow storage wf, uint256 mask, address target, address caller)
        internal view returns (string[] memory names, bool satisfied)
    {
        if (mask == 0) {
            return (names, true);
        }
        uint256 count = 0;
        for (uint256 i = 0; i < wf.roles.length; i++) {
            if ((mask >> i) & 1 == 1) count++;
        }
        names = new string[](count);
        uint256 j = 0;
        for (uint256 i = 0; i < wf.roles.length; i++) {
            if ((mask >> i) & 1 == 0) continue;
            names[j++] = wf.roles[i].name;
            if (!satisfied && caller != address(0)) {
                satisfied = _check(wf.roles[i].condition, target, target, caller).satisfied;
            }
        }
    }

    /// @param product the evaluated contract; stepCallee the contract the step is sent to (reads with onCallee)
    function _check(Condition storage c, address product, address stepCallee, address caller) internal view returns (GuardResult memory g) {
        g.call = c.call;
        g.description = c.description;
        g.op = uint8(c.op);
        g.operandKind = uint8(c.operandKind);
        g.onCallee = c.onCallee;
        (g.readable, g.actual) = _read(c.onCallee ? stepCallee : product, product, c.selector, c.argKind, c.arg, caller);
        if (c.operandKind == OperandKind.Constant) {
            g.expected = c.operand;
        } else if (c.operandKind == OperandKind.Caller) {
            g.expected = uint256(uint160(caller));
        } else {
            g.expected = block.timestamp;
        }
        g.satisfied = g.readable && _compare(g.actual, c.op, g.expected);
    }

    function _read(address at, address product, bytes4 selector, ArgKind argKind, uint256 arg, address caller)
        internal view returns (bool ok, uint256 value)
    {
        bytes memory ret;
        (ok, ret) = _readRaw(at, product, selector, argKind, arg, caller);
        if (!ok || ret.length < 32) {
            return (false, 0);
        }
        value = abi.decode(ret, (uint256));
    }

    /// @param at contract to read from (address(0): not readable); product the evaluated contract ($self and
    /// the source of ProductRead arguments)
    function _readRaw(address at, address product, bytes4 selector, ArgKind argKind, uint256 arg, address caller)
        internal view returns (bool ok, bytes memory ret)
    {
        if (at == address(0)) {
            return (false, ret);
        }
        if (argKind == ArgKind.Caller) {
            arg = uint256(uint160(caller));
        } else if (argKind == ArgKind.Self) {
            arg = uint256(uint160(product));
        } else if (argKind == ArgKind.ProductRead) {
            (ok, arg) = _read(product, product, bytes4(uint32(arg)), ArgKind.None, 0, caller);
            if (!ok) return (false, ret);
        }
        (ok, ret) = at.staticcall(argKind == ArgKind.None ? abi.encodePacked(selector) : abi.encodeWithSelector(selector, arg));
    }

    function _compare(uint256 a, Op op, uint256 b) internal pure returns (bool) {
        if (op == Op.Eq) return a == b;
        if (op == Op.Neq) return a != b;
        if (op == Op.Gt) return a > b;
        if (op == Op.Gte) return a >= b;
        if (op == Op.Lt) return a < b;
        return a <= b;
    }

    function _store(Condition storage target, Condition calldata source) internal {
        target.selector = source.selector;
        target.argKind = source.argKind;
        target.arg = source.arg;
        target.op = source.op;
        target.operandKind = source.operandKind;
        target.operand = source.operand;
        target.call = source.call;
        target.description = source.description;
        target.onCallee = source.onCallee;
    }

    function _resolve(address target) internal view returns (bytes32 key) {
        key = contractWorkflow[target];
        if (key == bytes32(0)) {
            key = codehashWorkflow[target.codehash];
        }
        if (key == bytes32(0)) {
            key = defaultWorkflow;
        }
    }

    function _touch(bytes32 key) internal {
        versions[key] += 1;
        changedAt[key] = block.number;
    }

    function _resolved(address target) internal view returns (bytes32 key) {
        key = _resolve(target);
        require(key != bytes32(0), "No workflow bound to target");
    }

    function _workflow(bytes32 key) internal view returns (Workflow storage wf) {
        wf = workflows[key];
        require(wf.exists, "Unknown workflow");
    }

    function _key(string memory id) internal pure returns (bytes32) {
        return keccak256(bytes(id));
    }
}
