// SPDX-License-Identifier: Apache-2.0
pragma solidity ^0.8.20;

/*
 * Origin / provenance:
 *   Own implementation for this repository (no copied code).
 */

/// @notice Registry that names the ContractSequencer evaluating a target contract. Decouples the sequencer
/// reference from products and factories (no extra code or storage there): clients ask
/// sequencer = registry.sequencerOf(product); xml = IContractSequencer(sequencer).evaluateXml(product, caller).
interface ISequencerRegistry {
    /// @return the sequencer for the target, address(0) if none is registered
    function sequencerOf(address target) external view returns (address);
}
