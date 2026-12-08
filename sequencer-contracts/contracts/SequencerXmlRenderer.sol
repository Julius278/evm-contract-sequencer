// SPDX-License-Identifier: Apache-2.0
pragma solidity ^0.8.20;

/*
 * Origin / provenance:
 *   Own implementation for this repository (no copied code). Output format in the style of the
 *   ERC-8100 product term templates of finmath-smart-derivative-contract (evmstate:call attributes),
 *   e.g. solidity/examples/erc8100-products/resources/interest-rate-swap-product-terms-template.xml.
 *   The date conversion follows the public-domain days-to-civil algorithm by Howard Hinnant.
 */

import "./IContractSequencer.sol";
import "./ISequencerXmlRenderer.sol";

/**
 * @title SequencerXmlRenderer - renders a ContractSequencer result as XML on chain
 * @notice Separate contract so that it can be replaced (ContractSequencer.setXmlRenderer) and so that
 * the sequencer stays below the EIP-170 size limit. Every value read from the product carries its
 * evmstate:call; suggested parameter values are decoded by their ABI type.
 *
 * The XML is written into one growing memory buffer (amortized doubling, word-wise copies) instead of
 * repeated string.concat. string.concat copies the whole document on every append, so its memory and gas
 * grow quadratically with the size of the XML; the buffer keeps them linear.
 */
contract SequencerXmlRenderer is ISequencerXmlRenderer {

    string public constant VERSION = "1.8.0";

    bytes16 private constant HEX = "0123456789abcdef";

    /// @dev Growing output buffer: data.length is the capacity (always >= len + 32), len the bytes written.
    struct Buffer {
        bytes data;
        uint256 len;
    }

    /// @param onlyEnabled true: steps that are not enabled for the caller are left out (lifecycle, state,
    /// status and next step are unchanged); false: every step offered in the current state is rendered
    function render(address sequencer, address target, address caller, bool onlyEnabled) external view override returns (string memory) {
        (, , , string[] memory stateNames, uint256 finalStateMask, , ) = IContractSequencer(sequencer).describe(target);
        return _render(sequencer, stateNames, finalStateMask, IContractSequencer(sequencer).evaluate(target, caller), onlyEnabled);
    }

    /// @notice render() with an explicitly chosen workflow; the target needs no binding in the sequencer
    function renderWith(address sequencer, string calldata workflowId, address target, address caller, bool onlyEnabled)
        external view override returns (string memory)
    {
        (, , , string[] memory stateNames, uint256 finalStateMask, , ) = IContractSequencer(sequencer).describeWorkflow(workflowId);
        return _render(sequencer, stateNames, finalStateMask,
            IContractSequencer(sequencer).evaluateWith(workflowId, target, caller), onlyEnabled);
    }

    function _render(address sequencer, string[] memory stateNames, uint256 finalStateMask,
        IContractSequencer.SequencerResult memory r, bool onlyEnabled) internal pure returns (string memory)
    {
        Buffer memory b = Buffer(new bytes(4096), 0);
        _head(b, sequencer, r, onlyEnabled);
        _lifecycle(b, stateNames, finalStateMask, r.state);
        _body(b, r, onlyEnabled);
        return _finish(b);
    }

    function _head(Buffer memory b, address sequencer, IContractSequencer.SequencerResult memory r, bool onlyEnabled) internal pure {
        _add(b, '<?xml version="1.0" encoding="UTF-8"?>\n'
            '<seq:sequencerResult xmlns:seq="urn:evm-contract-sequencer:result:1.0" xmlns:evmstate="urn:evm:state:1.0"'
            ' sequencer="');
        _add(b, _addr(sequencer));
        _add(b, '" workflow="');
        _esc(b, r.workflowId);
        _add(b, '" workflowName="');
        _esc(b, r.workflowName);
        _add(b, '" target="');
        _add(b, _addr(r.target));
        _add(b, '"');
        if (r.caller != address(0)) {
            _add(b, ' caller="');
            _add(b, _addr(r.caller));
            _add(b, '"');
        }
        _add(b, ' timestamp="');
        _add(b, _iso(r.timestamp));
        _add(b, onlyEnabled ? '" onlyEnabled="true">\n' : '">\n');
    }

    /// @dev All states of the workflow, e.g. for a lifecycle timeline
    function _lifecycle(Buffer memory b, string[] memory names, uint256 finalMask, uint8 current) internal pure {
        _add(b, '    <seq:lifecycle>\n');
        for (uint256 i = 0; i < names.length; i++) {
            _add(b, '        <seq:stateDef value="');
            _add(b, _uint(i));
            _add(b, '" name="');
            _esc(b, names[i]);
            _add(b, '" final="');
            _add(b, _bool((finalMask >> i) & 1 == 1));
            _add(b, '" current="');
            _add(b, _bool(i == current));
            _add(b, '"/>\n');
        }
        _add(b, '    </seq:lifecycle>\n');
    }

    function _body(Buffer memory b, IContractSequencer.SequencerResult memory r, bool onlyEnabled) internal pure {
        _add(b, '    <seq:state evmstate:call="');
        _esc(b, r.stateCall);
        _add(b, '" value="');
        _add(b, _uint(r.state));
        _add(b, '" name="');
        _esc(b, r.stateName);
        _add(b, '" final="');
        _add(b, _bool(r.finalState));
        _add(b, '"/>\n    <seq:status>');
        _add(b, _status(r.status));
        _add(b, '</seq:status>\n');
        if (r.hasNextStep) {
            _add(b, '    <seq:nextStep ref="');
            _esc(b, r.steps[r.nextStep].id);
            _add(b, '" transact="');
            _esc(b, r.steps[r.nextStep].transact);
            _add(b, '"/>\n');
        }
        _add(b, '    <seq:steps>\n');
        for (uint256 i = 0; i < r.steps.length; i++) {
            if (onlyEnabled && !r.steps[i].enabled) continue;
            _step(b, r.steps[i], r.hasNextStep && r.nextStep == i);
        }
        _add(b, '    </seq:steps>\n</seq:sequencerResult>\n');
    }

    function _step(Buffer memory b, IContractSequencer.StepResult memory s, bool isNext) internal pure {
        _add(b, '        <seq:step id="');
        _esc(b, s.id);
        _add(b, '" label="');
        _esc(b, s.label);
        _add(b, '" transact="');
        _esc(b, s.transact);
        _add(b, '" to="');
        _esc(b, s.toStateName);
        _add(b, '" enabled="');
        _add(b, _bool(s.enabled));
        _add(b, '" next="');
        _add(b, _bool(isNext));
        _add(b, '" optional="');
        _add(b, _bool(s.optional));
        // contract to send the transaction to: the product, or the contract read with evmstate:callee
        _add(b, '" callee="');
        if (s.callee != address(0)) _add(b, _addr(s.callee));
        if (bytes(s.calleeCall).length > 0) {
            _add(b, '" evmstate:callee="');
            _esc(b, s.calleeCall);
        }
        _add(b, '">\n');
        for (uint256 i = 0; i < s.params.length; i++) {
            _param(b, s.params[i], "            ");
        }
        if (bytes(s.api.method).length > 0) {
            _api(b, s.api);
        }
        if (s.allowedRoles.length > 0) {
            _add(b, '            <seq:roles checked="');
            _add(b, _bool(s.roleChecked));
            if (s.roleChecked) {
                _add(b, '" satisfied="');
                _add(b, _bool(s.roleSatisfied));
            }
            _add(b, '">\n');
            for (uint256 i = 0; i < s.allowedRoles.length; i++) {
                _add(b, '                <seq:role>');
                _esc(b, s.allowedRoles[i]);
                _add(b, '</seq:role>\n');
            }
            _add(b, '            </seq:roles>\n');
        }
        for (uint256 i = 0; i < s.guards.length; i++) {
            _guard(b, s.guards[i]);
        }
        _add(b, '        </seq:step>\n');
    }

    /// @dev optional API endpoint of the step, in addition to the transaction, with its own parameters
    function _api(Buffer memory b, IContractSequencer.ApiResult memory a) internal pure {
        _add(b, '            <seq:api method="');
        _esc(b, a.method);
        _add(b, '" url="');
        _esc(b, a.url);
        _add(b, '"');
        if (bytes(a.description).length > 0) {
            _add(b, ' description="');
            _esc(b, a.description);
            _add(b, '"');
        }
        if (a.params.length == 0) {
            _add(b, "/>\n");
            return;
        }
        _add(b, ">\n");
        for (uint256 i = 0; i < a.params.length; i++) {
            _param(b, a.params[i], "                ");
        }
        _add(b, '            </seq:api>\n');
    }

    function _param(Buffer memory b, IContractSequencer.ParamResult memory p, string memory indent) internal pure {
        _add(b, indent);
        _add(b, '<seq:param type="');
        _esc(b, p.paramType);
        _add(b, '" name="');
        _esc(b, p.name);
        _add(b, '"');
        bytes32 source = keccak256(bytes(p.source));
        if (bytes(p.source).length > 0 && source != keccak256("constant") && source != keccak256("$self")) {
            _add(b, ' evmstate:call="');
            _esc(b, p.source);
            _add(b, '"');
            if (p.onCallee) _add(b, ' on="callee"');
        }
        if (p.byReference) _add(b, ' reference="true"');
        if (p.required) _add(b, ' required="true"');
        if (p.readOnly) _add(b, ' readonly="true"');
        if (p.hasValue) {
            _add(b, ' value="');
            _esc(b, _decode(p.paramType, p.value));
            _add(b, '"');
        }
        if (bytes(p.description).length == 0) {
            _add(b, '/>\n');
        } else {
            _add(b, '>');
            _esc(b, p.description);
            _add(b, '</seq:param>\n');
        }
    }

    function _guard(Buffer memory b, IContractSequencer.GuardResult memory g) internal pure {
        string memory kind = g.operandKind == 2 ? "timestamp" : g.operandKind == 1 ? "address" : _returnType(g.call);
        string memory expected = _format(g.expected, kind);
        _add(b, '            <seq:guard evmstate:call="');
        _esc(b, g.call);
        if (g.onCallee) _add(b, '" on="callee');
        _add(b, '" op="');
        _add(b, _op(g.op));
        _add(b, '" value="');
        _add(b, g.operandKind == 0 ? expected : g.operandKind == 1 ? "$caller" : "$now");
        _add(b, '" actual="');
        if (g.readable) _add(b, _format(g.actual, kind));
        _add(b, '"');
        if (g.operandKind != 0) {
            _add(b, ' expected="');
            _add(b, expected);
            _add(b, '"');
        }
        _add(b, ' satisfied="');
        _add(b, _bool(g.satisfied));
        _add(b, '">');
        _esc(b, g.description);
        _add(b, '</seq:guard>\n');
    }

    /*
     * Output buffer
     */

    function _add(Buffer memory b, string memory s) internal pure {
        _addRange(b, s, 0, bytes(s).length);
    }

    /// @dev Appends n bytes of s starting at offset. Copies whole 32-byte words: up to 31 bytes behind the end
    /// may be overwritten, which is fine because the capacity always exceeds len by at least 32 bytes and
    /// these bytes are not yet in use.
    function _addRange(Buffer memory b, string memory s, uint256 offset, uint256 n) internal pure {
        if (n == 0) return;
        _reserve(b, n);
        bytes memory data = b.data;
        uint256 len = b.len;
        assembly ("memory-safe") {
            let dst := add(add(data, 32), len)
            let src := add(add(s, 32), offset)
            for { let i := 0 } lt(i, n) { i := add(i, 32) } {
                mstore(add(dst, i), mload(add(src, i)))
            }
        }
        b.len = len + n;
    }

    /// @dev Grows the buffer (doubling) so that n more bytes plus a 32-byte word fit.
    function _reserve(Buffer memory b, uint256 n) internal pure {
        uint256 needed = b.len + n + 32;
        if (needed <= b.data.length) return;
        uint256 capacity = b.data.length * 2;
        if (capacity < needed) capacity = needed;
        bytes memory grown = new bytes(capacity);
        bytes memory old = b.data;
        uint256 len = b.len;
        assembly ("memory-safe") {
            let dst := add(grown, 32)
            let src := add(old, 32)
            for { let i := 0 } lt(i, len) { i := add(i, 32) } {
                mstore(add(dst, i), mload(add(src, i)))
            }
        }
        b.data = grown;
    }

    /// @dev Cuts the buffer to the written length (the unused capacity stays allocated but is not returned).
    function _finish(Buffer memory b) internal pure returns (string memory out) {
        bytes memory data = b.data;
        uint256 len = b.len;
        assembly ("memory-safe") {
            mstore(data, len)
        }
        out = string(data);
    }

    /// @dev Appends s with XML escaping of & < > " '. The runs between these characters are copied as a whole;
    /// the search runs in assembly (a Solidity byte loop costs several hundred gas per character).
    function _esc(Buffer memory b, string memory s) internal pure {
        uint256 n = bytes(s).length;
        uint256 start = 0;
        while (true) {
            uint256 i = _nextSpecial(s, start);
            _addRange(b, s, start, i - start);
            if (i == n) return;
            bytes1 c = bytes(s)[i];
            _add(b, c == "&" ? "&amp;" : c == "<" ? "&lt;" : c == ">" ? "&gt;" : c == '"' ? "&quot;" : "&apos;");
            start = i + 1;
        }
    }

    /// @dev Index of the first & < > " ' in s at or after from, or the length of s. Each 32-byte word is
    /// checked at once with the "has zero byte" bit trick on word XOR pattern (exact for "some byte matches");
    /// in the last partial word, the bytes behind the end are replaced by "A" first. Only within a word with a
    /// match are bytes checked one by one (bits 0x22, 0x26, 0x27, 0x3c, 0x3e of the mask).
    function _nextSpecial(string memory s, uint256 from) internal pure returns (uint256 index) {
        assembly ("memory-safe") {
            let ones := 0x0101010101010101010101010101010101010101010101010101010101010101
            let highs := 0x8080808080808080808080808080808080808080808080808080808080808080
            let base := add(s, 32)
            let n := mload(s)
            for { index := from } lt(index, n) { index := add(index, 32) } {
                let w := mload(add(base, index))
                let rest := sub(n, index)
                if lt(rest, 32) {
                    let keep := not(shr(mul(rest, 8), not(0)))
                    w := or(and(w, keep), and(not(keep), 0x4141414141414141414141414141414141414141414141414141414141414141))
                }
                let x := xor(w, 0x2222222222222222222222222222222222222222222222222222222222222222)
                let hit := and(and(sub(x, ones), not(x)), highs)
                x := xor(w, 0x2626262626262626262626262626262626262626262626262626262626262626)
                hit := or(hit, and(and(sub(x, ones), not(x)), highs))
                x := xor(w, 0x2727272727272727272727272727272727272727272727272727272727272727)
                hit := or(hit, and(and(sub(x, ones), not(x)), highs))
                x := xor(w, 0x3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c)
                hit := or(hit, and(and(sub(x, ones), not(x)), highs))
                x := xor(w, 0x3e3e3e3e3e3e3e3e3e3e3e3e3e3e3e3e3e3e3e3e3e3e3e3e3e3e3e3e3e3e3e3e)
                hit := or(hit, and(and(sub(x, ones), not(x)), highs))
                if hit {
                    for { } 1 { index := add(index, 1) } {
                        if and(shr(byte(0, mload(add(base, index))), 0x500000c400000000), 1) {
                            break
                        }
                    }
                    break
                }
            }
            if gt(index, n) {
                index := n
            }
        }
    }

    /*
     * Value formatting
     */

    function _decode(string memory paramType, bytes memory value) internal pure returns (string memory) {
        bytes32 t = keccak256(bytes(paramType));
        if (t == keccak256("address")) return _addr(abi.decode(value, (address)));
        if (t == keccak256("bool")) return _bool(abi.decode(value, (bool)));
        if (t == keccak256("string")) return abi.decode(value, (string));
        if (_startsWith(paramType, "uint")) return _uint(abi.decode(value, (uint256)));
        if (_startsWith(paramType, "int")) return _int(abi.decode(value, (int256)));
        if (t == keccak256("bytes")) return _hex(abi.decode(value, (bytes)));
        uint256 n = _fixedBytesLength(paramType);
        if (n > 0 && value.length >= 32) {
            // bytesN is left-aligned in its 32-byte word: only the first N bytes are the value
            bytes memory fixedValue = new bytes(n);
            for (uint256 i = 0; i < n; i++) fixedValue[i] = value[i];
            return _hex(fixedValue);
        }
        return _hex(value);
    }

    /// @dev N for "bytes1".."bytes32", 0 for any other type
    function _fixedBytesLength(string memory paramType) internal pure returns (uint256 n) {
        bytes memory t = bytes(paramType);
        if (t.length < 6 || t.length > 7 || !_startsWith(paramType, "bytes")) return 0;
        for (uint256 i = 5; i < t.length; i++) {
            if (t[i] < "0" || t[i] > "9") return 0;
            n = n * 10 + uint8(t[i]) - 48;
        }
        if (n > 32) return 0;
    }

    function _format(uint256 value, string memory kind) internal pure returns (string memory) {
        bytes32 k = keccak256(bytes(kind));
        if (k == keccak256("address")) return _addr(address(uint160(value)));
        if (k == keccak256("bool")) return _bool(value != 0);
        if (k == keccak256("timestamp")) return _iso(value);
        if (k == keccak256("bytes32")) return _hex(abi.encodePacked(value));
        return _uint(value);
    }

    /// @dev "name(inputs)(outputs)" -> outputs
    function _returnType(string memory call) internal pure returns (string memory) {
        bytes memory b = bytes(call);
        uint256 start = b.length;
        while (start > 0 && b[start - 1] != "(") start--;
        if (start == 0 || b.length == 0) return "";
        bytes memory out = new bytes(b.length - 1 - start);
        for (uint256 i = 0; i < out.length; i++) out[i] = b[start + i];
        return string(out);
    }

    function _op(uint8 op) internal pure returns (string memory) {
        if (op == 0) return "eq";
        if (op == 1) return "neq";
        if (op == 2) return "gt";
        if (op == 3) return "gte";
        if (op == 4) return "lt";
        return "lte";
    }

    function _status(uint8 status) internal pure returns (string memory) {
        if (status == 0) return "ACTION_AVAILABLE";
        if (status == 1) return "WAITING_FOR_OTHER_PARTY";
        if (status == 2) return "WAITING_FOR_CONDITION";
        return "FINAL";
    }

    function _bool(bool v) internal pure returns (string memory) {
        return v ? "true" : "false";
    }

    function _uint(uint256 value) internal pure returns (string memory) {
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

    function _int(int256 value) internal pure returns (string memory) {
        if (value >= 0) return _uint(uint256(value));
        return string.concat("-", _uint(value == type(int256).min ? uint256(type(int256).max) + 1 : uint256(-value)));
    }

    function _pad(uint256 value, uint256 width) internal pure returns (string memory s) {
        s = _uint(value);
        while (bytes(s).length < width) s = string.concat("0", s);
    }

    /// @dev ISO-8601 UTC; values beyond year 9999 are printed as plain numbers
    function _iso(uint256 ts) internal pure returns (string memory) {
        if (ts >= 253402300800) return _uint(ts);
        uint256 z = ts / 86400 + 719468;
        uint256 era = z / 146097;
        uint256 doe = z - era * 146097;
        uint256 yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365;
        uint256 doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
        uint256 mp = (5 * doy + 2) / 153;
        uint256 d = doy - (153 * mp + 2) / 5 + 1;
        uint256 m = mp < 10 ? mp + 3 : mp - 9;
        uint256 y = yoe + era * 400 + (m <= 2 ? 1 : 0);
        uint256 secs = ts % 86400;
        return string.concat(_pad(y, 4), "-", _pad(m, 2), "-", _pad(d, 2), "T",
            _pad(secs / 3600, 2), ":", _pad((secs / 60) % 60, 2), ":", _pad(secs % 60, 2), "Z");
    }

    function _addr(address a) internal pure returns (string memory) {
        return _hex(abi.encodePacked(a));
    }

    function _hex(bytes memory data) internal pure returns (string memory) {
        bytes memory out = new bytes(2 + data.length * 2);
        out[0] = "0";
        out[1] = "x";
        for (uint256 i = 0; i < data.length; i++) {
            out[2 + i * 2] = HEX[uint8(data[i]) >> 4];
            out[3 + i * 2] = HEX[uint8(data[i]) & 0x0f];
        }
        return string(out);
    }

    function _startsWith(string memory s, string memory prefix) internal pure returns (bool) {
        bytes memory a = bytes(s);
        bytes memory p = bytes(prefix);
        if (a.length < p.length) return false;
        for (uint256 i = 0; i < p.length; i++) {
            if (a[i] != p[i]) return false;
        }
        return true;
    }
}
