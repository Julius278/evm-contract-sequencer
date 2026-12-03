// SPDX-License-Identifier: Apache-2.0
pragma solidity ^0.8.20;

/*
 * Origin / provenance:
 *   Based on SmartBondContract.sol from finmath-smart-derivative-contract
 *   https://github.com/Julius278/finmath-smart-derivative-contract/blob/main/solidity/derivatives/contracts/sdc/SmartBondContract.sol
 *   (license of the original: CC0-1.0)
 *   Taken over: ISDC (ERC-6123) as product interface; bond states NotIssued, IssuancePhase, Issued,
 *   RedemptionPhase, Defaulted, Matured; transaction types/states (Subscription, SecondaryMarketTrade,
 *   CouponPayment, Redemption / Incepted, InTransfer, Settled, Terminated); subscriptions as inceptTrade
 *   with the issuer and confirmation by the issuer; coupon payment via initiateSettlement within a time
 *   window after the coupon date; settlement through IERC20Settlement with the afterTransfer callback;
 *   holder bookkeeping (addHolderAddress).
 *   Changed: incept/confirm matching via the ERC-6123 hash pattern of SDC.sol (confirming party passes
 *   mirrored position and payment), redemption via initiateSettlement in the RedemptionPhase, payment
 *   failures move the bond to Defaulted without reverting, added Cancelled state, cancelIssuance,
 *   initRedemptionPhase, declareDefault, view functions for the ContractSequencer
 *   (processState, pending trades, suggested confirmTrade arguments, next payment, issuer funding),
 *   sequencer() forwarding to the factory's sequencer reference, and initialize() instead of
 *   constructor arguments so that bonds can be deployed as EIP-1167 clones (EIP-170 size limit).
 */

import "./ISDC.sol";
import "./IERC20Settlement.sol";

/// @notice Anything that references the ContractSequencer of a product (here: the SmartBondFactory).
interface ISequencerReference {
    function sequencer() external view returns (address);
}

/**
 * @title SmartBond - ERC-6123 (ISDC) bond, example product for the ContractSequencer
 * @notice The lifecycle is a finite state machine exposed via processState(). The contract contains
 * no sequencing logic; the separately deployed ContractSequencer derives the possible and the next
 * step from processState() and the view functions below.
 */
contract SmartBond is ISDC {

    enum ProcessState {
        NotIssued,       // 0: terms fixed, issuance not yet opened
        IssuancePhase,   // 1: investors incept subscriptions, the issuer confirms (allocation)
        Issued,          // 2: coupons are paid, units can be traded between holders
        RedemptionPhase, // 3: maturity reached, the notional has to be repaid
        Matured,         // 4: notional repaid (final)
        Defaulted,       // 5: a payment failed or is overdue (final)
        Cancelled        // 6: issuance cancelled before the bond was issued (final)
    }

    enum TransactionType { Subscription, SecondaryMarketTrade, CouponPayment, Redemption }
    enum TransactionState { None, Incepted, InTransfer, Settled, Terminated }

    struct TransactionSpec {
        TransactionType typ;
        address inceptor;
        address confirmer;
        address buyer;
        address seller;
        uint256 notional;
        uint256 paymentAmount;
        int256 position;          // from the inceptor's perspective
        string settlementData;
    }

    struct BondTerms {
        string securityId;
        string securityData;      // product terms; inceptTrade/confirmTrade must reference exactly this
        string currency;
        uint256 issuanceVolume;   // maximum notional in currency units
        uint256 couponRateBps;    // coupon per period in basis points of the notional
        uint256[] couponDates;    // unix timestamps, ascending
        uint256 maturityDate;
        uint256 gracePeriod;      // seconds after a due date before a default can be declared
    }

    event IssuancePhaseStarted();
    event Issued(uint256 totalNotional);
    event RedemptionPhaseStarted();
    event Defaulted(string reason);
    event Cancelled();

    ProcessState public processState;
    bool private initialized;
    address public factory;

    address public issuer;
    IERC20Settlement public settlementToken;
    string public securityId;
    string public securityData;
    string public currency;
    uint256 public issuanceVolume;
    uint256 public couponRateBps;
    uint256 public maturityDate;
    uint256 public gracePeriod;
    uint256[] private couponDates;

    uint256 public couponsPaid;
    uint256 public totalSubscribed;

    address[] private holders;
    mapping(address => uint256) public balanceOf;

    mapping(uint256 => TransactionSpec) private transactionSpecs;
    mapping(uint256 => TransactionState) public transactionStates;
    uint256[] private pendingTrades;

    modifier onlyIssuer() {
        require(msg.sender == issuer, "Only the issuer");
        _;
    }

    /// @dev The implementation itself cannot be initialized; bonds are EIP-1167 clones created by SmartBondFactory.
    constructor() {
        initialized = true;
    }

    function initialize(address _issuer, address _settlementToken, BondTerms memory terms) external {
        require(!initialized, "Already initialized");
        initialized = true;
        factory = msg.sender;
        require(_issuer != address(0) && _settlementToken != address(0), "Issuer and settlement token required");
        require(terms.issuanceVolume > 0, "Issuance volume required");
        for (uint256 i = 0; i < terms.couponDates.length; i++) {
            require(i == 0 || terms.couponDates[i] > terms.couponDates[i - 1], "Coupon dates must be ascending");
            require(terms.couponDates[i] <= terms.maturityDate, "Coupon date after maturity");
        }
        issuer = _issuer;
        settlementToken = IERC20Settlement(_settlementToken);
        securityId = terms.securityId;
        securityData = terms.securityData;
        currency = terms.currency;
        issuanceVolume = terms.issuanceVolume;
        couponRateBps = terms.couponRateBps;
        couponDates = terms.couponDates;
        maturityDate = terms.maturityDate;
        gracePeriod = terms.gracePeriod;
        processState = ProcessState.NotIssued;
    }

    /*
     * Phase transitions of the issuer
     */

    function initIssuancePhase() external onlyIssuer {
        require(processState == ProcessState.NotIssued, "Bond not in state NotIssued");
        processState = ProcessState.IssuancePhase;
        emit IssuancePhaseStarted();
    }

    /// @notice Ends the issuance; subscriptions that were not confirmed are terminated.
    function terminateIssuancePhase() external onlyIssuer {
        require(processState == ProcessState.IssuancePhase, "Bond not in issuance phase");
        require(totalSubscribed > 0, "No subscriptions");
        _terminatePendingTrades("Issuance phase terminated");
        processState = ProcessState.Issued;
        emit Issued(totalSubscribed);
    }

    function cancelIssuance() external onlyIssuer {
        require(processState == ProcessState.NotIssued || processState == ProcessState.IssuancePhase, "Bond already issued");
        _terminatePendingTrades("Issuance cancelled");
        processState = ProcessState.Cancelled;
        emit Cancelled();
    }

    function initRedemptionPhase() external onlyIssuer {
        require(processState == ProcessState.Issued, "Bond not issued");
        require(couponsPaid == couponDates.length, "Open coupons");
        require(block.timestamp >= maturityDate, "Maturity not reached");
        processState = ProcessState.RedemptionPhase;
        emit RedemptionPhaseStarted();
    }

    /// @notice Anybody may declare a default once the next payment is overdue (due date + grace period).
    function declareDefault() external {
        require(processState == ProcessState.Issued || processState == ProcessState.RedemptionPhase, "Bond not live");
        require(block.timestamp > paymentDeadline(), "No payment overdue");
        _default(processState == ProcessState.Issued && couponsPaid < couponDates.length ? "Coupon overdue" : "Redemption overdue");
    }

    /*
     * ISDC: trade inception and confirmation
     * IssuancePhase: subscription = trade with the issuer as seller, confirmed by the issuer (allocation)
     * Issued:        secondary market trade between two parties, confirmed by the counterparty
     */

    function inceptTrade(address _withParty, string memory _tradeData, int _position, int256 _paymentAmount, string memory _initialSettlementData) external override {
        require(processState == ProcessState.IssuancePhase || processState == ProcessState.Issued, "No trading in current state");
        require(msg.sender != _withParty && _withParty != address(0), "Invalid trade party");
        require(_position != 0 && (_position > 0) == (_paymentAmount < 0), "Positive position expects negative payment amount and vice versa");
        require(keccak256(bytes(_tradeData)) == keccak256(bytes(securityData)), "Trade data does not match security data");

        address buyer = _position > 0 ? msg.sender : _withParty;
        address seller = _position > 0 ? _withParty : msg.sender;
        uint256 notional = uint256(_abs(_position));
        TransactionType typ;
        if (processState == ProcessState.IssuancePhase) {
            require(seller == issuer && buyer != issuer, "Issuance phase: only subscriptions with the issuer");
            typ = TransactionType.Subscription;
        } else {
            require(balanceOf[seller] >= notional, "Seller balance insufficient");
            typ = TransactionType.SecondaryMarketTrade;
        }

        uint256 id = uint256(keccak256(abi.encode(msg.sender, _withParty, _tradeData, _position, _paymentAmount, _initialSettlementData)));
        require(transactionStates[id] == TransactionState.None, "Trade already incepted");
        transactionSpecs[id] = TransactionSpec(typ, msg.sender, _withParty, buyer, seller, notional, uint256(_abs(_paymentAmount)), _position, _initialSettlementData);
        transactionStates[id] = TransactionState.Incepted;
        pendingTrades.push(id);
        emit TradeIncepted(msg.sender, _toString(id), _tradeData);
    }

    /// @dev The confirming party passes the trade from its own perspective (mirrored position and payment).
    function confirmTrade(address _withParty, string memory _tradeData, int _position, int256 _paymentAmount, string memory _initialSettlementData) external override {
        uint256 id = uint256(keccak256(abi.encode(_withParty, msg.sender, _tradeData, -_position, -_paymentAmount, _initialSettlementData)));
        require(transactionStates[id] == TransactionState.Incepted, "No pending inception for this trade specification");
        TransactionSpec storage t = transactionSpecs[id];
        if (t.typ == TransactionType.Subscription) {
            require(processState == ProcessState.IssuancePhase, "Bond not in issuance phase");
            require(totalSubscribed + t.notional <= issuanceVolume, "Issuance volume exceeded");
        } else {
            require(processState == ProcessState.Issued, "Bond not issued");
            require(balanceOf[t.seller] >= t.notional, "Seller balance insufficient");
            balanceOf[t.seller] -= t.notional; // locked until the payment is settled
        }
        _removePending(id);
        transactionStates[id] = TransactionState.InTransfer;
        emit TradeConfirmed(msg.sender, _toString(id));
        settlementToken.checkedTransferFrom(t.buyer, t.seller, t.paymentAmount, id);
    }

    /*
     * ISDC: settlement = coupon payment (Issued) or redemption (RedemptionPhase), paid by the issuer
     */

    function initiateSettlement() external override onlyIssuer {
        TransactionType typ;
        uint256 dueDate;
        if (processState == ProcessState.Issued) {
            require(couponsPaid < couponDates.length, "All coupons paid");
            typ = TransactionType.CouponPayment;
            dueDate = couponDates[couponsPaid];
        } else if (processState == ProcessState.RedemptionPhase) {
            typ = TransactionType.Redemption;
            dueDate = maturityDate;
        } else {
            revert("No settlement in current state");
        }
        require(block.timestamp >= dueDate, "Payment not yet due");
        require(block.timestamp <= dueDate + gracePeriod, "Payment overdue");

        uint256 rateBps = typ == TransactionType.CouponPayment ? couponRateBps : 10000;
        (address[] memory from, address[] memory to, uint256[] memory values, uint256 total) = _payments(rateBps);
        uint256 id = uint256(keccak256(abi.encode(address(this), typ, couponsPaid)));
        transactionSpecs[id] = TransactionSpec(typ, msg.sender, address(0), address(0), issuer, 0, total, 0, "");
        transactionStates[id] = TransactionState.InTransfer;
        emit TradeSettlementRequest(securityData, _toString(dueDate));
        emit TradeSettlementPhase();
        settlementToken.checkedBatchTransferFrom(from, to, values, id);
    }

    /// @notice Not used: coupon and redemption amounts are calculated on chain.
    function performSettlement(int256, string memory) external pure override {
        revert("Not supported: settlement amounts are calculated on chain");
    }

    function afterTransfer(uint256 transactionHash, bool success) external override {
        require(msg.sender == address(settlementToken), "Only the settlement token");
        require(transactionStates[transactionHash] == TransactionState.InTransfer, "No transfer in progress");
        TransactionSpec storage t = transactionSpecs[transactionHash];
        transactionStates[transactionHash] = success ? TransactionState.Settled : TransactionState.Terminated;

        if (t.typ == TransactionType.Subscription) {
            if (success) {
                _credit(t.buyer, t.notional);
                totalSubscribed += t.notional;
                emit TradeSettled();
            } else {
                emit TradeTerminated("Subscription payment failed");
            }
        } else if (t.typ == TransactionType.SecondaryMarketTrade) {
            _credit(success ? t.buyer : t.seller, t.notional);
            if (success) {
                emit TradeSettled();
            } else {
                emit TradeTerminated("Trade payment failed");
            }
        } else if (success) {
            if (t.typ == TransactionType.CouponPayment) {
                couponsPaid++;
            } else {
                processState = ProcessState.Matured;
            }
            emit TradeSettled();
        } else {
            _default(t.typ == TransactionType.CouponPayment ? "Coupon payment failed" : "Redemption payment failed");
        }
    }

    function requestTradeTermination(string memory, int256) external pure override {
        revert("Not supported: the bond ends by redemption or default");
    }

    function confirmTradeTermination(string memory, int256) external pure override {
        revert("Not supported: the bond ends by redemption or default");
    }

    /*
     * Views used by the ContractSequencer (single 32-byte return values) and by frontends
     */

    /// @notice The ContractSequencer for this bond, as currently referenced by its factory.
    /// Lets clients ask the product itself where its possible next steps are evaluated.
    function sequencer() external view returns (address) {
        return ISequencerReference(factory).sequencer();
    }

    function couponCount() external view returns (uint256) {
        return couponDates.length;
    }

    function couponDate(uint256 index) external view returns (uint256) {
        return couponDates[index];
    }

    function remainingVolume() external view returns (uint256) {
        return issuanceVolume - totalSubscribed;
    }

    function couponsRemaining() public view returns (uint256) {
        return couponDates.length - couponsPaid;
    }

    /// @return due date of the next payment: next coupon, or maturity once all coupons are paid
    function nextPaymentDate() public view returns (uint256) {
        return couponsPaid < couponDates.length ? couponDates[couponsPaid] : maturityDate;
    }

    function paymentDeadline() public view returns (uint256) {
        return nextPaymentDate() + gracePeriod;
    }

    /// @return amount the issuer has to pay next (coupon or redemption of the outstanding notional)
    function nextPaymentAmount() public view returns (uint256) {
        if (processState == ProcessState.Issued && couponsPaid < couponDates.length) {
            return totalSubscribed * couponRateBps / 10000;
        }
        return totalSubscribed;
    }

    /// @return true if the issuer holds and approved enough settlement tokens for the next payment
    function issuerFunded() external view returns (bool) {
        uint256 amount = nextPaymentAmount();
        return settlementToken.balanceOf(issuer) >= amount && settlementToken.allowance(issuer, address(this)) >= amount;
    }

    function holderCount() external view returns (uint256) {
        return holders.length;
    }

    function holderAt(uint256 index) external view returns (address) {
        return holders[index];
    }

    function pendingTradeCount() external view returns (uint256) {
        return pendingTrades.length;
    }

    /// @return count number of pending trades the account has to confirm
    function pendingConfirmationsFor(address account) external view returns (uint256 count) {
        for (uint256 i = 0; i < pendingTrades.length; i++) {
            if (transactionSpecs[pendingTrades[i]].confirmer == account) count++;
        }
    }

    /// @notice Returns the id and the exact arguments the confirming party has to pass to confirmTrade.
    function pendingTradeAt(uint256 index) external view returns (
        uint256 id, address confirmer, address withParty, string memory tradeData, int256 position, int256 paymentAmount, string memory initialSettlementData
    ) {
        id = pendingTrades[index];
        TransactionSpec storage t = transactionSpecs[id];
        int256 payment = int256(t.paymentAmount);
        return (id, t.confirmer, t.inceptor, securityData, -t.position, t.position > 0 ? payment : -payment, t.settlementData);
    }

    /*
     * Suggested confirmTrade arguments for an account: the first pending trade it has to confirm.
     * Referenced as parameter sources in the workflow, so frontends need no ISDC knowledge to confirm.
     * Return zero values if nothing is pending.
     */

    function confirmationWithParty(address account) external view returns (address) {
        (bool found, TransactionSpec storage t) = _pendingFor(account);
        return found ? t.inceptor : address(0);
    }

    function confirmationPosition(address account) external view returns (int256) {
        (bool found, TransactionSpec storage t) = _pendingFor(account);
        return found ? -t.position : int256(0);
    }

    function confirmationPaymentAmount(address account) external view returns (int256) {
        (bool found, TransactionSpec storage t) = _pendingFor(account);
        if (!found) return 0;
        int256 payment = int256(t.paymentAmount);
        return t.position > 0 ? payment : -payment;
    }

    function confirmationSettlementData(address account) external view returns (string memory) {
        (bool found, TransactionSpec storage t) = _pendingFor(account);
        return found ? t.settlementData : "";
    }

    /*
     * Internals
     */

    function _pendingFor(address account) internal view returns (bool found, TransactionSpec storage t) {
        for (uint256 i = 0; i < pendingTrades.length; i++) {
            t = transactionSpecs[pendingTrades[i]];
            if (t.confirmer == account) return (true, t);
        }
        t = transactionSpecs[0];
        return (false, t);
    }

    function _payments(uint256 rateBps) internal view returns (address[] memory from, address[] memory to, uint256[] memory values, uint256 total) {
        uint256 count = 0;
        for (uint256 i = 0; i < holders.length; i++) {
            if (balanceOf[holders[i]] > 0) count++;
        }
        from = new address[](count);
        to = new address[](count);
        values = new uint256[](count);
        uint256 j = 0;
        for (uint256 i = 0; i < holders.length; i++) {
            uint256 balance = balanceOf[holders[i]];
            if (balance == 0) continue;
            from[j] = issuer;
            to[j] = holders[i];
            values[j] = balance * rateBps / 10000;
            total += values[j];
            j++;
        }
    }

    function _default(string memory reason) internal {
        processState = ProcessState.Defaulted;
        emit Defaulted(reason);
        emit TradeTerminated(reason);
    }

    function _terminatePendingTrades(string memory cause) internal {
        if (pendingTrades.length == 0) return;
        for (uint256 i = 0; i < pendingTrades.length; i++) {
            transactionStates[pendingTrades[i]] = TransactionState.Terminated;
        }
        delete pendingTrades;
        emit TradeTerminated(cause);
    }

    function _removePending(uint256 id) internal {
        for (uint256 i = 0; i < pendingTrades.length; i++) {
            if (pendingTrades[i] == id) {
                pendingTrades[i] = pendingTrades[pendingTrades.length - 1];
                pendingTrades.pop();
                return;
            }
        }
    }

    function _credit(address account, uint256 notional) internal {
        bool known = false;
        for (uint256 i = 0; i < holders.length && !known; i++) {
            known = holders[i] == account;
        }
        if (!known) holders.push(account);
        balanceOf[account] += notional;
    }

    function _abs(int256 x) internal pure returns (int256) {
        return x >= 0 ? x : -x;
    }

    function _toString(uint256 value) internal pure returns (string memory) {
        if (value == 0) return "0";
        uint256 digits;
        for (uint256 v = value; v != 0; v /= 10) digits++;
        bytes memory buffer = new bytes(digits);
        while (value != 0) {
            buffer[--digits] = bytes1(uint8(48 + value % 10));
            value /= 10;
        }
        return string(buffer);
    }
}
