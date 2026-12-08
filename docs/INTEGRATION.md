# How to integrate the sequencer into your application

This guide shows how to make your own state-machine contract "sequencer-ready", deploy the sequencer,
and get the REST endpoints into a Spring Boot application by adding a Maven dependency.

```
 your product contract ──(views, sequencer())──▶ ContractSequencer ──▶ SequencerXmlRenderer
          ▲                                          ▲   evaluateXml(product, caller)
          │ transactions (wallet)                    │
   your frontend ◀── XML ── your Spring Boot app + evm-contract-sequencer-spring-boot-starter
```

## 1. Artifacts

| Artifact | Coordinates | Contains |
|---|---|---|
| Maven: contracts and tooling | `io.github.julius278:evm-contract-sequencer-contracts` | web3j wrappers `ContractSequencer`, `SequencerXmlRenderer`, `SequencerRegistry` (canonical bytecode) and `IContractSequencer`, `ISequencerXmlRenderer`, `ISequencerReference`, `ISequencerRegistry` (ABI only); `SequencerDeployer`, `WorkflowXmlParser`, `WorkflowPublisher`; the Solidity sources and the canonical artifacts on the classpath under `solidity/` and `solidity/artifacts/` |
| Maven: Spring Boot starter | `io.github.julius278:evm-contract-sequencer-spring-boot-starter` | auto-configuration, REST endpoints, `SequencerClient` (depends on the contracts artifact) |
| npm: contracts and tooling | `evm-contract-sequencer` (directory `sequencer-contracts/`) | `contracts/IContractSequencer.sol`, `ContractSequencer.sol`, `SequencerXmlRenderer.sol`, `ISequencerXmlRenderer.sol`, `ISequencerReference.sol`; canonical artifacts `artifacts/*.json` with `deployArtifact` / `loadArtifact`; `loadWorkflow` / `publishWorkflow` (ethers v6); CLI `sequencer-validate-workflow` |

The Maven artifacts are published to Maven Central (`io.github.julius278`) from version tags
(see "Releasing" in the README). Snapshots of `main` are not published; to use the current state, install
them from a checkout:

```bash
git clone https://github.com/Julius278/evm-contract-sequencer.git
cd evm-contract-sequencer
mvn install -pl sequencer-contracts,sequencer-spring-boot-starter -am   # into the local Maven repository
```

The npm package is not published yet. For npm, reference the directory, e.g. `"evm-contract-sequencer": "file:../evm-contract-sequencer/sequencer-contracts"`.
Add `install-links=true` to your project's `.npmrc` so that the package is installed as a copy, like a
published package.

## 2. Make your contract sequencer-ready

The sequencer only reads your contract. Nothing has to inherit from a sequencer base contract, but the
contract must expose what the workflow refers to:

1. **State view**: a view returning the lifecycle state as one value, e.g. `processState()` returning the enum.
2. **Single-value views** for every condition a user should see:
   - dates, e.g. `nextPaymentDate()`;
   - counters, e.g. `pendingTradeCount()`;
   - flags, e.g. `issuerFunded()`.

   Compound conditions get their own view, e.g. `remainingVolume()`.
3. **Getters for role addresses** (`issuer()`, `owner()`) and caller-specific views where useful
   (`balanceOf(address)`, `pendingConfirmationsFor(address)`).
4. **Optional, recommended:** let clients find the sequencer of a product. Two options, combinable:

   **a) Registry (no change to products or factories):** deploy a `SequencerRegistry` (or your own
   `ISequencerRegistry`) once. It names the sequencer per target, with a default for all:

   ```solidity
   interface ISequencerRegistry {
       function sequencerOf(address target) external view returns (address);
   }
   ```

   The reference implementation `SequencerRegistry.sol` offers:
   - `setDefaultSequencer(sequencer)`: sequencer for all targets,
   - `setSequencer(target, sequencer)`: per-target assignment; `address(0)` resets it to the default,
   - `setSequencers(targets[], sequencer)`: one sequencer for many targets in one transaction.

   Clients ask `registry.sequencerOf(product)`. The factory and the products stay unchanged and do not grow in
   contract size. Deploy it with `npm` (`ethers.deployContract("SequencerRegistry", [sequencer])`) or Java
   (`deployer.deployRegistry(sequencerAddress)`).

   **b) Product reference:** implement `ISequencerReference`, so that the product itself names its sequencer:

   ```solidity
   import "evm-contract-sequencer/contracts/ISequencerReference.sol";

   contract MyProduct is ISequencerReference {
       address public factory;
       function sequencer() external view override returns (address) {
           return ISequencerReference(factory).sequencer(); // or a stored address
       }
   }
   ```

   If the sequencer is referenced by a factory, it can be replaced for all products at once (`setSequencer`).
   See `sequencer-demo/contracts/SmartBondFactory.sol`.

Products without `sequencer()` (e.g. existing contracts) work as well. The backend then uses the configured
registry (`sequencer.registry-address`) or sequencer (`sequencer.sequencer-address`), see section 5.

5. **Products with other contracts (optional):** if some steps are sent to another contract, e.g. an external
   payment contract for delivery versus payment, the product needs:
   - a public getter for that contract's address, e.g. `paymentContract()`;
   - an argument-free getter for the id the other contract uses for this product, e.g. `currentTransferId()`,
     so that the other contract's views can be asked about this product (`paymentStatus(currentTransferId())`).

   The workflow then marks those steps with `evmstate:callee="paymentContract()(address)"`, and their guards
   read on the other contract with `on="callee"`. Example: `sequencer-demo/test/workflows/dvp-bond-workflow.xml`
   (modelled after the FixedRateBond example of finmath smart-financial-contracts). The skill asks for missing
   getters.

## 3. Create the workflow XML with the AI skill

The workflow XML maps your contract to states, roles, steps, guards and parameter sources. The skill
`sequencer-workflow-xml` describes how to derive it from the Solidity source. It is plain Markdown,
not bound to a specific AI tool. Any AI assistant or coding agent that can read files can follow it;
one that can also run commands validates its result itself.

**What the skill consists of** (directory `skills/sequencer-workflow-xml/`):

| File | Content |
|---|---|
| `SKILL.md` | procedure and rules (the instructions for the assistant) |
| `references/workflow-format.md` | complete XML format and validation rules |
| `references/example-smart-bond-workflow.xml` | complete example with comments |

Copy the directory into your project, to any location you like (e.g. `skills/` or `docs/ai/`).

**Use it with any assistant:**
1. Give the assistant the three files as instructions or context, together with your contract.
   Example prompt:
   *"Follow the instructions in `skills/sequencer-workflow-xml/SKILL.md` (with its `references/`) and create
   the sequencer workflow XML for `contracts/MyProduct.sol`."*
2. To make it permanent, reference `SKILL.md` from the instruction or rules file your assistant reads in
   every session (for example an `AGENTS.md` in the repository, or the custom instructions or rules
   feature of your tool).
3. If the assistant cannot run commands, run the validator yourself (below) and give it the output.

**Example: Claude Code.** Claude Code loads skills automatically from `.claude/skills/` of the project or
from `~/.claude/skills/` (all projects); the front matter of `SKILL.md` (name, description) is in its skill
format. Copy or link the directory there:

```bash
mkdir -p .claude/skills && ln -s ../../skills/sequencer-workflow-xml .claude/skills/sequencer-workflow-xml
```

Then call it as `/sequencer-workflow-xml contracts/MyProduct.sol`, or just ask for the workflow XML of the contract.

**Without an assistant**, `SKILL.md` serves as a step-by-step guide for writing the XML by hand.

Whichever way you use it, the procedure is:
1. Find the state machine.
2. Turn modifiers and `require`s into `from` states, roles and guards.
3. Add parameter sources, with references for long values such as product terms.
4. Write `<id>-workflow.xml`.
5. Validate the file.
6. Report **gaps**: views your contract still needs, as Solidity snippets.

**Validate** (also manually, independent of any assistant):

```bash
npx sequencer-validate-workflow workflows/my-product-workflow.xml --abi artifacts/contracts/MyProduct.sol/MyProduct.json
```

In Java projects `WorkflowXmlParser.parse(Path)` from `evm-contract-sequencer-contracts` applies the same
rules. The format is described in `skills/sequencer-workflow-xml/references/workflow-format.md`.

## 4. Deploy the sequencer and publish the workflow

The sequencer is deployed **once** and then serves any number of products and workflows. Deploy the
**canonical bytecode** of the package (`deployArtifact` in JavaScript, `SequencerDeployer` in Java), not your own
compilation of the sources; see section 10 for the chain requirements. The deploying account becomes the owner (only the owner can define workflows and bindings). Ownership uses OpenZeppelin
`Ownable2Step` (also for `SequencerRegistry` and the demo factory): `transferOwnership(newOwner)` only nominates
the new owner, who has to call `acceptOwnership()`. A mistyped address therefore never takes over. Hand the
ownership to a multisig or timelock for production. `renounceOwnership()` is disabled (it reverts): without
an owner all workflows and bindings would be frozen for good.

**Bind your contracts.** Choose one of the two bindings:
- **Codehash**: all contracts with the same runtime code (e.g. EIP-1167 clones of one implementation)
  follow the workflow. One call for all future instances.
- **Contract**: one specific address, e.g. an existing contract. Takes precedence over the codehash.

### Option A: Hardhat / JavaScript (npm package)

```js
const { ethers } = require("hardhat");
const { loadWorkflow, publishWorkflow, deployArtifact } = require("evm-contract-sequencer");

// deploys the canonical bytecode of the package (artifacts/*.json: solc 0.8.28, viaIR, EVM paris),
// the same as the Maven wrappers; no need to compile the sequencer sources in your project
const [owner] = await ethers.getSigners();
const sequencer = await deployArtifact("ContractSequencer", [], owner);
const renderer = await deployArtifact("SequencerXmlRenderer", [], owner);
await (await sequencer.setXmlRenderer(await renderer.getAddress())).wait();

await publishWorkflow(sequencer, loadWorkflow("workflows/my-product-workflow.xml"));
await (await sequencer.bindContract(myProductAddress, "my-product")).wait();
// or, for clones:  await sequencer.bindCodehash(ethers.keccak256(await ethers.provider.getCode(clone)), "my-product")
// or no binding at all: evaluateXmlWith("my-product", product, caller, onlyEnabled) (read-only, see below)
// or a fallback for every unbound target: await sequencer.setDefaultWorkflow("my-product")
```

**Products without binding.** `bindCodehash` only matches contracts with identical runtime code (EIP-1167
clones). Products deployed in full with `immutable` values (issuer, amounts, …) have a different codehash per
instance, so each one would need its own `bindContract` transaction. Two alternatives:

- **Default workflow:** `setDefaultWorkflow(workflowId)` (owner) is used for every target without a contract or
  codehash binding, so `evaluate`, `evaluateXml` and `nextStep` work for all products of a sequencer that serves
  one product type, with one transaction in total. Lowest precedence: `bindContract` > `bindCodehash` > default.
  `setDefaultWorkflow("")` removes it; `defaultWorkflowId()` reads it. With a default, `hasWorkflow` is true for
  every address. Use it only on a sequencer that serves exactly one product type, and check the origin of a
  product in the frontend (see section 9). Java: `deployer.setDefaultWorkflow(sequencer, workflowId)`.
- **Explicit workflow per call:** `evaluateXmlWith(workflowId, target, caller, onlyEnabled)`,
  `evaluateWith(workflowId, target, caller)` and `nextStepWith(workflowId, target, caller)` ignore the binding
  and write nothing. The Spring Boot endpoint takes `workflow=<id>` for this (section 5).

A complete script: `sequencer-demo/scripts/lib/system.js`.

### Option B: Java (Maven artifact `evm-contract-sequencer-contracts`)

```java
var deployer = new SequencerDeployer(web3j, new RawTransactionManager(web3j, ownerCredentials, chainId), gasProvider);
ContractSequencer sequencer = deployer.deploy();                       // sequencer + XML renderer
deployer.publish(sequencer, Path.of("workflows/my-product-workflow.xml"));   // gas-aware, usually one transaction
deployer.bindContract(sequencer, myProductAddress, "my-product");      // or bindCodehash(...)
```

**Publishing uses as few transactions as possible and cannot run out of gas.** Both publishers (Java
`WorkflowPublisher` / `SequencerDeployer.publish`, JavaScript `publishWorkflow`) work the same way:

1. Every transaction is **estimated first** (`eth_estimateGas`). A revert, e.g. `OwnableUnauthorizedAccount` (not the owner), is reported with
   its reason before anything is sent.
2. If estimate + 20 % margin fits into the **gas budget**, the complete workflow goes into **one**
   `defineWorkflow` transaction. The budget is 90 % of the current block gas limit, or set explicitly.
   The SmartBond workflow (4 roles, 11 steps) needs about 8.3 M gas.
3. Otherwise each transaction takes as many of the remaining steps as fit (binary search over estimates):
   `defineWorkflow` with the first steps, then `addSteps`. This gives the minimal number of transactions.
   Example: a workflow with 44 steps goes into 2 transactions at a block gas limit of 30 M.
4. Each transaction is sent with **estimate + 20 %** as its gas limit. A fixed gas limit of your
   `ContractGasProvider` is not used for publishing, only its gas price.

Options:

```java
deployer.publisher()
        .withMaxGasPerTransaction(BigInteger.valueOf(5_000_000))   // own budget instead of 90 % of the block gas limit
        .withMaxStepsPerTransaction(10)                            // optional upper bound of steps
        .publish(sequencer.getContractAddress(), WorkflowXmlParser.parse(Path.of("workflows/my-product-workflow.xml")));
```

```js
await publishWorkflow(sequencer, wf, { maxGasPerTransaction: 5_000_000, maxStepsPerTransaction: 10 });
```

If even a single step does not fit into the budget, publishing stops with a clear error before anything is
sent. Publishing a new version of a workflow with the same `id` replaces it. The bindings stay.

## 5. Spring Boot: the endpoints by dependency

```xml
<dependency>
    <groupId>io.github.julius278</groupId>
    <artifactId>evm-contract-sequencer-spring-boot-starter</artifactId>
    <version>0.1.0</version> <!-- latest release on Maven Central, or 0.1.0-SNAPSHOT from a local checkout -->
</dependency>
```

Requirements: Java 21, Spring Boot 4.x (Spring Framework 7). web3j 6 comes with the dependency.
That is all: the auto-configuration registers the endpoints. Configuration (`application.yml`):

```yaml
sequencer:
  rpc-url: https://your-node.example     # ignored if your application defines a Web3j bean
  # fallbacks for products without sequencer(), in this order:
  registry-address: 0x…                  # 1. ISequencerRegistry.sequencerOf(product)
  sequencer-address: 0x…                 # 2. this sequencer
  factory-address: 0x…                   # 3. factory.sequencer()
  api:
    enabled: true                        # false: no endpoints, SequencerClient bean only
    base-path: /api                      # prefix of the endpoints
    calldata-enabled: false              # default false (security): POST {base-path}/calldata is not registered
```

**Endpoints:**

| Method | Path | Result |
|---|---|---|
| GET | `{base-path}/contracts/{product}/steps?caller=0x…&onlyEnabled=false[&registry=0x…][&sequencer=0x…][&workflow=<id>]` | XML rendered on chain (`application/xml`), passed through unchanged |
| GET | `{base-path}/contracts/{product}/steps-xml?…` | same as `/steps` with the same parameters, e.g. for links in a browser |
| GET | `{base-path}/contracts/{product}/sequencer[?registry=0x…]` | `{"product": "0x…", "sequencer": "0x…"}` |
| GET | `{base-path}/registries/{registry}/sequencer-of/{target}` | `{"registry": "0x…", "target": "0x…", "sequencer": "0x…"}` from `ISequencerRegistry.sequencerOf(target)` |
| POST | `{base-path}/calldata` | only with `sequencer.api.calldata-enabled=true`: `{"to", "transact", "args"}` → `{"data": "0x…"}`; reference arguments `{"evmstate:call": "…"}` are read from `to` |

- **Finding the sequencer:**
  - With `sequencer=0x…`, that sequencer is asked directly; nothing is read from the product.
  - With `registry=0x…`, the sequencer is taken from `registry.sequencerOf(product)`.
  - Giving both `sequencer` and `registry` is rejected with 400 (possibly contradicting information).
  - Without both, the order is: the product's own `sequencer()`, then `sequencer.registry-address`, then
    `sequencer.sequencer-address`, then `sequencer.factory-address`.
- **Choosing the workflow:** by default the sequencer uses the workflow bound to the product (`bindContract` /
  `bindCodehash`, otherwise its `setDefaultWorkflow`); without any of them the request fails with 422
  `No workflow bound to target`. With a default workflow, an address that is no such product fails with 422
  `State read failed` instead (its state view cannot be read). With `workflow=<id>` the product
  is evaluated with that workflow instead (`evaluateXmlWith`, read-only, no binding needed); combinable with
  `sequencer` and `registry`. An unknown id fails with 422 `Unknown workflow`.
- **Registry keyed by factory:** if your registry maps factories (not products) to sequencers, resolve the
  sequencer of the factory first and pass it on. Products and factories need no changes for this:
  ```
  GET {base-path}/registries/{registry}/sequencer-of/{factory}          -> {"sequencer": "0xSEQ…"}
  GET {base-path}/contracts/{product}/steps?caller=0x…&sequencer=0xSEQ…[&workflow=<id>]
  ```
- **Errors** are returned as `{"error": "…"}`: 422 with the contract's revert reason, 400 for invalid input.
- **No signing:** the starter never signs transactions and holds no keys. The user's wallet sends `to` + `data`.
- **Your own code:** inject `SequencerClient` (`stepsXml(product, caller, onlyEnabled[, workflowId])`, `sequencerOf(product)`)
  or `TransactionEncoder`. Every bean can be replaced by defining your own (`@ConditionalOnMissingBean`).
- **Component scanning:** do not scan the package `io.github.julius278.sequencer` from your application. The beans
  come from the auto-configuration, and scanning would bypass `sequencer.api.enabled`.

## 6. Frontend

The frontend needs no product knowledge. It renders the XML:

1. **Lifecycle:** `seq:lifecycle/seq:stateDef` (the current state has `current="true"`).
2. **State and status:** `seq:state`, `seq:status` (`ACTION_AVAILABLE`, `WAITING_FOR_OTHER_PARTY`,
   `WAITING_FOR_CONDITION`, `FINAL`).
3. **Next step:** `seq:nextStep/@ref` points to a `seq:step`.
4. **Steps:** each `seq:step` has `enabled`, `optional`, `seq:roles`, `seq:guard`
   (`actual`/`value`/`satisfied` and the description as text) and `seq:param`.
5. **Inputs:** prefill them with `seq:param/@value`. For `readonly="true"` show the value as read-only field
   (the contract expects exactly this value, e.g. the trade id). For `reference="true"` show the reference only and
   send `{"evmstate:call": "<call>"}` as the argument. The same applies to the parameters of `seq:api`.
6. **Send:** `POST {base-path}/calldata` with `to` = `seq:step/@callee` (the product, or another contract for
   steps with `evmstate:callee`, e.g. a payment contract), `transact` = `seq:step/@transact` and the
   arguments, then let the wallet send `{to, data}`. References are read on `to` unless they name the
   contract with `"at"`: send `{"evmstate:call": "<call>", "at": "<address>"}` with the product address
   (`seq:sequencerResult/@target`), or the step callee for parameters with `on="callee"`. If `seq:step/@callee`
   is empty, the other contract could not be read (or the address has no code) and the step is not enabled; never
   fall back to the product then. The calldata endpoint is **off by default** for security
   reasons. Either switch it on (`sequencer.api.calldata-enabled=true`), implement your own endpoint with the
   `TransactionEncoder` bean (e.g. with your own authorization), or encode the transaction in the frontend
   (e.g. ethers) from `transact` and the arguments.
7. **API endpoint (optional):** a step can offer `seq:api` (`method`, `url`, `description`) in addition to the
   transaction, with its own `seq:param` children (direct children of `seq:api`, not of `seq:step`; they can
   differ from the transaction parameters).
   - Fill the placeholders in `url`: `{target}` = `@target`, `{caller}` = `@caller`, and `{name}` = the value
     of the API parameter `name` (path parameter).
   - Send the remaining parameters as a JSON body (POST/PUT/PATCH) or as query parameters (GET/DELETE).
   - The API is called by the frontend; the sequencer only describes it.

An example implementation is `sequencer-demo/src/main/resources/static/index.html`.

## 7. Without Spring Boot

Everything is available on chain. Any client can call it, e.g. with ethers:

```js
const product = new ethers.Contract(address, ["function sequencer() view returns (address)"], provider);
const sequencer = new ethers.Contract(await product.sequencer(),
  ["function evaluateXml(address,address,bool) view returns (string)"], provider);
const xml = await sequencer.evaluateXml(address, userAddress, false);

// or via a registry:  const sequencerAddress = await registry.sequencerOf(address);
```

## 8. Changing a published workflow (admin)

Workflows can be changed after publishing, by the sequencer owner only.

| Change | How | Transactions |
|---|---|---|
| API endpoint of one step, e.g. the backend endpoint got an additional **required** parameter | `setStepApi(workflowId, stepId, api)`, the step is addressed by its id | one small transaction (about 0.3 M gas) |
| anything else: states, roles, steps, transaction parameters, guards | write the complete definition again (`defineWorkflow`, same id) | usually one |

```java
// Java (evm-contract-sequencer-contracts)
WorkflowDefinition.Api api = WorkflowXmlParser.parseApi("""
        <wf:api method="POST" url="/api/onboarding/{target}/investors/{caller}/subscription-requests">
          <wf:param type="uint256" name="notional" required="true"/>
          <wf:param type="string" name="taxId" required="true"/>
        </wf:api>""", "subscribe");
deployer.publisher().updateStepApi(sequencerAddress, "smart-bond", "subscribe", api);   // null removes the API endpoint
```

```js
// JavaScript (npm package)
await updateStepApi(sequencer, "smart-bond", "subscribe", loadWorkflow(file).steps.find((s) => s.id === "subscribe").api);
```

**Reading what is published** works with view calls only (no event logs):

| View | Returns |
|---|---|
| `getStepApi(workflowId, stepId)` | the complete API endpoint of a step in the format `setStepApi` takes (parameters with source, `arg`, constant, reference, required). Load, edit, write back. |
| `describeWorkflow(workflowId)` | states, roles and step ids (`describe(target)` does the same for a bound product) |
| `workflowVersion(workflowId)` | number of definition changes and the block of the last change |
| `evaluate(product, caller)` | the steps offered in the product's current state |

In Java, `OnChainDefinitions.api(sequencer.getStepApi(id, step).send())` turns the result into the
`WorkflowDefinition.Api` model. Complete workflows are published from their XML files; the sequencer does not
offer a view that returns a complete definition, because it would exceed the EIP-170 size limit.

**Admin UI.** `sequencer-demo` contains `admin.html`:
- **Workflow:** version, block of the last change, states; with a product address, its current state and the
  steps offered there are highlighted.
- **Steps:** select a step to load its API endpoint from the chain (`getStepApi`) and edit it in a form
  (parameters with source and *required* flag); saving sends one `setStepApi` transaction.
- **Complete workflow:** load or paste a workflow XML file, validate it and publish it (`defineWorkflow`).

![Admin UI](images/admin-ui.png)

In the demo, the backend signs with the development key of the sequencer owner. In a real application the
owner signs in its own wallet, ideally a multisig or a timelock, and the backend never holds the key.

**Required parameters.** `required="true"` marks mandatory API parameters (transaction parameters are always
required). The XML carries `required="true"`; frontends must not send the API call without a value
(the demo frontend marks such fields with `*`).

## 9. Security notes

**A matching workflow does not make a contract genuine.** With a codehash binding, the sequencer serves every
contract with that runtime code. Anybody can create another EIP-1167 clone of your implementation (or deploy
the same code) and initialize it with own values, e.g. a fake settlement token. The sequencer then evaluates
this contract like a genuine product and returns the usual steps.

This is harmless for the sequencer itself: it only reads (staticcalls) and changes nothing. But a frontend
must not conclude from a valid sequencer response that an address is one of your products. Before it shows
an address as a product, or lets a user sign a transaction against it, it checks the origin separately, for
example:

- the factory: `factory.isBond(address)` in the demo, or an equivalent registry of created instances;
- the sequencer registry: an explicit per-target assignment (`SequencerRegistry.setSequencer`) instead of the
  default;
- an allowlist in the backend, e.g. built from the factory's creation events or `bondAt(i)`.

`bindContract` (binding one address) avoids the problem for single contracts, but not for clones created by a
factory, which have to be bound by codehash.

**Default workflow.** With `setDefaultWorkflow`, the sequencer evaluates **every address** that has no binding,
not only contracts with your code. Any contract that happens to offer the views of the workflow (e.g.
`processState()`) is evaluated like a product, including the steps a user could sign. The origin check above is
therefore mandatory with a default workflow; the sequencer response alone says nothing about the contract.

**Steps on other contracts.** With `evmstate:callee`, users sign transactions against an address that the
product returns (e.g. `paymentContract()`). The origin check above therefore also covers these steps: a fake
product can name any contract. Optionally keep an allowlist of the payment contracts you accept.

**Ownership.** Sequencer, registry and factory use `Ownable2Step` (see section 4). Whoever owns the sequencer
decides which steps, guards and API URLs all frontends see, so keep the key in a multisig or timelock.

## 10. Bytecode, chain requirements and upgrading

**Deploy the canonical bytecode.** `ContractSequencer`, `SequencerXmlRenderer` and `SequencerRegistry` are compiled
once in this repository with fixed settings and shipped as `artifacts/*.json` (npm package) and in the web3j
wrappers (Maven). npm `deployArtifact`, Java `SequencerDeployer` / `ContractSequencer.deploy` deploy exactly
this bytecode, the one the tests of this repository run against. Nothing to configure.

**If you compile the sources yourself** (e.g. because you extend `ContractSequencer` or your toolchain needs it),
use the settings from the `compiler` field of the artifacts:

```js
// hardhat.config.js
solidity: { version: "0.8.28", settings: { optimizer: { enabled: true, runs: 200 }, viaIR: true, evmVersion: "paris" } }
```

- **`viaIR` is required in practice:** with the legacy code generator `ContractSequencer` is 23.6 KiB, only about
  0.4 KB below the EIP-170 limit of 24 KiB; any extension would not deploy. With `viaIR` it is 15.9 KiB.
- Your bytecode then differs from the artifact (at least in the metadata hash, which depends on the source
  paths), so you run untested bytecode. The ABI is the same.

**Chain requirements.** The canonical bytecode targets the EVM version `paris`: no `PUSH0` (Shanghai) and no
`MCOPY` or transient storage (Cancun). It runs on Ethereum, the usual L2s and on private networks (e.g. Besu,
GoQuorum) at the London / Paris level or later. For a private network, check its EVM fork or milestone. If you
compile yourself with a newer `evmVersion` (or the default of a newer solc), the chain needs that fork too.

**Verifying on a block explorer.** Compiler version and settings are in `artifacts/*.json` (`compiler`), the
source name in `sourceName` (e.g. `contracts/ContractSequencer.sol`); the OpenZeppelin imports are version 5.1.0
(`@openzeppelin/contracts/...`). Verify with the "Standard JSON input" option and exactly these settings and
source names.

**Upgrading from 0.1.0 or 0.2.0**

| Your situation | What to do |
|---|---|
| Sequencer deployed with 0.2.0 on Ethereum, an L2 or another chain with the Shanghai and Cancun upgrades | Nothing. The contract logic and the ABI are unchanged, so the 0.3.0 Java wrappers, the starter and the npm tooling work with it. Redeploy only for the smaller bytecode and the lower gas costs. |
| Sequencer deployed with the **Java** `SequencerDeployer` of 0.1.0 / 0.2.0 on a chain **without Shanghai** | The deployment failed (`PUSH0` in the creation code). Deploy with 0.3.0. |
| … on a chain with Shanghai but **without Cancun** | The deployment can succeed, but calls that reach `MCOPY` fail. Deploy a new sequencer with 0.3.0 (see the last row for moving products). |
| Sequencer deployed with **0.1.0** | 0.2.0 changed the structs (`readOnly`) and the interface: `defineWorkflow`, `evaluate` and `getStepApi` of a 0.1.0 sequencer do not match the 0.2.0+ ABI (`evaluateXml` still works, it returns a string). Deploy a new sequencer. |
| Moving products to a new sequencer | Publish the workflows again (`publishWorkflow` / `SequencerDeployer.publish`), set the bindings (`bindCodehash`, `bindContract`, `setDefaultWorkflow`) and the XML renderer, then point factories (`setSequencer`) or the registry (`setDefaultSequencer` / `setSequencer`) to it. Products need no change. |
| Java code using the wrapper classes `Ownable` or `Ownable2Step` | They are no longer generated. Use `ContractSequencer` / `SequencerRegistry`; they have `owner()`, `pendingOwner()`, `transferOwnership` and `acceptOwnership`. The interface wrappers (`IContractSequencer`, `ISequencerReference`, …) are still there. |
| Hardhat project that compiled the sequencer sources (old Option A in section 4) | Switch to `deployArtifact`, or add `viaIR: true` and `evmVersion: "paris"` to your compiler settings (see above). |

## Notes

- `evaluateXml` runs as `eth_call`, so it costs no gas. It is still subject to the node's gas cap for
  `eth_call` (about 1.3 to 1.6 M gas for the demo workflow, most of it for the reads on the product;
  geth's default cap is 50 M). `onlyEnabled=true` reduces it.
- Contract sizes are checked against EIP-170. The sequencer and the renderer are separate contracts and can be replaced
  independently (`setXmlRenderer`, `setSequencer` in your factory).
