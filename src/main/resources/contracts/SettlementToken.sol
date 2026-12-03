// SPDX-License-Identifier: Apache-2.0
pragma solidity ^0.8.20;

/*
 * Origin / provenance:
 *   Own implementation of IERC20Settlement (ERC-6123 settlement token interface, copied from
 *   finmath-smart-derivative-contract, see IERC20Settlement.sol). Modelled after ERC20Settlement.sol
 *   https://github.com/Julius278/finmath-smart-derivative-contract/blob/main/solidity/derivatives/contracts/sdc/ERC20Settlement.sol
 *   (check transfer, then call back ISDC.afterTransfer with a success flag), but not copied:
 *   - no single fixed SDC address: the calling contract is the one called back, and it can only move
 *     its own balance or amounts that were approved to it (allowance), so any number of products can use the token
 *   - transfers are taken from the payer (the original transfers from the token contract via this.transfer)
 *   - a failed check reports success=false exactly once instead of continuing with the transfer
 */

import "@openzeppelin/contracts/token/ERC20/ERC20.sol";
import "./IERC20Settlement.sol";
import "./ISDC.sol";

contract SettlementToken is ERC20, IERC20Settlement {

    address public minter;

    constructor(string memory name_, string memory symbol_) ERC20(name_, symbol_) {
        minter = msg.sender;
    }

    function decimals() public pure override returns (uint8) {
        return 0; // amounts are whole currency units in the examples
    }

    function mint(address to, uint256 amount) external {
        require(msg.sender == minter, "Only minter");
        _mint(to, amount);
    }

    function checkedTransfer(address to, uint256 value, uint256 transactionID) external {
        bool ok = balanceOf(msg.sender) >= value;
        if (ok) {
            _transfer(msg.sender, to, value);
        }
        ISDC(msg.sender).afterTransfer(transactionID, ok);
    }

    function checkedTransferFrom(address from, address to, uint256 value, uint256 transactionID) external {
        bool ok = balanceOf(from) >= value && allowance(from, msg.sender) >= value;
        if (ok) {
            _spendAllowance(from, msg.sender, value);
            _transfer(from, to, value);
        }
        ISDC(msg.sender).afterTransfer(transactionID, ok);
    }

    function checkedBatchTransfer(address[] memory to, uint256[] memory values, uint256 transactionID) external {
        require(to.length == values.length, "Array length mismatch");
        uint256 total = 0;
        for (uint256 i = 0; i < values.length; i++) {
            total += values[i];
        }
        bool ok = balanceOf(msg.sender) >= total;
        if (ok) {
            for (uint256 i = 0; i < to.length; i++) {
                _transfer(msg.sender, to[i], values[i]);
            }
        }
        ISDC(msg.sender).afterTransfer(transactionID, ok);
    }

    function checkedBatchTransferFrom(address[] memory from, address[] memory to, uint256[] memory values, uint256 transactionID) external {
        require(from.length == to.length && to.length == values.length, "Array length mismatch");
        bool ok = true;
        for (uint256 i = 0; i < from.length && ok; i++) {
            uint256 required = 0;
            for (uint256 j = 0; j < from.length; j++) {
                if (from[j] == from[i]) required += values[j];
            }
            ok = balanceOf(from[i]) >= required && allowance(from[i], msg.sender) >= required;
        }
        if (ok) {
            for (uint256 i = 0; i < to.length; i++) {
                _spendAllowance(from[i], msg.sender, values[i]);
                _transfer(from[i], to[i], values[i]);
            }
        }
        ISDC(msg.sender).afterTransfer(transactionID, ok);
    }
}
