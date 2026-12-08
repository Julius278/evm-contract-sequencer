# Changelog

All notable changes to this project are documented here. The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/) and the project uses [Semantic Versioning](https://semver.org/).
Before 1.0.0, a minor version may contain breaking changes; they are listed under **Breaking**.

Versions refer to the Maven artifacts `io.github.julius278:evm-contract-sequencer-*`. Contract versions
(`VERSION` constant of `ContractSequencer` and `SequencerXmlRenderer`) are given where they change.

## [Unreleased]

## [0.2.0] - 2026-12-08

### Added
- `readonly="true"` for transaction and API parameters: the client shows the suggested value but the user cannot
  change it (e.g. identifiers, parties and amounts the contract expects exactly). New field `readOnly` in
  `Param` / `ParamResult`; rendered as `readonly="true"`; supported by the JS and Java parsers, the admin UI and
  the demo frontend.
- Default workflow for targets without a binding: `setDefaultWorkflow(workflowId)` (owner, empty id removes it),
  `defaultWorkflowId()`, event `DefaultWorkflowSet`. Precedence: `bindContract` > `bindCodehash` > default.
  Java: `SequencerDeployer.setDefaultWorkflow`.
- `CHANGELOG.md`.

### Changed
- `ContractSequencer` 1.11.0 (1.10.0: `readOnly`, 1.11.0: default workflow), `SequencerXmlRenderer` 1.8.0.
- With a default workflow, `hasWorkflow` is true for every address, and an address that is no product fails with
  `State read failed` instead of `No workflow bound to target`.

### Breaking
- `IContractSequencer`: new functions `setDefaultWorkflow` and `defaultWorkflowId`, new event
  `DefaultWorkflowSet`; the structs `Param` and `ParamResult` have the new field `readOnly`. Own implementations of
  the interface and code that encodes these structs (e.g. `defineWorkflow` / `setStepApi` calls built by hand)
  have to be adapted; the JS and Java publishers of this project already are.
- A sequencer deployed with 0.1.0 cannot be upgraded in place: deploy a new sequencer (and renderer), publish the
  workflows again and point factories or registries to it (`setSequencer`).

### Security
- With a default workflow, the sequencer evaluates every address. Frontends must check the origin of a product
  separately (see `docs/INTEGRATION.md`, section 9).

## [0.1.0] - 2026-12-07

First release on Maven Central (`evm-contract-sequencer-parent`, `-contracts`, `-spring-boot-starter`).

### Added
- On-chain `ContractSequencer` (1.9.0 at release: workflows with states, roles, steps, guards and parameter
  sources; `evaluate`, `evaluateXml`, `nextStep`, `describe`; `…With` variants for unbound targets) and
  replaceable `SequencerXmlRenderer` (1.7.0) that renders the result as XML on chain.
- Interfaces `IContractSequencer`, `ISequencerXmlRenderer`, `ISequencerReference`, `ISequencerRegistry` (CC0-1.0)
  and `SequencerRegistry`; ownership via OpenZeppelin `Ownable2Step`.
- Workflow XML in the `evmstate:call` notation of ERC-8100: API endpoints per step (`wf:api`), required
  parameters, parameters by reference, steps on another contract (`evmstate:callee`, `on="callee"`), argument
  reads and `$self`.
- Gas-aware publishing (usually one `defineWorkflow` transaction), `setStepApi`, `getStepApi`,
  `describeWorkflow`, `workflowVersion`.
- Java tooling (`SequencerDeployer`, `WorkflowXmlParser`, `WorkflowPublisher`, web3j wrappers) and Spring Boot
  starter with the REST endpoints (calldata endpoint off by default).
- npm package sources (`sequencer-contracts`: contracts, `loadWorkflow`, `publishWorkflow`, validator CLI);
  not published yet.
- Demo (SmartBond, ERC-6123), admin UI, AI skill for writing workflow XML, CI and release workflows.

[Unreleased]: https://github.com/Julius278/evm-contract-sequencer/compare/v0.2.0...HEAD
[0.2.0]: https://github.com/Julius278/evm-contract-sequencer/compare/v0.1.0...v0.2.0
[0.1.0]: https://github.com/Julius278/evm-contract-sequencer/releases/tag/v0.1.0
