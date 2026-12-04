// SPDX-License-Identifier: Apache-2.0
pragma solidity ^0.8.20;

/*
 * Origin / provenance:
 *   Own implementation for this repository (no copied code). Ownership: OpenZeppelin Ownable2Step (MIT,
 *   imported from @openzeppelin/contracts 5.1.0, not copied into this file).
 */

import "@openzeppelin/contracts/access/Ownable2Step.sol";
import "./ISequencerRegistry.sol";

/**
 * @title SequencerRegistry - reference implementation of ISequencerRegistry
 * @notice A default sequencer for all targets plus optional per-target assignments (e.g. a newer sequencer for
 * some products, or an existing contract with its own sequencer). Changing an entry switches the sequencer
 * for the targets without touching products or factories.
 */
contract SequencerRegistry is ISequencerRegistry, Ownable2Step {

    event DefaultSequencerUpdated(address indexed previousSequencer, address indexed newSequencer);
    event SequencerAssigned(address indexed target, address indexed sequencer);

    address public defaultSequencer;
    mapping(address => address) private assigned;

    /// @dev Ownership changes in two steps (transferOwnership, then acceptOwnership by the new owner).
    constructor(address _defaultSequencer) Ownable(msg.sender) {
        defaultSequencer = _defaultSequencer;
        emit DefaultSequencerUpdated(address(0), _defaultSequencer);
    }

    /// @dev Disabled: without an owner the assignments would be frozen for good, in one transaction and
    /// without the second step that protects transferOwnership. Ownable2Step alone would allow it as a way to
    /// freeze the registry. Remove this override if freezing is wanted.
    function renounceOwnership() public view override onlyOwner {
        revert("Renouncing disabled");
    }

    /// @inheritdoc ISequencerRegistry
    function sequencerOf(address target) external view override returns (address) {
        address sequencer = assigned[target];
        return sequencer != address(0) ? sequencer : defaultSequencer;
    }

    /// @notice Sequencer for all targets without an own assignment.
    function setDefaultSequencer(address sequencer) external onlyOwner {
        emit DefaultSequencerUpdated(defaultSequencer, sequencer);
        defaultSequencer = sequencer;
    }

    /// @notice Assigns a sequencer to one target; address(0) removes the assignment (default applies again).
    function setSequencer(address target, address sequencer) external onlyOwner {
        assigned[target] = sequencer;
        emit SequencerAssigned(target, sequencer);
    }

    /// @notice Assigns one sequencer to several targets in one transaction.
    function setSequencers(address[] calldata targets, address sequencer) external onlyOwner {
        for (uint256 i = 0; i < targets.length; i++) {
            assigned[targets[i]] = sequencer;
            emit SequencerAssigned(targets[i], sequencer);
        }
    }
}
