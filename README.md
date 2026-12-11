# evm-contract-sequencer

[![CI](https://github.com/Julius278/evm-contract-sequencer/actions/workflows/ci.yml/badge.svg)](https://github.com/Julius278/evm-contract-sequencer/actions/workflows/ci.yml)

Generic **on-chain sequencer** for smart contracts that implement a state machine. The sequencer reads
the state of a product contract via `staticcall` (e.g. `processState()`) and returns, for a given
caller, an **XML document that is rendered on chain**:

- the complete lifecycle (all states, current state),
- the **status** (`ACTION_AVAILABLE`, `WAITING_FOR_OTHER_PARTY`, `WAITING_FOR_CONDITION`, `FINAL`),
- **the next step** (first executable, non-optional step),
- **all possible steps** with role check, guards (value read, comparison, satisfied or not) and
  **suggested parameter values** read from the product (long values such as product terms only as reference;
  values the user must not change marked `readonly="true"`).

The business options are defined **by the contracts only**. Backend and frontend have no product
knowledge: the backend passes the XML through, the frontend displays it.

**Beyond the state machine: dynamic frontend rendering.** The XML describes everything a user interface
needs to build itself at runtime: lifecycle timeline, status, the actions the current user may take,
input fields with types, descriptions, suggested values and required flags, the conditions that still
block a step, and optional API calls (`seq:api`). A single generic frontend can therefore render forms and
actions for any product without product-specific UI code, and it changes with the workflow definition,
not with a frontend release.

**Extension of [ERC-8100](https://eips.ethereum.org/EIPS/eip-8100) (Representable Contract State).**
ERC-8100 defines how a contract's current *state* is represented as XML, with bindings such as
`evmstate:call="notional()(uint256)"` in the namespace `urn:evm:state:1.0`. This project uses the same
notation and namespace for every read (states, roles, guards, parameter values) and adds what ERC-8100
leaves out: the *actions*, i.e. lifecycle, possible and next steps, roles, conditions and the transactions
to send, including steps on other contracts (`evmstate:callee`). It is not part of the ERC itself; the
attributes it adds (`evmstate:callee`) do not collide with those ERC-8100 defines.

**Integrate it into your application:** see [docs/INTEGRATION.md](docs/INTEGRATION.md). It covers the Maven
dependency, deployment, and the AI skill that helps any AI assistant write the workflow XML for your contract.

## Modules

| Module | Artifact | Reusable | Content |
|---|---|---|---|
| [`sequencer-contracts`](sequencer-contracts) | Maven `evm-contract-sequencer-contracts`, npm `evm-contract-sequencer` | yes | `IContractSequencer`, `ContractSequencer`, `SequencerXmlRenderer`, `ISequencerXmlRenderer`, `ISequencerReference`, `ISequencerRegistry`, `SequencerRegistry` (Solidity) and their canonical artifacts (`artifacts/*.json`); web3j wrappers; Java `SequencerDeployer` / `WorkflowXmlParser` / `WorkflowPublisher`; JS `loadWorkflow` / `publishWorkflow` / `deployArtifact`; CLI `sequencer-validate-workflow` |
| [`sequencer-spring-boot-starter`](sequencer-spring-boot-starter) | Maven `evm-contract-sequencer-spring-boot-starter` | yes | auto-configuration: REST endpoints `/api/contracts/{product}/steps`, `/sequencer`, `/api/registries/{registry}/sequencer-of/{target}`, `/api/calldata`; `SequencerClient` |
| [`sequencer-demo`](sequencer-demo) | not published | example | SmartBond (ERC-6123 / `ISDC`) product, factory, settlement token; workflow XMLs; demo wallet endpoints; frontend; Hardhat tests and deployment scripts |
| [`skills/sequencer-workflow-xml`](skills/sequencer-workflow-xml) | AI skill (plain Markdown, usable with any AI assistant, e.g. as Claude Code skill) | yes | instructions to generate and validate the workflow XML for a Solidity state-machine contract |

## Architecture

```
 Frontend ── GET /api/contracts/{product}/steps?caller= ──▶ Backend (Spring Boot + starter)
    ▲                                                          │ 1. product.sequencer()
    │  XML (unchanged)                                         │ 2. sequencer.evaluateXml(product, caller)
    └──────────────────────────────────────────────────────────┘
                                                               ▼
  ┌──────────────────┐ sequencer() ┌──────────────────┐ evaluate/describe ┌──────────────────────┐
  │ Product          │────────────▶│ Factory          │                   │ SequencerXmlRenderer │
  │ (e.g. SmartBond) │             │ setSequencer()   │                   │ (replaceable)        │
  │ state + views    │             └────────┬─────────┘                   └──────────▲───────────┘
  └────────▲─────────┘                      │ sequencer()                            │ render
           │ staticcall (state, roles,      ▼                                        │
           │ guards, parameter sources) ┌───────────────────────────────────────────┴───┐
           └────────────────────────────│ ContractSequencer (deployed once)             │
                                        │ workflows · codehash / address binding        │
                                        └───────────────────────────────────────────────┘
```

- **Finding the sequencer of a product:**
  - **Product reference:** the product implements `ISequencerReference.sequencer()`. The SmartBond forwards to
    its factory, so `factory.setSequencer()` switches all bonds at once.
  - **Registry:** a separate `ISequencerRegistry` answers `sequencerOf(product)`, with no sequencer code in
    products or factories.
- **ContractSequencer** (`IContractSequencer`): deployed once, independent of product code and contract
  size. Workflows are bound by codehash (all clones of a factory) or by address (`bindContract`, e.g. an
  existing SDC).
- **SequencerXmlRenderer:** renders the XML on chain. It is a separate contract, so the sequencer stays
  below the EIP-170 limit, and it can be replaced via `setXmlRenderer`. It writes into one growing memory
  buffer (gas grows linearly with the size of the XML, not quadratically as with repeated `string.concat`)
  and searches for characters to escape a whole 32-byte word at a time.
- **Backend:** passes the XML through unchanged. The only generic parts are encoding calldata from
  `transact` + arguments and resolving references (`{"evmstate:call": …}`) on the product.
- **Frontend:** parses the XML in the browser and shows the lifecycle, status, next step and all steps.

### Sequence

![Sequence diagram: setup, asking for the steps, executing a step](docs/images/sequencer-flow.png)

Source: [`docs/diagrams/sequencer-flow.puml`](docs/diagrams/sequencer-flow.puml) (PlantUML; render with
`java -jar plantuml.jar -tpng -o ../images docs/diagrams/sequencer-flow.puml`).

## Workflow definition

A workflow XML maps a contract to states, roles, steps, guards and parameter sources. Reads use the
`evmstate:call` notation of the ERC-8100 product term templates:

```xml
<wf:workflow xmlns:wf="urn:evm-contract-sequencer:workflow:1.0" xmlns:evmstate="urn:evm:state:1.0"
             id="smart-bond" name="Smart Bond (ERC-6123)">
    <wf:state evmstate:call="processState()(uint8)">
        <wf:value index="0" name="NotIssued"/> … <wf:value index="4" name="Matured" final="true"/>
    </wf:state>
    <wf:roles>
        <wf:role name="confirmer" evmstate:call="pendingConfirmationsFor(address)(uint256)" arg="$caller" op="gt" value="0"/>
    </wf:roles>
    <wf:steps>
        <wf:step id="confirmSubscription" from="IssuancePhase" to="IssuancePhase" roles="confirmer"
                 transact="confirmTrade(address,string,int256,int256,string)">
            <wf:param type="address" name="withParty" evmstate:call="confirmationWithParty(address)(address)" arg="$caller"/>
            <wf:param type="string" name="tradeData" evmstate:call="securityData()(string)" reference="true"/>
            …
            <wf:guard evmstate:call="pendingTradeCount()(uint256)" op="gt" value="0" description="Subscription waiting for confirmation"/>
        </wf:step>
    </wf:steps>
</wf:workflow>
```

The definition is published with as few transactions as possible, usually **one** (`defineWorkflow`,
complete workflow). The publishers estimate the gas first and split large workflows automatically
(`addSteps`), so they cannot run out of gas.

Steps can be sent to **another contract** than the product, e.g. an external payment contract for delivery
versus payment: `evmstate:callee="paymentContract()(address)"` on the step, `on="callee"` for guards and
parameters read there, and arguments read on the product (`arg="currentTransferId()(uint256)"`). The result
names the contract of every step (`<seq:step callee="0x…">`).

A step can additionally offer an **API endpoint** (`<wf:api method url>` with its own parameters), e.g. an
issuer's onboarding API. It appears as `<seq:api>` in the XML and is called by the frontend.

Published workflows can be changed by the sequencer owner: the API endpoint of a single step with `setStepApi`
(e.g. an additional required parameter), everything else by publishing the workflow XML again. The current API
endpoint of a step, the workflow description and its version are read with views (`getStepApi`,
`describeWorkflow`, `workflowVersion`); no event logs are needed. The demo has an admin UI for this (`admin.html`).

Full format: [`skills/sequencer-workflow-xml/references/workflow-format.md`](skills/sequencer-workflow-xml/references/workflow-format.md).
Examples: [`sequencer-demo/workflows`](sequencer-demo/workflows).

## Sequencer interface (Solidity, excerpt of `IContractSequencer`)

```solidity
function evaluateXml(address target, address caller) external view returns (string memory);                    // all steps
function evaluateXml(address target, address caller, bool onlyEnabled) external view returns (string memory);  // optionally filtered
function evaluate(address target, address caller) external view returns (SequencerResult memory);
function nextStep(address target, address caller) external view returns (bool found, StepResult memory);
function describe(address target) external view returns (string id, string name, string stateCall,
    string[] stateNames, uint256 finalStateMask, string[] roleNames, string[] stepIds);
// ISequencerReference (product, factory):
function sequencer() external view returns (address);
```

`caller = address(0)` means: no role check (`checked="false"`).

## REST API (starter)

| Method | Path | Content |
|---|---|---|
| GET | `/api/contracts/{product}/steps?caller=&onlyEnabled=&registry=&sequencer=` | XML from `sequencer.evaluateXml`, unchanged. `sequencer=` asks that sequencer directly (e.g. obtained from a registry via the factory); `sequencer` together with `registry` is rejected (400). `onlyEnabled=true` leaves out steps the caller cannot execute right now. |
| GET | `/api/contracts/{product}/sequencer` | sequencer of the product (optional `?registry=0x…`) |
| GET | `/api/registries/{registry}/sequencer-of/{target}` | sequencer an `ISequencerRegistry` names for the target |
| POST | `/api/calldata` | `{to, transact, args}` → `{data}` for the wallet; reference arguments are read from `to`. Off by default (security): `sequencer.api.calldata-enabled=true` to register it, or implement your own endpoint with the `TransactionEncoder` bean |

Demo module only: `GET /api/demo/accounts`, `/api/demo/deployment`, `/api/demo/time`,
`POST /api/demo/transactions` (signs with development keys), `POST /api/demo/advance-time?seconds=`, and the simulated onboarding API `POST /api/demo/onboarding/{target}/investors/{investor}/subscription-requests`.

## Build and tests

Prerequisites: Java 21, Maven, Node.js/npm. Built with Spring Boot 4.2 and web3j 6.1.

```bash
mvn install                                   # all modules (the demo runs npm install itself)
cd sequencer-demo
npm test                                      # Hardhat: product, sequencer, XML rendering, contract sizes
npm run node                                  # local chain (separate terminal)
npm run deploy:demo                           # deployment -> sequencer-demo/target/demo-deployment.json
cd .. && SEQUENCER_IT_RPC_URL=http://127.0.0.1:8545 mvn test   # + integration tests against the chain
```

**CI** ([`.github/workflows/ci.yml`](.github/workflows/ci.yml)) runs on every push to `main` and `feature/**`
and on pull requests:
- **Hardhat job:** workflow XML validation, compilation with the EIP-170 size check, all Hardhat tests.
- **Maven job:** starts a Hardhat chain, deploys the demo system, then builds all modules with all unit
  and integration tests, and checks the runtime dependencies an application gets with the published artifacts
  against [osv.dev](https://osv.dev) (`.github/scripts/osv-check.py`; accepted advisories with reason in
  `.github/osv-ignore.txt`).
- **Contracts job:** canonical artifacts up to date, and `npm audit --omit=dev` for the npm package.

**One bytecode for all channels.** The sequencer contracts (`ContractSequencer`, `SequencerXmlRenderer`,
`SequencerRegistry`) are compiled in one place only, with fixed settings: solc 0.8.28, optimizer 200 runs,
**`viaIR`** and EVM **`paris`** (`sequencer-contracts/hardhat.config.js`). The result is committed as
`sequencer-contracts/artifacts/*.json` (ABI, bytecode, compiler settings):

```bash
cd sequencer-contracts && npm install && npm run build:artifacts   # after every change of contracts/*.sol
```

- **Maven** generates the web3j wrappers from these files (`web3j-maven-plugin` with `abiSourceFiles`) and
  compiles no Solidity for `sequencer-contracts`. The Java `SequencerDeployer` deploys exactly this bytecode.
- **npm** ships them (`artifacts/`, `deployArtifact`), the **demo** and the Hardhat tests deploy them.
- **CI** (job "Canonical contract artifacts") compiles again and fails if `artifacts/` is not up to date.
- `viaIR` makes the sequencer about a third smaller and cheaper than the legacy code generator; `paris` avoids
  `PUSH0`/`MCOPY`, so the contracts also run on chains without the Shanghai / Cancun upgrades.

The demo product contracts are still built by Maven like in [eth-web3j-java](https://github.com/Julius278/eth-web3j-java):
the sources are copied to `target/contracts`, the pragma is widened, and `web3j-maven-plugin` compiles them and
generates the wrappers.

The integration tests use the second demo bond in its initial state and walk the first bond through
its lifecycle. Run `npm run deploy:demo` before running them again (not `mvn clean`, which deletes the
deployment file).

**Contract size check (EIP-170 / EIP-3860)**
- `npm run build:artifacts` / `check:artifacts` fail if a sequencer contract exceeds 24,576 bytes.
- `hardhat-contract-sizer` with `strict: true` fails the compilation of the demo contracts if one exceeds it.
- `test/ContractSize.test.js` checks the artifacts and the deployed code, including the clones, and that the
  deployed sequencer is exactly the canonical artifact.
- The `ContractSizeTest` classes check the code in the Maven wrappers.
- The integration test checks the deployed code via `eth_getCode`.

Current sizes:

| Contract | Size |
|---|---|
| ContractSequencer | 15.9 KiB (viaIR; 23.6 KiB with the legacy code generator) |
| SequencerXmlRenderer | 15.2 KiB |
| SmartBond | 14.6 KiB |
| SequencerRegistry | 1.3 KiB |
| Factory | 2.1 KiB |
| Token | 4.0 KiB |

## Demo

```bash
cd sequencer-demo
npm run node
npm run deploy:demo
mvn spring-boot:run -Dspring-boot.run.profiles=demo
# http://localhost:8080 → choose a demo product → choose "Ask as" → execute steps
# http://localhost:8080/admin.html → edit the API endpoint of a step, publish a complete workflow XML
```

The demo profile uses the publicly known Hardhat development keys (operator, issuer, investorA,
investorB). Never use them on a real network.

## Origin of the contracts

| File | Origin |
|---|---|
| `sequencer-demo/contracts/ISDC.sol`, `IERC20Settlement.sol` | unchanged from [finmath-smart-financial-contracts](https://github.com/finmath/smart-financial-contracts/tree/main/solidity/derivatives/contracts/sdc) (CC0-1.0) |
| `sequencer-demo/contracts/SmartBond.sol` | based on `SmartBondContract.sol` from the same repository, changes listed in the header comment |
| `sequencer-demo/contracts/SettlementToken.sol` | own implementation of `IERC20Settlement`, modelled after `ERC20Settlement.sol` |
| `sequencer-contracts/contracts/*.sol` (incl. `SequencerRegistry.sol`), `sequencer-demo/contracts/SmartBondFactory.sol` | own implementation; ownership via OpenZeppelin `Ownable2Step` (MIT); the interfaces `I*.sol` are CC0-1.0 |
| `sequencer-contracts/vendor/@openzeppelin/contracts/**` | unchanged copy of `Ownable.sol`, `Ownable2Step.sol`, `Context.sol` from `@openzeppelin/contracts` 5.1.0 (MIT) for the Maven build; npm / Hardhat builds use their own `@openzeppelin/contracts` |

## Changelog

See [CHANGELOG.md](CHANGELOG.md). Add entries under `[Unreleased]` with each change; "Prepare release" turns the
section into the release section.

## License

- Apache License 2.0 ([`LICENSE`](LICENSE)) for the Java, JavaScript and Solidity code, the skill and the docs.
- **CC0-1.0** ([`LICENSES/CC0-1.0.txt`](LICENSES/CC0-1.0.txt)) for the Solidity interfaces `IContractSequencer`,
  `ISequencerXmlRenderer`, `ISequencerReference` and `ISequencerRegistry`, so that anybody can implement them and
  they can be taken over into an ERC unchanged.
- Copied third-party files keep their license (see "Origin of the contracts"); the SPDX header of each
  Solidity file is authoritative.

## Releasing

Releases publish `evm-contract-sequencer-parent`, `evm-contract-sequencer-contracts` and
`evm-contract-sequencer-spring-boot-starter` to Maven Central under `io.github.julius278`.

**Usual way: Actions → "Prepare release" → Run workflow (on `main`)** (`.github/workflows/prepare-release.yml`):
1. runs the complete CI on `main`;
2. commits the release version (default: the current version without `-SNAPSHOT`, e.g. `0.1.0`) and tags it `v0.1.0`;
   in the same commit, the `[Unreleased]` section of `CHANGELOG.md` becomes `[0.1.0] - <date>` with compare links
   (`.github/scripts/changelog-release.py`; an empty section only gives a warning);
3. commits the next development version (default: next minor, e.g. `0.2.0-SNAPSHOT`);
4. pushes both commits and the tag to `main` in one atomic push (fails without changes if `main` moved meanwhile);
5. starts the "Release" workflow on the tag.

Both versions can be overridden as inputs (e.g. `1.0.0` and `1.1.0-SNAPSHOT`, or a patch release `0.1.1`).

**Release workflow** (`.github/workflows/release.yml`), also started by pushing a tag yourself
(`git tag v0.1.0 && git push origin v0.1.0`):
- The version comes from the tag; it runs on version tags only.
- The complete CI (Hardhat and Maven with integration tests) runs first; only then the publish job starts.
- The publish job uses the GitHub environment `maven-central` (secrets `CENTRAL_TOKEN_USERNAME`,
  `CENTRAL_TOKEN_PASSWORD`, `GPG_PRIVATE_KEY`, `GPG_PASSPHRASE`; deployments only from `v*` tags).
- It builds sources and javadoc jars, signs everything with GPG and uploads via the Central Portal
  (`mvn -P release deploy`). A version on Maven Central cannot be changed or deleted.
- Afterwards it creates a GitHub release of the tag with the `CHANGELOG.md` section of the version and the Maven
  coordinates as notes (`.github/scripts/changelog-notes.py`); a re-run updates the notes.

## Security

- **A sequencer response does not prove that a contract is genuine.** Codehash bindings match every contract
  with the same code, including clones that somebody else created and initialized. Frontends check the origin
  separately (e.g. `factory.isBond(address)`, a registry assignment or a backend allowlist) before showing an
  address as a product or letting users sign against it. Details: [docs/INTEGRATION.md](docs/INTEGRATION.md#9-security-notes).
- Steps with `evmstate:callee` are sent to an address the product returns; the same origin check applies.
- Sequencer, registry and factory use OpenZeppelin `Ownable2Step`: a new owner has to accept the ownership,
  and `renounceOwnership()` is disabled.
  Use a multisig or timelock as owner in production.

## Limitations

- Guards compare one 32-byte value with a constant, the caller or the block timestamp. Comparing two
  views is not possible; the product provides a view for that instead (e.g. `remainingVolume()`).
- Parameter-dependent conditions (e.g. subscription amount ≤ remaining volume) are checked by the
  product contract when it is called.
- Reads take at most one argument (`$caller`, `$self`, a constant or an argument-free view on the product).
  Views with two inputs (e.g. `stateOf(callback, id)`), tuple results and chains of contracts
  (`paymentContract().cashToken()`) are not supported.
- Products without `sequencer()` (e.g. the SDC) need the configured `sequencer.sequencer-address`.
- The XML is produced via `eth_call` and therefore costs no gas, but it is subject to the node's gas
  limit for `eth_call` (geth default 50 M). The demo workflow needs about 1.3 to 1.6 M gas, most of it for
  `evaluate` (the reads on the product), not for the rendering.
