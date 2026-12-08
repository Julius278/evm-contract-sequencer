// SPDX-License-Identifier: CC0-1.0
pragma solidity ^0.8.20;

/*
 * Origin / provenance:
 *   Own implementation for this repository (no copied code), extracted from ContractSequencer.sol.
 */

/**
 * @title IContractSequencer - interface of the generic next-step resolver for state-machine contracts
 * @notice Reference this interface to query a sequencer (e.g. from a product, a factory or off-chain tooling).
 * Read side: evaluate / evaluateXml / nextStep / describe. Definition side (owner only): defineWorkflow
 * (complete workflow in one transaction), addSteps and the bindings of contracts to workflows.
 * The interface contains the owner views only; the reference implementation changes the owner with
 * OpenZeppelin Ownable2Step (transferOwnership + acceptOwnership) and has renounceOwnership disabled.
 */
interface IContractSequencer {

    /// @dev Argument of a read: none, the caller, a constant, the product address ($self) or the 32-byte
    /// result of a view without arguments on the product (ProductRead: arg = its selector).
    enum ArgKind { None, Caller, Constant, Self, ProductRead }

    enum Op { Eq, Neq, Gt, Gte, Lt, Lte }

    enum OperandKind { Constant, Caller, Now }

    enum SourceKind { None, Constant, Read, Self }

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
        bool onCallee;            // read on the step's callee (contract the step is sent to) instead of the product
    }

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
        bool required;            // the client must provide a value (transaction parameters always are)
        bool onCallee;            // SourceKind.Read on the step's callee instead of the product
        bool readOnly;            // the client shows the suggested value but must not let the user change it
    }

    /// @notice Role of a workflow definition: a condition on the caller.
    struct RoleInput {
        string name;
        Condition condition;
    }

    /// @notice Step of a workflow definition with its parameters and guards.
    /// @notice Optional API endpoint of a step, offered in addition to the transaction. Its parameters can
    /// differ from those of the transaction (more or fewer). method empty = no API.
    struct ApiInput {
        string method;            // HTTP method, e.g. "POST"
        string url;               // URL template; placeholders {target} and {caller} are filled in by the client
        string description;
        Param[] params;           // same sources as transaction parameters (read, constant, reference)
    }

    struct StepInput {
        string id;
        string label;
        string transact;          // function signature to send, e.g. "subscribe(uint256)"
        uint256 fromStateMask;    // bit i set: step is offered in state i
        uint8 toState;
        uint256 roleMask;         // bit i set: role i (index in WorkflowInput.roles) may execute; 0 = anybody
        bool optional;            // listed but never proposed as next step
        Param[] params;
        Condition[] guards;
        ApiInput api;             // optional API endpoint (method empty = none)
        bytes4 calleeSelector;    // view on the product returning the contract the step is sent to; 0 = the product
        string calleeCall;        // evmstate:call notation of that view, e.g. "paymentContract()(address)"
    }

    /// @notice Complete workflow definition, written with a single defineWorkflow transaction.
    struct WorkflowInput {
        string id;
        string name;
        bytes4 stateSelector;     // selector of the state view on the target
        string stateCall;         // evmstate:call notation of the state view
        string[] stateNames;      // index = state value
        uint256 finalStateMask;   // bit i set: state i is final
        RoleInput[] roles;
        StepInput[] steps;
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
        bool onCallee;
    }

    struct ParamResult {
        string paramType;
        string name;
        string description;
        string source;            // evmstate:call of the read, "constant" or ""
        bool byReference;         // value is not included; the client resolves source on the target when sending
        bool hasValue;
        bytes value;              // ABI-encoded suggested value (decode with paramType)
        bool required;
        bool onCallee;            // source is read on the step's callee (also for references)
        bool readOnly;            // send the suggested value unchanged (e.g. an identifier of the product)
    }

    struct ApiResult {
        string method;            // empty = the step has no API endpoint
        string url;
        string description;
        ParamResult[] params;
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
        ApiResult api;
        address callee;           // contract to send the transaction to (the product unless calleeCall is set);
                                  // address(0) if calleeCall could not be read or returns an address without
                                  // code (the step is then not enabled)
        string calleeCall;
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
    event DefaultWorkflowSet(string workflowId);
    event XmlRendererUpdated(address indexed previousRenderer, address indexed newRenderer);
    event StepApiUpdated(string workflowId, string stepId);

    /*
     * Evaluation
     */

    /// @notice All steps offered in the target's current state, evaluated for the caller
    /// (address(0) = no role check), the status and the index of the next (first enabled, non-optional) step.
    function evaluate(address target, address caller) external view returns (SequencerResult memory);

    /// @notice Evaluation with an explicitly chosen workflow (ignores the binding of the target).
    function evaluateWith(string calldata workflowId, address target, address caller) external view returns (SequencerResult memory);

    /// @notice The result of evaluate() as XML document (evmstate:call style), all steps of the current state.
    function evaluateXml(address target, address caller) external view returns (string memory);

    /// @param onlyEnabled true: only steps the caller can execute now; lifecycle, state, status and next step unchanged
    function evaluateXml(address target, address caller, bool onlyEnabled) external view returns (string memory);

    /// @notice evaluateXml() with an explicitly chosen workflow (ignores the binding of the target, so unbound
    /// targets can be evaluated read-only, e.g. products whose code differs per instance because of immutables).
    function evaluateXmlWith(string calldata workflowId, address target, address caller, bool onlyEnabled) external view returns (string memory);

    function nextStep(address target, address caller) external view returns (bool found, StepResult memory step);

    /// @notice nextStep() with an explicitly chosen workflow (ignores the binding of the target).
    function nextStepWith(string calldata workflowId, address target, address caller) external view returns (bool found, StepResult memory step);

    /// @notice Static description of the workflow bound to the target (e.g. for a lifecycle timeline).
    function describe(address target) external view returns (
        string memory id, string memory name, string memory stateCall, string[] memory stateNames,
        uint256 finalStateMask, string[] memory roleNames, string[] memory stepIds
    );

    /*
     * Lookup
     */

    /// @notice Static description of a workflow by id (e.g. for an admin UI).
    function describeWorkflow(string calldata workflowId) external view returns (
        string memory id, string memory name, string memory stateCall, string[] memory stateNames,
        uint256 finalStateMask, string[] memory roleNames, string[] memory stepIds
    );

    /// @notice Number of definition changes (defineWorkflow, addSteps, setStepApi) and block of the last change.
    function workflowVersion(string calldata workflowId) external view returns (uint256 version, uint256 changedAtBlock);

    /// @notice The complete API endpoint of one step (method empty = none), in the format setStepApi takes,
    /// e.g. to load, edit and write it back in an admin UI.
    function getStepApi(string calldata workflowId, string calldata stepId) external view returns (ApiInput memory);

    function hasWorkflow(address target) external view returns (bool);

    function workflowOf(address target) external view returns (string memory);

    /// @notice Workflow used for targets without a contract or codehash binding (empty = none).
    function defaultWorkflowId() external view returns (string memory);

    function workflowCount() external view returns (uint256);

    function workflowIdAt(uint256 index) external view returns (string memory);

    function xmlRenderer() external view returns (address);

    /// @notice Account that may change definitions and bindings.
    function owner() external view returns (address);

    /// @notice Account nominated by the owner that has not accepted the ownership yet (address(0) = none).
    function pendingOwner() external view returns (address);

    /*
     * Definition (owner only)
     */

    function setXmlRenderer(address renderer) external;

    /// @notice Creates a workflow, or replaces an existing one with the same id, with all states, roles,
    /// steps, parameters and guards in one transaction.
    function defineWorkflow(WorkflowInput calldata workflow) external;

    /// @notice Appends steps to an existing workflow; for definitions too large for one transaction
    /// (define with the first steps, then append the rest).
    function addSteps(string calldata workflowId, StepInput[] calldata steps) external;

    /// @notice Replaces the API endpoint of one step (method, url, description, parameters), e.g. after the
    /// backend endpoint got an additional required parameter. Empty method removes the API endpoint.
    function setStepApi(string calldata workflowId, string calldata stepId, ApiInput calldata api) external;

    /// @notice All contracts with this runtime code follow the workflow (e.g. every clone of a factory).
    function bindCodehash(bytes32 codehash, string calldata workflowId) external;

    /// @notice Explicit binding for a single contract, takes precedence over the codehash binding.
    function bindContract(address target, string calldata workflowId) external;

    /// @notice Workflow for all targets without a contract or codehash binding, e.g. a sequencer serving one
    /// product type whose contracts differ in their runtime code (immutables). Lowest precedence; empty id
    /// removes it. With a default, hasWorkflow is true for every address.
    function setDefaultWorkflow(string calldata workflowId) external;
}
