// SPDX-License-Identifier: Apache-2.0
pragma solidity ^0.8.20;

/*
 * Origin / provenance:
 *   Own, strongly simplified test implementation (no copied code). Modelled after the delivery-versus-payment
 *   flow of FixedRateBond.sol / DemoAssetLocking.sol in finmath smart-financial-contracts
 *   (https://github.com/finmath/smart-financial-contracts/tree/main/solidity/framework/contracts/examples/fixedRateBond):
 *   a product whose payment leg runs on an external payment contract (paymentContract(), currentTransferId()).
 *   Only used by the Hardhat tests of the step target (evmstate:target); not compiled by Maven.
 */

interface IDvpPaymentCallback {
    function onPaid(uint256 id) external;
}

contract DvpBondMock is IDvpPaymentCallback {

    enum State { Undelivered, Outstanding }
    enum LockState { None, Incepted }

    address public immutable issuer;
    address public immutable buyer;
    address public paymentContract;
    int256 public immutable paymentAmount;

    State public state;
    LockState public lockState;
    uint256 public settlementId;
    uint256 private nextAttempt = 1;

    constructor(address _issuer, address _buyer, address _paymentContract, int256 _paymentAmount) {
        issuer = _issuer;
        buyer = _buyer;
        paymentContract = _paymentContract;
        paymentAmount = _paymentAmount;
    }

    function processState() external view returns (uint8) {
        return uint8(state);
    }

    /// @notice Id of the active transfer, or of the next one (as in DemoAssetLocking).
    function currentTransferId() public view returns (uint256) {
        return lockState == LockState.Incepted ? settlementId : (uint256(uint160(address(this))) << 96) | nextAttempt;
    }

    /// @notice Buyer incepts the asset leg; the payment leg follows on the payment contract.
    function inceptTransfer(uint256 id, bytes calldata transaction) external {
        require(msg.sender == buyer && lockState == LockState.None && id == currentTransferId() && transaction.length > 0, "Invalid inception");
        nextAttempt++;
        settlementId = id;
        lockState = LockState.Incepted;
    }

    function onPaid(uint256 id) external override {
        require(msg.sender == paymentContract && id == settlementId, "Only payment contract");
        lockState = LockState.None;
        state = State.Outstanding;
    }

    /// @dev test helper: a product whose payment contract is not set yet
    function setPaymentContract(address _paymentContract) external {
        paymentContract = _paymentContract;
    }
}
