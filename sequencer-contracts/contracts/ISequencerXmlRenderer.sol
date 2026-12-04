// SPDX-License-Identifier: Apache-2.0
pragma solidity ^0.8.20;

/*
 * Origin / provenance:
 *   Own implementation for this repository (no copied code).
 */

/// @notice Renders the result of a ContractSequencer as XML. Separate, replaceable contract
/// (ContractSequencer.setXmlRenderer), see SequencerXmlRenderer.sol.
interface ISequencerXmlRenderer {
    /// @param onlyEnabled true: leave out the steps the caller cannot execute now
    function render(address sequencer, address target, address caller, bool onlyEnabled) external view returns (string memory);

    /// @notice Like render(), with an explicitly chosen workflow instead of the one bound to the target
    /// (sequencer.describeWorkflow / evaluateWith).
    function renderWith(address sequencer, string calldata workflowId, address target, address caller, bool onlyEnabled)
        external view returns (string memory);
}
