// SPDX-License-Identifier: Apache-2.0
pragma solidity ^0.8.20;

/*
 * Origin / provenance:
 *   Own file for this repository. Only makes Hardhat compile the interfaces of the npm package
 *   evm-contract-sequencer (../sequencer-contracts) for ethers.getContractAt in the tests. The sequencer contracts
 *   themselves are deployed from the canonical artifacts of the package (deployArtifact), not compiled here.
 *   Excluded from the Maven build: the Java wrappers of the sequencer come from evm-contract-sequencer-contracts.
 */

import "evm-contract-sequencer/contracts/IContractSequencer.sol";
import "evm-contract-sequencer/contracts/ISequencerXmlRenderer.sol";
import "evm-contract-sequencer/contracts/ISequencerRegistry.sol";
