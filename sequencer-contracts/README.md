# evm-contract-sequencer (contracts and tooling)

Reusable part of the [evm-contract-sequencer](../README.md), as **Maven artifact**
`com.julius.sequencer:evm-contract-sequencer-contracts` and **npm package** `evm-contract-sequencer`.

## Solidity (`contracts/`)

| File | Purpose |
|---|---|
| `IContractSequencer.sol` | interface of the sequencer: types, events, evaluation and definition functions |
| `ContractSequencer.sol` | implementation; deployed once, holds workflows and bindings |
| `ISequencerXmlRenderer.sol`, `SequencerXmlRenderer.sol` | renders the evaluation as XML on chain (replaceable) |
| `ISequencerReference.sol` | `sequencer()` - implemented by products and factories |

Hardhat: `import "evm-contract-sequencer/contracts/ISequencerReference.sol";`
Maven: the sources are on the classpath under `solidity/`.

## JavaScript (`js/workflow.js`, ethers v6)

```js
const { loadWorkflow, publishWorkflow } = require("evm-contract-sequencer");
await publishWorkflow(sequencerContract, loadWorkflow("workflows/my-product-workflow.xml")); // one transaction
// very large workflows: { maxStepsPerTransaction: n } splits into defineWorkflow + addSteps
```

CLI: `npx sequencer-validate-workflow <workflow.xml>... [--abi <artifact-or-abi.json>]`

## Java (`com.julius.sequencer`)

- `contracts.ContractSequencer`, `contracts.SequencerXmlRenderer`: web3j wrappers.
- `workflow.SequencerDeployer`: deploy sequencer + renderer, publish workflow XML (one transaction), bind contracts.
- `workflow.WorkflowXmlParser`, `workflow.WorkflowPublisher`: parse/validate and publish definitions.
- `abi.CalldataEncoder`, `abi.EvmCall`: encode step transactions, parse `evmstate:call` notation.

See [docs/INTEGRATION.md](../docs/INTEGRATION.md).
