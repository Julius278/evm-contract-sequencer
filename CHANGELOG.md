# Changelog

All notable changes to this project are documented here. The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/) and the project uses [Semantic Versioning](https://semver.org/).
Before 1.0.0, a minor version may contain breaking changes; they are listed under **Breaking**.

Versions refer to the Maven artifacts `io.github.julius278:evm-contract-sequencer-*`. Contract versions
(`VERSION` constant of `ContractSequencer` and `SequencerXmlRenderer`) are given where they change.

## [Unreleased]

## [0.4.0] - 2026-12-11

### Security
- Maven: `evm-contract-sequencer-contracts` declares `com.fasterxml.jackson.core:jackson-core` directly (version from
  the Spring Boot dependency management, currently 2.21.8). web3j core 6.1.0 brings 2.21.5 transitively
  (tuweni-bytes → vertx-core), affected by CVE-2026-89425 / GHSA-7hhh-6rmp-j9qf and CVE-2026-89407 /
  GHSA-p6pp-m3f8-5c89 (both denial of service, fixed in 2.21.7). Applications with the Spring Boot dependency
  management already got a fixed version; applications without it got 2.21.5 with 0.1.0 to 0.3.0.
- npm: `fast-xml-parser` 4.5.1 → 5.12.1 (GHSA-m7jm-9gc2-mpf2, GHSA-jmr7-xgp7-cmfj, GHSA-8gc5-j5rx-235r and
  others; the workflow XML is written by the sequencer owner, but the CLI and `loadWorkflow` should not depend on
  that). `ws` (dependency of the peer dependency `ethers` 6.17.0) is pinned to 8.23.2 via `overrides` for the
  builds of this repository (GHSA-37g9-w4hg-h9qr); applications control their own `ethers` / `ws` version.

### Added
- CI checks known vulnerabilities: the runtime dependencies an application gets with the published Maven
  artifacts, resolved like a consumer without our parent, against osv.dev (`.github/scripts/osv-check.py`,
  accepted advisories in `.github/osv-ignore.txt`), and `npm audit --omit=dev` for the npm package. Both also run
  before every release (the release workflow runs the CI).

## [0.3.0] - 2026-12-08

### Added
- Canonical artifacts `sequencer-contracts/artifacts/*.json` (ABI, bytecode, compiler settings) of
  `ContractSequencer`, `SequencerXmlRenderer` and `SequencerRegistry`, built by `npm run build:artifacts` and
  checked in CI (`npm run check:artifacts`), plus ABI-only artifacts of the four interfaces. Shipped in the npm
  package (`artifacts/`) and in the Maven jar (`solidity/artifacts/`).
- npm: `loadArtifact(name)` and `deployArtifact(name, args, signer)` to deploy the canonical bytecode.

### Changed
- The sequencer contracts are compiled with fixed settings for all channels: solc 0.8.28, optimizer 200 runs,
  `viaIR`, EVM `paris`. `ContractSequencer` shrinks from 23.6 KiB to 15.9 KiB (EIP-170 headroom about 8 KB instead
  of 0.4 KB); deployment needs about a third less gas, `evaluateXml` about 6 % less. Contract logic and ABI are
  unchanged (`VERSION` constants unchanged).
- Maven: the web3j wrappers of `evm-contract-sequencer-contracts` are generated from the canonical artifacts
  (the interfaces from ABI-only artifacts); the module no longer compiles Solidity (no solc download).
- The demo and the Hardhat tests deploy the canonical artifacts instead of compiling the sequencer sources.

### Breaking
- Java: the wrapper classes `Ownable` and `Ownable2Step` (OpenZeppelin base contracts) are no longer generated;
  `ContractSequencer` and `SequencerRegistry` have the same ownership functions.

See `docs/INTEGRATION.md`, section 10, for what to consider when upgrading.

### Fixed
- The Maven wrappers of 0.1.0 and 0.2.0 contained bytecode of the newest solc available at build time (0.8.39)
  for its default EVM version (with `PUSH0` and `MCOPY`), different from the tested Hardhat build. A sequencer
  deployed with them needs a chain with the Shanghai and Cancun upgrades, and the bytecode changed with every
  new solc release. The bytecode is now fixed and runs on `paris` chains as well.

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

[Unreleased]: https://github.com/Julius278/evm-contract-sequencer/compare/v0.4.0...HEAD
[0.4.0]: https://github.com/Julius278/evm-contract-sequencer/compare/v0.3.0...v0.4.0
[0.3.0]: https://github.com/Julius278/evm-contract-sequencer/compare/v0.2.0...v0.3.0
[0.2.0]: https://github.com/Julius278/evm-contract-sequencer/compare/v0.1.0...v0.2.0
[0.1.0]: https://github.com/Julius278/evm-contract-sequencer/releases/tag/v0.1.0
