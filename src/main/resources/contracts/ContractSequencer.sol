// SPDX-License-Identifier: Apache-2.0
pragma solidity ^0.8.20;

/*
 * Origin / provenance:
 *   Own implementation for this repository (no copied code). Conceptually inspired by the state machine
 *   of ERC-6123 / SDC.sol (finmath-smart-derivative-contract) and the evmstate:call notation of the
 *   ERC-8100 product term templates in the same repository.
 */

/// @notice Renders a sequencer result as XML; separate, replaceable contract (see SequencerXmlRenderer.sol).
interface ISequencerXmlRenderer {
    function render(address sequencer, address target, address caller, bool onlyEnabled) external view returns (string memory);
}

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
contract ContractSequencer {

    enum ArgKind { None, Caller, Constant }
    enum Op { Eq, Neq, Gt, Gte, Lt, Lte }
    enum OperandKind { Constant, Caller, Now }
    enum SourceKind { None, Constant, Read }
    enum Status { ActionAvailable, WaitingForOtherParty, WaitingForCondition, Final }

    struct Condition {
        bytes4 selector;          // selector of the view function on the target
        ArgKind argKind;
        uint256 arg;              // used when argKind == Constant
        Op op;
        OperandKind operandKind;
        uint256 operand;          // used when operandKind == Constant
        string call;              // evmstate:call notation, informational
        string description;
    }

    /// @notice Parameter of a step and where its suggested value comes from.
    struct Param {
        string paramType;         // ABI type, e.g. "address", "int256", "string"
        string name;
        string description;
        SourceKind sourceKind;
        bytes4 selector;          // SourceKind.Read: view on the target returning the value
        ArgKind argKind;
        uint256 arg;
        string call;              // evmstate:call notation of the read
        bytes constantValue;      // SourceKind.Constant: ABI-encoded value
        bool byReference;         // SourceKind.Read: only the reference (call) is returned, never the value
    }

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

    struct GuardResult {
        string call;
        string description;
        bool readable;            // false if the staticcall failed
        uint256 actual;
        uint8 op;
        uint8 operandKind;
        uint256 expected;
        bool satisfied;
    }

    struct ParamResult {
        string paramType;
        string name;
        string description;
        string source;            // evmstate:call of the read, "constant" or ""
        bool byReference;         // value is not included; the client resolves source on the target when sending
        bool hasValue;
        bytes value;              // ABI-encoded suggested value (decode with paramType)
    }

    struct StepResult {
        uint256 stepIndex;        // index within the workflow definition
        string id;
        string label;
        string transact;
        ParamResult[] params;
        uint8 toState;
        string toStateName;
        string[] allowedRoles;
        bool optional;
        bool roleChecked;         // false if no caller was given
        bool roleSatisfied;
        bool guardsSatisfied;
        bool enabled;
        GuardResult[] guards;
    }

    struct SequencerResult {
        string workflowId;
        string workflowName;
        address target;
        address caller;
        uint256 timestamp;
        string stateCall;
        uint8 state;
        string stateName;
        bool finalState;
        uint8 status;             // Status enum
        bool hasNextStep;
        uint256 nextStep;         // index into steps: first enabled, non-optional step
        StepResult[] steps;
    }

    event WorkflowDefined(string id);
    event CodehashBound(bytes32 indexed codehash, string workflowId);
    event ContractBound(address indexed target, string workflowId);
    event OwnershipTransferred(address indexed previousOwner, address indexed newOwner);
    event XmlRendererUpdated(address indexed previousRenderer, address indexed newRenderer);

    string public constant VERSION = "1.3.0";

    address public owner;
    address public xmlRenderer;

    mapping(bytes32 => Workflow) private workflows;
    string[] private workflowIds;
    mapping(address => bytes32) private contractWorkflow;
    mapping(bytes32 => bytes32) private codehashWorkflow;

    modifier onlyOwner() {
        require(msg.sender == owner, "Only owner");
        _;
    }

    constructor() {
        owner = msg.sender;
    }

    function transferOwnership(address newOwner) external onlyOwner {
        require(newOwner != address(0), "Owner required");
        emit OwnershipTransferred(owner, newOwner);
        owner = newOwner;
    }

    function setXmlRenderer(address renderer) external onlyOwner {
        emit XmlRendererUpdated(xmlRenderer, renderer);
        xmlRenderer = renderer;
    }

    /*
     * Definition (written piece by piece to avoid copying nested dynamic structs)
     */

    /// @notice Creates a workflow or replaces an existing one with the same id.
    function defineWorkflow(
        string memory id,
        string memory name,
        bytes4 stateSelector,
        string memory stateCall,
        string[] memory stateNames,
        uint256 finalStateMask
    ) external onlyOwner {
        require(stateNames.length > 0 && stateNames.length <= 256, "Invalid state count");
        bytes32 key = _key(id);
        if (workflows[key].exists) {
            delete workflows[key];
        } else {
            workflowIds.push(id);
        }
        Workflow storage wf = workflows[key];
        wf.exists = true;
        wf.id = id;
        wf.name = name;
        wf.stateSelector = stateSelector;
        wf.stateCall = stateCall;
        for (uint256 i = 0; i < stateNames.length; i++) {
            wf.stateNames.push(stateNames[i]);
        }
        wf.finalStateMask = finalStateMask;
        emit WorkflowDefined(id);
    }

    function addRole(string calldata workflowId, string calldata name, Condition calldata condition) external onlyOwner {
        Workflow storage wf = _workflow(_key(workflowId));
        require(wf.roles.length < 256, "Too many roles");
        Role storage role = wf.roles.push();
        role.name = name;
        _store(role.condition, condition);
    }

    function addStep(
        string memory workflowId,
        string memory id,
        string memory label,
        string memory transact,
        uint256 fromStateMask,
        uint8 toState,
        uint256 roleMask,
        bool optional
    ) external onlyOwner returns (uint256) {
        Workflow storage wf = _workflow(_key(workflowId));
        require(toState < wf.stateNames.length, "Unknown target state");
        require(roleMask >> wf.roles.length == 0, "Unknown role");
        Step storage step = wf.steps.push();
        step.id = id;
        step.label = label;
        step.transact = transact;
        step.fromStateMask = fromStateMask;
        step.toState = toState;
        step.roleMask = roleMask;
        step.optional = optional;
        return wf.steps.length - 1;
    }

    function addParam(string calldata workflowId, uint256 stepIndex, Param calldata param) external onlyOwner {
        Workflow storage wf = _workflow(_key(workflowId));
        require(stepIndex < wf.steps.length, "Unknown step");
        Param storage p = wf.steps[stepIndex].params.push();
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
    }

    function addGuard(string calldata workflowId, uint256 stepIndex, Condition calldata condition) external onlyOwner {
        Workflow storage wf = _workflow(_key(workflowId));
        require(stepIndex < wf.steps.length, "Unknown step");
        _store(wf.steps[stepIndex].guards.push(), condition);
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

    /*
     * Lookup
     */

    function workflowCount() external view returns (uint256) {
        return workflowIds.length;
    }

    function workflowIdAt(uint256 index) external view returns (string memory) {
        return workflowIds[index];
    }

    function hasWorkflow(address target) public view returns (bool) {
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
        Workflow storage wf = workflows[_resolved(target)];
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

    function nextStep(address target, address caller) external view returns (bool found, StepResult memory step) {
        SequencerResult memory result = _evaluate(workflows[_resolved(target)], target, caller);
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

        (bool ok, uint256 state) = _read(target, wf.stateSelector, ArgKind.None, 0, caller);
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
            if (!s.optional && s.guardsSatisfied && s.roleChecked && !s.roleSatisfied) {
                otherParty = true;
            }
            j++;
        }
        r.status = uint8(r.finalState ? Status.Final
            : r.hasNextStep ? Status.ActionAvailable
            : otherParty ? Status.WaitingForOtherParty
            : Status.WaitingForCondition);
    }

    function _evaluateStep(Workflow storage wf, uint256 index, address target, address caller) internal view returns (StepResult memory s) {
        Step storage step = wf.steps[index];
        s.stepIndex = index;
        s.id = step.id;
        s.label = step.label;
        s.transact = step.transact;
        s.toState = step.toState;
        s.toStateName = wf.stateNames[step.toState];
        s.optional = step.optional;

        (s.allowedRoles, s.roleSatisfied) = _checkRoles(wf, step.roleMask, target, caller);
        s.roleChecked = caller != address(0);

        s.guards = new GuardResult[](step.guards.length);
        s.guardsSatisfied = true;
        for (uint256 g = 0; g < step.guards.length; g++) {
            s.guards[g] = _check(step.guards[g], target, caller);
            s.guardsSatisfied = s.guardsSatisfied && s.guards[g].satisfied;
        }
        s.enabled = s.guardsSatisfied && (!s.roleChecked || s.roleSatisfied);
        s.params = _evaluateParams(step, target, caller);
    }

    function _evaluateParams(Step storage step, address target, address caller) internal view returns (ParamResult[] memory params) {
        params = new ParamResult[](step.params.length);
        for (uint256 i = 0; i < step.params.length; i++) {
            Param storage p = step.params[i];
            params[i].paramType = p.paramType;
            params[i].name = p.name;
            params[i].description = p.description;
            if (p.sourceKind == SourceKind.Constant) {
                params[i].source = "constant";
                params[i].hasValue = true;
                params[i].value = p.constantValue;
            } else if (p.sourceKind == SourceKind.Read && p.byReference) {
                params[i].source = p.call;
                params[i].byReference = true;
            } else if (p.sourceKind == SourceKind.Read) {
                params[i].source = p.call;
                (bool ok, bytes memory ret) = _readRaw(target, p.selector, p.argKind, p.arg, caller);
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
                satisfied = _check(wf.roles[i].condition, target, caller).satisfied;
            }
        }
    }

    function _check(Condition storage c, address target, address caller) internal view returns (GuardResult memory g) {
        g.call = c.call;
        g.description = c.description;
        g.op = uint8(c.op);
        g.operandKind = uint8(c.operandKind);
        (g.readable, g.actual) = _read(target, c.selector, c.argKind, c.arg, caller);
        if (c.operandKind == OperandKind.Constant) {
            g.expected = c.operand;
        } else if (c.operandKind == OperandKind.Caller) {
            g.expected = uint256(uint160(caller));
        } else {
            g.expected = block.timestamp;
        }
        g.satisfied = g.readable && _compare(g.actual, c.op, g.expected);
    }

    function _read(address target, bytes4 selector, ArgKind argKind, uint256 arg, address caller)
        internal view returns (bool ok, uint256 value)
    {
        bytes memory ret;
        (ok, ret) = _readRaw(target, selector, argKind, arg, caller);
        if (!ok || ret.length < 32) {
            return (false, 0);
        }
        value = abi.decode(ret, (uint256));
    }

    function _readRaw(address target, bytes4 selector, ArgKind argKind, uint256 arg, address caller)
        internal view returns (bool ok, bytes memory ret)
    {
        bytes memory data;
        if (argKind == ArgKind.None) {
            data = abi.encodePacked(selector);
        } else if (argKind == ArgKind.Caller) {
            data = abi.encodeWithSelector(selector, caller);
        } else {
            data = abi.encodeWithSelector(selector, arg);
        }
        (ok, ret) = target.staticcall(data);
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
    }

    function _resolve(address target) internal view returns (bytes32 key) {
        key = contractWorkflow[target];
        if (key == bytes32(0)) {
            key = codehashWorkflow[target.codehash];
        }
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
