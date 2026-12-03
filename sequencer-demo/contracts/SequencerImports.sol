// SPDX-License-Identifier: Apache-2.0
pragma solidity ^0.8.20;

/*
 * Origin / provenance:
 *   Own file for this repository. Only makes Hardhat compile the sequencer contracts of the npm package
 *   evm-contract-sequencer (../sequencer-contracts), so that tests and scripts can deploy them.
 *   Excluded from the Maven build: the Java wrappers of the sequencer come from evm-contract-sequencer-contracts.
 */

import "evm-contract-sequencer/contracts/ContractSequencer.sol";
import "evm-contract-sequencer/contracts/SequencerXmlRenderer.sol";
import "evm-contract-sequencer/contracts/SequencerRegistry.sol";
