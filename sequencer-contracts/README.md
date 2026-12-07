# evm-contract-sequencer (contracts and tooling)

Reusable part of the [evm-contract-sequencer](../README.md), as **Maven artifact**
`io.github.julius278:evm-contract-sequencer-contracts` and **npm package** `evm-contract-sequencer`.

## Solidity (`contracts/`)

| File | Purpose |
|---|---|
| `IContractSequencer.sol` | interface of the sequencer: types, events, evaluation and definition functions |
| `ContractSequencer.sol` | implementation; deployed once, holds workflows and bindings |
| `ISequencerXmlRenderer.sol`, `SequencerXmlRenderer.sol` | renders the evaluation as XML on chain (replaceable) |
| `ISequencerReference.sol` | `sequencer()` - implemented by products and factories |
| `ISequencerRegistry.sol`, `SequencerRegistry.sol` | `sequencerOf(target)` - separate registry (default + per-target assignment), no sequencer code in products or factories |

Hardhat: `import "evm-contract-sequencer/contracts/ISequencerReference.sol";`
Maven: the sources are on the classpath under `solidity/`.

`ContractSequencer` and `SequencerRegistry` use OpenZeppelin `Ownable2Step` (`transferOwnership` + `acceptOwnership`);
`renounceOwnership` is disabled.
npm: `@openzeppelin/contracts` (^5.1.0) is a peer dependency. Maven: the build runs no npm, so the three imported
files are copied unchanged to `vendor/@openzeppelin/contracts/` and also shipped under `solidity/@openzeppelin/`.

## JavaScript (`js/workflow.js`, ethers v6)

```js
const { loadWorkflow, publishWorkflow } = require("evm-contract-sequencer");
// gas-aware: estimates first, usually one transaction, splits automatically if the workflow does not fit into a block
await publishWorkflow(sequencerContract, loadWorkflow("workflows/my-product-workflow.xml"));
// options: { maxGasPerTransaction, maxStepsPerTransaction, gasMarginPercent }
await updateStepApi(sequencerContract, workflowId, stepId, api);          // replace the API endpoint of one step
const api = await sequencerContract.getStepApi(workflowId, stepId);               // current API endpoint (view)
```

CLI: `npx sequencer-validate-workflow <workflow.xml>... [--abi <artifact-or-abi.json>] [--callee-abi <artifact-or-abi.json>]`
(`--callee-abi`: ABI of the contract that steps with `evmstate:callee` are sent to; with several callee contracts
once per callee: `--callee-abi "paymentContract()(address)=<artifact-or-abi.json>"`)

## Java (`io.github.julius278.sequencer`)

- `contracts.ContractSequencer`, `contracts.SequencerXmlRenderer`: web3j wrappers.
- `workflow.SequencerDeployer`: deploy sequencer + renderer (and a registry), publish workflow XML, bind contracts.
- `workflow.WorkflowPublisher`: gas-aware publishing (estimate first, fewest transactions, automatic split).
- `workflow.WorkflowXmlParser`: parse and validate definitions (also a single `<wf:api>` element).
- `workflow.OnChainDefinitions`: the API endpoint read with `getStepApi` as `WorkflowDefinition.Api`.
- `workflow.WorkflowXmlWriter`: write a `WorkflowDefinition` as workflow XML.
- `abi.CalldataEncoder`, `abi.EvmCall`: encode step transactions, parse `evmstate:call` notation.

See [docs/INTEGRATION.md](../docs/INTEGRATION.md).
