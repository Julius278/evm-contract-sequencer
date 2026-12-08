---
name: sequencer-workflow-xml
description: Generates the workflow XML definition for the evm-contract-sequencer (ContractSequencer) from a Solidity state-machine contract - states, roles, steps, guards and parameter sources - validates it, and lists the views the contract still needs. Use when asked to make a smart contract "sequencer-ready", to create or extend a workflow XML for the ContractSequencer, or to map a contract lifecycle to possible next steps.
---

# Workflow XML for the ContractSequencer

The ContractSequencer evaluates a state-machine contract (the *product*) on chain: it reads the product's
state and views via `staticcall` and returns the possible and the next steps. What it evaluates is a
**workflow definition** written in XML. This skill derives that XML from the product's Solidity code.

Read `references/workflow-format.md` (complete format and rules) before writing XML, and use
`references/example-smart-bond-workflow.xml` as the model for style and comments
(`references/example-dvp-bond-workflow.xml` for steps on another contract, e.g. an external payment contract).

## Input

The Solidity source of the product contract (and of its base contracts and interfaces). If the user
only names the contract, find the file. If an ABI or a Hardhat artifact exists, use it for validation.

## Procedure

1. **Find the state machine.**
   - Find the enum that holds the lifecycle and the state variable of that enum type.
   - Find a view that returns it: a public state variable such as `processState()(uint8)`, or a getter
     such as `getTradeState()(uint8)`. Enums are returned as `uint8`.
   - No such view: this is a gap (step 10). Do not invent one in the XML without listing it.
   - States are the enum members in declaration order (`index` 0..n-1).
   - A state is `final="true"` when no function can leave it (no transition out, e.g. Matured, Terminated).

2. **Collect the steps.** Every external/public non-view function that changes the state machine or is a
   user action is a candidate. For each, read the modifiers, `require`s and `if/revert` branches:
   - `from`: the states in which the call can succeed (`require(state == X)`, `onlyWhenX`, `inState(X)`).
     Several states → space separated.
   - `to`: the state it moves to. For calls that keep the state, `to` = the same state.
   - `transact`: the canonical signature, `name(type,...)` with canonical ABI types (`uint256`, not `uint`;
     `int256`; structs as tuples are not supported by the encoder).
   - If one function means different business actions depending on the state, define **one step per
     meaning**, each with its own `id` and `label` and the same `transact`. Example: ERC-6123
     `initiateSettlement()` = "Pay coupon" in Issued and "Redeem" in RedemptionPhase.
   - Mark side actions that are possible but never "the next thing to do" as `optional="true"`, for
     example cancel, transfer or secondary trades.
   - Order the steps: document order is the priority, and the next step is the first enabled non-optional one.
     Put the main lifecycle actions before the alternatives (e.g. confirm before incept, pay before default).

3. **Roles** (who may call). Translate access checks into conditions on the caller (`$caller`):
   - `msg.sender == issuer` → `<wf:role name="issuer" evmstate:call="issuer()(address)" op="eq" value="$caller"/>`
   - `msg.sender != issuer` → `op="neq"`
   - "holds something" → `evmstate:call="balanceOf(address)(uint256)" arg="$caller" op="gt" value="0"`
   - The role needs a getter. If the address is `internal`/`private` (e.g. `party1` in SDC.sol), the role
     cannot be checked: leave the step without `roles` and note it as a gap.
   - Several roles on one step = any of them (`roles="issuer confirmer"`). No `roles` = anybody.

4. **Guards** (when a step is possible). Translate the remaining `require`s into
   `<view> <op> <value>`:
   - Time: `require(block.timestamp >= couponDate)` → `evmstate:call="nextPaymentDate()(uint256)" op="lte" value="$now"`
   - Counters and amounts: `op="gt" value="0"`, booleans: `op="eq" value="true"`.
   - The view must return **one 32-byte value** (uint, bool, address, bytes32, enum). It may take no
     argument, `$caller` or a numeric constant (`arg`).
   - A guard compares with one constant, the caller or the block time. Conditions between two values
     (e.g. `total + x <= volume`) need a product view that computes them (`remainingVolume()`,
     `issuerFunded()`). Propose that view as a gap.
   - Conditions that depend on the user's input (amount ≤ remaining) stay in the contract and are not guards.
   - Each guard gets a short `description` that a user understands ("Coupon date reached").

5. **Parameters.** One `<wf:param type name description/>` per input of `transact`, in order and with
   exactly the ABI types. Add the source of a suggested value where the contract can provide it:
   - read on the product: `evmstate:call="issuer()(address)"`, with `arg="$caller"` for caller-specific
     values (e.g. the arguments of a pending trade the caller has to confirm);
     the return type must equal the parameter type;
   - constant: `value="subscription"`;
   - **reference only**: `reference="true"` for values that must never travel as text through backend and
     frontend, such as product terms, legal documents, trade data, or any string that can be long.
     The read must take no argument. The client sends `{"evmstate:call": "..."}` and the value is
     read from the product when the transaction is encoded.
   - No source = user input; say in `description` what to enter (sign conventions, units).
   - **`readonly="true"`** on suggested values the user must not change, because the contract accepts only
     exactly this value: the arguments of a pending trade that a confirmation repeats, identifiers
     (`tradeId()`, `currentTransferId()`), counterparties fixed by the product (`issuer()`), fixed constants,
     `$self`. Leave values editable that are only a proposal (amounts the user chooses). Same for `wf:api`
     parameters. It needs a source (read or `value`); it is a UI hint, the contract must still validate.

6. **Other contracts (optional).** Check whether the product depends on other contracts for some steps,
   e.g. an external payment contract for delivery versus payment, an escrow or an asset token. Signs:
   immutable or stored addresses such as `paymentContract`, callbacks (`onPaid`, `transferWithKey`,
   `onInceptionCompleted`), `require(msg.sender == paymentContract)`, interfaces of other contracts.
   - Steps users send to that contract go into the same workflow with
     `evmstate:callee="paymentContract()(address)"`; their guards and suggested values read there with
     `on="callee"`. Arguments can be reads on the product (`arg="currentTransferId()(uint256)"`), the
     product address is `$self`. See "Steps on another contract" in `references/workflow-format.md`.
   - Read the other contract's source as well (ask for it if it is not available). Its functions decide
     `transact`, the parameters and the guards of these steps.
   - Steps done by an operator, oracle or the other contract itself (completion, settlement, key release)
     get no step.
   - **Ask the user** (bundled, before writing these steps) when:
     - the product has no public getter for the other contract's address (`evmstate:callee` needs one);
     - the id the other contract uses for this product (transfer, payment or settlement id) has no
       argument-free getter on the product;
     - a needed view of the other contract takes two or more inputs (e.g. `stateOf(callback, id)`),
       returns a tuple (e.g. `dvpPaymentContext()`), or needs an index the product does not expose
       (e.g. the due coupon) - the sequencer cannot express these reads;
     - the product has several state variables (agreement, position, lock state): which one is the
       workflow state; the others become guards;
     - it is unclear who sends a step (participant, operator) or whether a step is needed at all.
     Offer the options: add a getter to the product (if its code may change), use another existing view,
     or leave the step out / make it user input.

7. **API endpoints (optional).** If the business process also offers an HTTP API for a step (e.g. an
   onboarding, booking or approval system), add `<wf:api method url description>` with its own `wf:param`
   list. Its parameters may differ from the transaction parameters; mark mandatory ones with `required="true"`.
   Only add it when the user names such an API or it is documented next to the contract; never invent URLs.
   An API endpoint can later be replaced on its own (`setStepApi`), without republishing the workflow.

8. **Write the XML.**
   - File name: `<id>-workflow.xml`.
   - Start with a header comment naming the contract (file, version or commit if known).
   - `id` is lower-case-with-dashes, `name` is human readable, labels are short imperative phrases.
   - Follow `references/workflow-format.md` exactly. Do not invent elements or attributes.

9. **Validate.** Run the validator if the npm package `evm-contract-sequencer` is available:
   ```bash
   npx sequencer-validate-workflow path/to/<id>-workflow.xml --abi path/to/artifact-or-abi.json
   ```
   - Without `--abi` it checks the format; with `--abi` it also checks every read and `transact` against
     the contract ABI. Steps with `evmstate:callee` are checked with `--callee-abi <abi.json>` of the other
     contract (reads with `on="callee"` and their `transact`); with several callee contracts once per
     callee: `--callee-abi "paymentContract()(address)=<abi.json>"`.
   - In a Java project: `WorkflowXmlParser.parse(Path)` from `evm-contract-sequencer-contracts` applies
     the same format rules.
   - Fix every error. Check every "non-final states without steps" note: it is either a transient state
     (document it in a comment) or a missing step.

10. **Report to the user**, briefly:
   - Mapping table: state → steps (role, guards).
   - **Gaps:** views or getters the contract needs for a complete workflow, each as a ready-to-paste
     Solidity snippet, plus a sentence on why it is needed. Typical gaps:
     - a state getter;
     - getters for role addresses;
     - single-value views for compound conditions (`remainingVolume()`);
     - caller-specific views for suggested arguments (`confirmationPaymentAmount(address)`);
     - `sequencer()` via `ISequencerReference`, so that clients can ask the product for its sequencer.
   - **Assumptions:** anything you inferred and could not verify (e.g. which role a function is meant
     for). When the business meaning is unclear (who should act, whether a step is optional), ask the
     user instead of guessing.

## Rules

- **Only real functions.** Never reference functions that do not exist in the contract. If a view is
  missing, write the XML for the views that exist and list the missing one as a gap. Alternatively,
  ask whether to add it to the contract first.
- **Copied code.** If you change or add Solidity code, follow the project's conventions. If you copy code
  from elsewhere, add a provenance comment.
- **No business logic outside the definition.** The XML is the only place that maps the contract to steps.
  Do not propose backend or frontend code that interprets the product.
- **Limits** of the sequencer to keep in mind:
  - at most 256 states and 256 roles;
  - unsigned comparisons in guards (no negative constants in guards);
  - reads for roles and guards return one 32-byte value;
  - at most one argument per read; argument reads are argument-free views on the product;
  - one `evmstate:callee` per step, read on the product (no chains such as `paymentContract().cashToken()`);
  - references are argument-free reads.
