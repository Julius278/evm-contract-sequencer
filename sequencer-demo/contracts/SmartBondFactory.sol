// SPDX-License-Identifier: Apache-2.0
pragma solidity ^0.8.20;

/*
 * Origin / provenance:
 *   Own implementation for this repository (no copied code). Creates EIP-1167 clones of SmartBond.sol
 *   (which is based on SmartBondContract.sol from finmath-smart-derivative-contract, see the note there)
 *   with OpenZeppelin Clones and Ownable2Step (MIT, from the npm package @openzeppelin/contracts).
 */

import "@openzeppelin/contracts/access/Ownable2Step.sol";
import "@openzeppelin/contracts/proxy/Clones.sol";
import "./SmartBond.sol";
import "evm-contract-sequencer/contracts/ISequencerReference.sol";

/**
 * @title SmartBondFactory
 * @notice Creates SmartBond instances and references the separately deployed ContractSequencer.
 * The sequencer is not part of the product code: it can be replaced via setSequencer without
 * redeploying bonds; frontends ask factory.sequencer() which sequencer to query.
 *
 * Bonds are EIP-1167 minimal proxies of one SmartBond implementation. This keeps the factory far
 * below the EIP-170 size limit (embedding the SmartBond creation code would exceed it) and gives all
 * bonds the same runtime codehash, which is bound once to the "smart-bond" workflow in the sequencer.
 */
contract SmartBondFactory is ISequencerReference, Ownable2Step {

    event BondCreated(address indexed bond, address indexed issuer, string securityId);
    event SequencerUpdated(address indexed previousSequencer, address indexed newSequencer);

    address public override sequencer;
    address public immutable settlementToken;
    address public immutable bondImplementation;

    address[] private bonds;
    mapping(address => bool) public isBond;

    /// @dev Ownership changes in two steps (transferOwnership, then acceptOwnership by the new owner).
    constructor(address _sequencer, address _settlementToken, address _bondImplementation) Ownable(msg.sender) {
        require(_settlementToken != address(0) && _bondImplementation != address(0), "Token and implementation required");
        sequencer = _sequencer;
        settlementToken = _settlementToken;
        bondImplementation = _bondImplementation;
        emit SequencerUpdated(address(0), _sequencer);
    }

    /// @dev Disabled: without an owner the sequencer reference would be frozen for good, in one transaction
    /// and without the second step that protects transferOwnership. Ownable2Step alone would allow it as a way
    /// to freeze the factory. Remove this override if freezing is wanted.
    function renounceOwnership() public view override onlyOwner {
        revert("Renouncing disabled");
    }

    function setSequencer(address _sequencer) external onlyOwner {
        emit SequencerUpdated(sequencer, _sequencer);
        sequencer = _sequencer;
    }

    /// @notice Creates a bond with the caller as issuer.
    function createBond(SmartBond.BondTerms calldata terms) external returns (address) {
        address bond = Clones.clone(bondImplementation);
        SmartBond(bond).initialize(msg.sender, settlementToken, terms);
        bonds.push(bond);
        isBond[bond] = true;
        emit BondCreated(bond, msg.sender, terms.securityId);
        return bond;
    }

    function bondCount() external view returns (uint256) {
        return bonds.length;
    }

    function bondAt(uint256 index) external view returns (address) {
        return bonds[index];
    }

    /// @notice Runtime codehash shared by all bonds (EIP-1167 proxy code); bind it once in the sequencer.
    function productCodehash() external view returns (bytes32) {
        return keccak256(abi.encodePacked(
            hex"363d3d373d3d3d363d73", bondImplementation, hex"5af43d82803e903d91602b57fd5bf3"
        ));
    }
}
