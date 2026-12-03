// SPDX-License-Identifier: Apache-2.0
pragma solidity ^0.8.20;

/*
 * Origin / provenance:
 *   Own implementation for this repository (no copied code).
 */

import "./ISequencerRegistry.sol";

/**
 * @title SequencerRegistry - reference implementation of ISequencerRegistry
 * @notice A default sequencer for all targets plus optional per-target assignments (e.g. a newer sequencer for
 * some products, or an existing contract with its own sequencer). Changing an entry switches the sequencer
 * for the targets without touching products or factories.
 */
contract SequencerRegistry is ISequencerRegistry {

    event DefaultSequencerUpdated(address indexed previousSequencer, address indexed newSequencer);
    event SequencerAssigned(address indexed target, address indexed sequencer);
    event OwnershipTransferred(address indexed previousOwner, address indexed newOwner);

    address public owner;
    address public defaultSequencer;
    mapping(address => address) private assigned;

    modifier onlyOwner() {
        require(msg.sender == owner, "Only owner");
        _;
    }

    constructor(address _defaultSequencer) {
        owner = msg.sender;
        defaultSequencer = _defaultSequencer;
        emit DefaultSequencerUpdated(address(0), _defaultSequencer);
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

    function transferOwnership(address newOwner) external onlyOwner {
        require(newOwner != address(0), "Owner required");
        emit OwnershipTransferred(owner, newOwner);
        owner = newOwner;
    }
}
