// SPDX-License-Identifier: Apache-2.0
pragma solidity ^0.8.20;

/*
 * Origin / provenance:
 *   Own implementation for this repository (no copied code).
 */

/// @notice Implemented by products (and factories) that name the ContractSequencer evaluating them.
/// Clients ask the product itself where its possible next steps are evaluated:
/// sequencer = product.sequencer(); xml = IContractSequencer(sequencer).evaluateXml(product, caller).
interface ISequencerReference {
    function sequencer() external view returns (address);
}
