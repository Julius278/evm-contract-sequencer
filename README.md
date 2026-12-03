# evm-contract-sequencer

Generic **on-chain sequencer** for smart contracts that implement a state machine. The sequencer reads
the state of a product contract via `staticcall` (e.g. `processState()`) and returns, for a given
caller, an **XML document that is rendered on chain**:

- the complete lifecycle (all states, current state),
- the **status** (`ACTION_AVAILABLE`, `WAITING_FOR_OTHER_PARTY`, `WAITING_FOR_CONDITION`, `FINAL`),
- **the next step** (first executable, non-optional step),
- **all possible steps** with role check, guards (value read, comparison, satisfied or not) and
  **suggested parameter values** read from the product.

The business options are defined **by the contracts only**. Backend and frontend have no product
knowledge: the backend passes the XML through, the frontend displays it.

The example product is a **SmartBond implementing ERC-6123 (`ISDC`)**, created by a factory as an
EIP-1167 clone. The workflow definition for the **SDC** (`SDC.sol` / `SDCOwnBalance.sol` from
finmath-smart-derivative-contract) shows that an existing contract can be sequenced without changes.

## Architecture

```
 Frontend ── GET /api/contracts/{product}/steps?caller= ──▶ Backend (Spring Boot, web3j)
    ▲                                                          │ 1. product.sequencer()
    │  XML (unchanged)                                         │ 2. sequencer.evaluateXml(product, caller)
    └──────────────────────────────────────────────────────────┘
                                                               ▼
  ┌──────────────────┐ sequencer() ┌──────────────────┐ evaluate/describe ┌──────────────────────┐
  │ SmartBond (ISDC) │────────────▶│ SmartBondFactory │                   │ SequencerXmlRenderer │
  │ processState(),  │             │ setSequencer()   │                   │ (replaceable)        │
  │ views            │             └────────┬─────────┘                   └──────────▲───────────┘
  └────────▲─────────┘                      │ sequencer()                            │ render
           │ staticcall (state, roles,      ▼                                        │
           │ guards, parameter sources) ┌───────────────────────────────────────────┴───┐
           └────────────────────────────│ ContractSequencer (deployed once)             │
                                        │ workflows: smart-bond, sdc · codehash binding │
                                        └───────────────────────────────────────────────┘
```

- **Product:** `SmartBond.sequencer()` returns the sequencer currently referenced by its factory.
  A change via `factory.setSequencer()` applies to all bonds immediately.
- **ContractSequencer:** deployed once, independent of product code and contract size. Workflows are
  bound by codehash (all clones of a factory) or by address (`bindContract`, e.g. an SDC).
- **SequencerXmlRenderer:** renders the XML on chain (`sequencer.evaluateXml`). It is a separate
  contract so that the sequencer stays below the EIP-170 limit, and it can be replaced via `setXmlRenderer`.
- **Backend:** passes the XML through unchanged. The only generic parts are encoding calldata from
  `transact` + arguments and, in the demo profile, signing with development keys.
- **Frontend:** parses the XML in the browser and shows the lifecycle, status, next step and all steps.

## Workflow definition

`workflows/*.xml` are **deployment data**: `scripts/deploy-demo.js` (via `test/helpers/workflow.js`)
writes them to the sequencer. After that, the sequencer contract is the only source of the workflow.

```xml
<wf:workflow xmlns:wf="urn:evm-contract-sequencer:workflow:1.0" xmlns:evmstate="urn:evm:state:1.0"
             id="smart-bond" name="Smart Bond (ERC-6123)">
    <wf:state evmstate:call="processState()(uint8)">
        <wf:value index="0" name="NotIssued"/> … <wf:value index="4" name="Matured" final="true"/>
    </wf:state>
    <wf:roles>
        <wf:role name="issuer" evmstate:call="issuer()(address)" op="eq" value="$caller"/>
        <wf:role name="confirmer" evmstate:call="pendingConfirmationsFor(address)(uint256)" arg="$caller" op="gt" value="0"/>
    </wf:roles>
    <wf:steps>
        <wf:step id="confirmSubscription" from="IssuancePhase" to="IssuancePhase" roles="confirmer"
                 transact="confirmTrade(address,string,int256,int256,string)">
            <wf:param type="address" name="withParty" description="Party that incepted the trade"
                      evmstate:call="confirmationWithParty(address)(address)" arg="$caller"/>
            …
            <wf:guard evmstate:call="pendingTradeCount()(uint256)" op="gt" value="0" description="Subscription waiting for confirmation"/>
        </wf:step>
    </wf:steps>
</wf:workflow>
```

| Element / attribute | Meaning |
|---|---|
| `wf:state evmstate:call` | view that returns the state (uint/enum) |
| `wf:role` | condition on the caller, e.g. `issuer() == $caller` |
| `wf:step from/to` | state(s) in which the step is offered, and the target state |
| `transact` | function to send. The same ISDC function can be a different business step depending on the state (`initiateSettlement` = coupon or redemption). |
| `optional="true"` | shown, but never proposed as next step (e.g. secondary trade, cancellation) |
| `wf:param` | parameter with description. Suggested value via `evmstate:call` (+ `arg`) from the product, or as constant `value` |
| `wf:param reference="true"` | the value is **never** transferred, only the reference (`evmstate:call` without argument). Example: `tradeData` → `securityData()(string)`. The client sends `{"evmstate:call": "..."}`; the backend reads the value from the product when it encodes the transaction. |
| `wf:guard` | `<evmstate:call> <op> <value>`, `op` ∈ eq/neq/gt/gte/lt/lte, `value` = number, true/false, `$caller`, `$now` |

Roles and guards read views that return exactly one 32-byte value (uint, bool, address, bytes32,
enum); comparisons are unsigned. Parameter sources may return any single ABI value (also `string`,
`int256`).

## Sequencer interface (Solidity)

```solidity
function evaluateXml(address target, address caller) external view returns (string memory); // XML, all steps
function evaluateXml(address target, address caller, bool onlyEnabled) external view returns (string memory); // optionally filtered
function evaluate(address target, address caller) external view returns (SequencerResult memory);
function nextStep(address target, address caller) external view returns (bool found, StepResult memory);
function describe(address target) external view returns (string id, string name, string stateCall,
    string[] stateNames, uint256 finalStateMask, string[] roleNames, string[] stepIds);
// product:
function sequencer() external view returns (address); // SmartBond -> factory.sequencer()
```

`caller = address(0)` means: no role check (`checked="false"`).

## REST API

| Method | Path | Content |
|---|---|---|
| GET | `/api/contracts/{product}/steps?caller=&onlyEnabled=` | XML from `sequencer.evaluateXml`, unchanged. `onlyEnabled=true` leaves out steps the caller cannot execute right now (default `false`: all steps of the state). |
| GET | `/api/contracts/{product}/sequencer` | sequencer of the product |
| POST | `/api/calldata` | `{to, transact, args}` → `{data}` for the wallet; reference arguments are read from `to` |
| GET | `/api/demo/accounts`, `/api/demo/deployment`, `/api/demo/time` | demo profile only |
| POST | `/api/demo/transactions` | `{account, to, transact, args}`: signed with a development key (stands in for the wallet), references as for `/api/calldata` |
| POST | `/api/demo/advance-time?seconds=` | advance the chain time (Hardhat) |

**Which steps are shown?** By default all steps offered in the current state, including blocked ones
(`enabled="false"`, with the role or guard as reason). With `onlyEnabled=true` the renderer filters on
chain to the executable steps. Lifecycle, state, status and next step stay the same; the root element
carries `onlyEnabled="true"`.

Whether a step is allowed is decided by the contract: an invalid call reverts and the backend passes
the revert reason on (HTTP 422).

## Build

Prerequisites: Java 21, Maven, Node.js/npm.

`mvn package` works like in [eth-web3j-java](https://github.com/Julius278/eth-web3j-java):

1. `initialize`: `npm install` (OpenZeppelin, Hardhat)
2. `generate-sources`: copy own contracts and the required OpenZeppelin files to `target/contracts`
3. `process-sources`: widen `pragma solidity ^0.8.20;` to `>=0.8.20 <0.9.0`
4. `generate-resources`: `web3j-maven-plugin` compiles and generates the Java wrappers
5. `process-resources`: add the wrappers as sources

## Tests

```bash
npm test                 # Hardhat: product, sequencer, XML rendering, contract sizes (35 tests)
npm run size             # size report (strict: fails above EIP-170)
mvn test                 # Java unit tests
npm run node             # local chain
npm run deploy:demo      # deployment -> target/demo-deployment.json
SEQUENCER_IT_RPC_URL=http://127.0.0.1:8545 mvn test   # + integration test via the REST API (XML)
```

The integration test consumes the first demo bond. Run `npm run deploy:demo` before running it again
(not `mvn clean`, which deletes the deployment file).

**Contract size check (EIP-170 / EIP-3860)**
- `hardhat-contract-sizer` with `strict: true` fails the compilation if a contract exceeds 24,576 bytes.
- `test/ContractSize.test.js` checks the artifacts and the code actually deployed, including the clones.
- `ContractSizeTest` checks the init code compiled by Maven.
- The integration test checks the deployed code via `eth_getCode`.

Current sizes: sequencer 16.9 KiB, XML renderer 13.0 KiB, SmartBond 14.6 KiB, factory 2.1 KiB,
token 4.0 KiB. The factory creates clones because with the embedded SmartBond init code it would
reach 28.4 KiB.

## Demo

```bash
npm run node
npm run deploy:demo
mvn spring-boot:run -Dspring-boot.run.profiles=demo
# http://localhost:8080 → choose a demo product → choose "Ask as" → execute steps
```

The demo profile uses the publicly known Hardhat development keys (operator, issuer, investorA,
investorB). Never use them on a real network.

## Origin of the contracts

| File | Origin |
|---|---|
| `ISDC.sol`, `IERC20Settlement.sol` | unchanged from [finmath-smart-derivative-contract](https://github.com/Julius278/finmath-smart-derivative-contract/tree/main/solidity/derivatives/contracts/sdc) (CC0-1.0) |
| `SmartBond.sol` | based on `SmartBondContract.sol` from the same repository, changes listed in the header comment |
| `SettlementToken.sol` | own implementation of `IERC20Settlement`, modelled after `ERC20Settlement.sol` |
| `ContractSequencer.sol`, `SequencerXmlRenderer.sol`, `SmartBondFactory.sol` | own implementation |

## Limitations

- Guards compare one 32-byte value with a constant, the caller or the block timestamp. Comparing two
  views is not possible; the product provides a view for that instead (e.g. `remainingVolume()`,
  `issuerFunded()`).
- Parameter-dependent conditions (e.g. subscription amount ≤ remaining volume) are checked by the
  product contract when it is called.
- The SDC has no public getters for `party1`/`party2` and no `sequencer()`. The sequencer cannot check
  the counterparty role there, and the backend uses the configured sequencer (`sequencer.sequencer-address`).
- The XML is produced via `eth_call` and therefore costs no gas, but it is subject to the node's gas
  limit for `eth_call`.
