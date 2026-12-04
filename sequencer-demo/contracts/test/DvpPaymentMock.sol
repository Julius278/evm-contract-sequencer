// SPDX-License-Identifier: Apache-2.0
pragma solidity ^0.8.20;

/*
 * Origin / provenance:
 *   Own, strongly simplified test implementation (no copied code). Modelled after DemoPayment.sol in finmath
 *   smart-financial-contracts (https://github.com/finmath/smart-financial-contracts/tree/main/solidity/framework/contracts/examples/fixedRateBond/demo):
 *   payment legs with a status per id (paymentStatus(id)), inception by a participant, approval by the payer,
 *   completion and settlement by the operator. No cash moves. Only used by the Hardhat tests; not compiled by Maven.
 */

import "./DvpBondMock.sol";

contract DvpPaymentMock {

    enum Status { Unknown, Pending, Ready, Paid, Cancelled }

    struct Payment {
        int256 amount;
        address payer;
        address payee;
        address callback;
        bool approved;
        Status status;
    }

    address public immutable operator;
    mapping(uint256 => Payment) private payments;

    constructor() {
        operator = msg.sender;
    }

    function inceptTransfer(uint256 id, int256 amount, address from, address to, bytes calldata transaction, address callback) external {
        require(payments[id].status == Status.Unknown && amount > 0 && transaction.length > 0, "Invalid payment");
        require(msg.sender == from || msg.sender == to, "Only participants");
        payments[id] = Payment(amount, from, to, callback, false, Status.Pending);
    }

    function completeInception(uint256 id) external {
        require(msg.sender == operator && payments[id].status == Status.Pending, "Not pending");
        payments[id].status = Status.Ready;
    }

    function approvePayment(uint256 id) external {
        require(msg.sender == payments[id].payer && payments[id].status == Status.Ready, "Not the payer or not ready");
        payments[id].approved = true;
    }

    function settle(uint256 id) external {
        Payment storage p = payments[id];
        require(msg.sender == operator && p.status == Status.Ready && p.approved, "Not settleable");
        p.status = Status.Paid;
        IDvpPaymentCallback(p.callback).onPaid(id);
    }

    function paymentStatus(uint256 id) external view returns (uint8) {
        return uint8(payments[id].status);
    }

    function isApproved(uint256 id) external view returns (bool) {
        return payments[id].approved;
    }
}
