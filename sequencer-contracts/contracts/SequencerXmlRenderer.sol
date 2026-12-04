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
 */
contract SequencerXmlRenderer is ISequencerXmlRenderer {

    string public constant VERSION = "1.2.0";

    bytes16 private constant HEX = "0123456789abcdef";

    /// @param onlyEnabled true: steps that are not enabled for the caller are left out (lifecycle, state,
    /// status and next step are unchanged); false: every step offered in the current state is rendered
    function render(address sequencer, address target, address caller, bool onlyEnabled) external view override returns (string memory) {
        (, , , string[] memory stateNames, uint256 finalStateMask, , ) = IContractSequencer(sequencer).describe(target);
        IContractSequencer.SequencerResult memory r = IContractSequencer(sequencer).evaluate(target, caller);
        return string.concat(_head(sequencer, r, onlyEnabled), _lifecycle(stateNames, finalStateMask, r.state), _body(r, onlyEnabled));
    }

    function _head(address sequencer, IContractSequencer.SequencerResult memory r, bool onlyEnabled) internal pure returns (string memory) {
        return string.concat(
            '<?xml version="1.0" encoding="UTF-8"?>\n',
            '<seq:sequencerResult xmlns:seq="urn:evm-contract-sequencer:result:1.0" xmlns:evmstate="urn:evm:state:1.0"',
            ' sequencer="', _addr(sequencer), '" workflow="', _esc(r.workflowId), '" workflowName="', _esc(r.workflowName),
            '" target="', _addr(r.target), '"',
            r.caller == address(0) ? "" : string.concat(' caller="', _addr(r.caller), '"'),
            ' timestamp="', _iso(r.timestamp), '"',
            onlyEnabled ? ' onlyEnabled="true"' : "", '>\n'
        );
    }

    /// @dev All states of the workflow, e.g. for a lifecycle timeline
    function _lifecycle(string[] memory names, uint256 finalMask, uint8 current) internal pure returns (string memory out) {
        out = '    <seq:lifecycle>\n';
        for (uint256 i = 0; i < names.length; i++) {
            out = string.concat(out, '        <seq:stateDef value="', _uint(i), '" name="', _esc(names[i]),
                '" final="', _bool((finalMask >> i) & 1 == 1), '" current="', _bool(i == current), '"/>\n');
        }
        out = string.concat(out, '    </seq:lifecycle>\n');
    }

    function _body(IContractSequencer.SequencerResult memory r, bool onlyEnabled) internal pure returns (string memory) {
        string memory state = string.concat(
            '    <seq:state evmstate:call="', _esc(r.stateCall), '" value="', _uint(r.state), '" name="', _esc(r.stateName),
            '" final="', _bool(r.finalState), '"/>\n',
            '    <seq:status>', _status(r.status), '</seq:status>\n'
        );
        string memory next = r.hasNextStep
            ? string.concat('    <seq:nextStep ref="', _esc(r.steps[r.nextStep].id), '" transact="', _esc(r.steps[r.nextStep].transact), '"/>\n')
            : "";
        string memory steps = "";
        for (uint256 i = 0; i < r.steps.length; i++) {
            if (onlyEnabled && !r.steps[i].enabled) continue;
            steps = string.concat(steps, _step(r.steps[i], r.hasNextStep && r.nextStep == i));
        }
        return string.concat(state, next, '    <seq:steps>\n', steps, '    </seq:steps>\n</seq:sequencerResult>\n');
    }

    function _step(IContractSequencer.StepResult memory s, bool isNext) internal pure returns (string memory out) {
        out = string.concat(
            '        <seq:step id="', _esc(s.id), '" label="', _esc(s.label), '" transact="', _esc(s.transact),
            '" to="', _esc(s.toStateName), '" enabled="', _bool(s.enabled), '" next="', _bool(isNext),
            '" optional="', _bool(s.optional), '">\n'
        );
        for (uint256 i = 0; i < s.params.length; i++) {
            out = string.concat(out, _param(s.params[i], "            "));
        }
        if (bytes(s.api.method).length > 0) {
            out = string.concat(out, _api(s.api));
        }
        if (s.allowedRoles.length > 0) {
            string memory roles = "";
            for (uint256 i = 0; i < s.allowedRoles.length; i++) {
                roles = string.concat(roles, '                <seq:role>', _esc(s.allowedRoles[i]), '</seq:role>\n');
            }
            out = string.concat(out,
                '            <seq:roles checked="', _bool(s.roleChecked), '"',
                s.roleChecked ? string.concat(' satisfied="', _bool(s.roleSatisfied), '"') : "", '>\n',
                roles, '            </seq:roles>\n');
        }
        for (uint256 i = 0; i < s.guards.length; i++) {
            out = string.concat(out, _guard(s.guards[i]));
        }
        out = string.concat(out, '        </seq:step>\n');
    }

    /// @dev optional API endpoint of the step, in addition to the transaction, with its own parameters
    function _api(IContractSequencer.ApiResult memory a) internal pure returns (string memory out) {
        out = string.concat('            <seq:api method="', _esc(a.method), '" url="', _esc(a.url), '"',
            bytes(a.description).length > 0 ? string.concat(' description="', _esc(a.description), '"') : "",
            a.params.length == 0 ? "/>\n" : ">\n");
        if (a.params.length == 0) return out;
        for (uint256 i = 0; i < a.params.length; i++) {
            out = string.concat(out, _param(a.params[i], "                "));
        }
        out = string.concat(out, '            </seq:api>\n');
    }

    function _param(IContractSequencer.ParamResult memory p, string memory indent) internal pure returns (string memory) {
        bool read = bytes(p.source).length > 0 && keccak256(bytes(p.source)) != keccak256("constant");
        string memory attrs = string.concat(
            indent, '<seq:param type="', _esc(p.paramType), '" name="', _esc(p.name), '"',
            read ? string.concat(' evmstate:call="', _esc(p.source), '"') : "",
            p.byReference ? ' reference="true"' : "",
            p.required ? ' required="true"' : "",
            p.hasValue ? string.concat(' value="', _esc(_decode(p.paramType, p.value)), '"') : ""
        );
        return bytes(p.description).length == 0
            ? string.concat(attrs, '/>\n')
            : string.concat(attrs, '>', _esc(p.description), '</seq:param>\n');
    }

    function _guard(IContractSequencer.GuardResult memory g) internal pure returns (string memory) {
        string memory kind = g.operandKind == 2 ? "timestamp" : g.operandKind == 1 ? "address" : _returnType(g.call);
        string memory expected = _format(g.expected, kind);
        return string.concat(
            '            <seq:guard evmstate:call="', _esc(g.call), '" op="', _op(g.op), '" value="',
            g.operandKind == 0 ? expected : g.operandKind == 1 ? "$caller" : "$now",
            '" actual="', g.readable ? _format(g.actual, kind) : "", '"',
            g.operandKind == 0 ? "" : string.concat(' expected="', expected, '"'),
            ' satisfied="', _bool(g.satisfied), '">', _esc(g.description), '</seq:guard>\n'
        );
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
        return _hex(value);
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

    /// @dev XML escaping of & < > " '
    function _esc(string memory s) internal pure returns (string memory) {
        bytes memory b = bytes(s);
        uint256 extra = 0;
        for (uint256 i = 0; i < b.length; i++) {
            bytes1 c = b[i];
            if (c == "&") extra += 4;
            else if (c == "<" || c == ">") extra += 3;
            else if (c == '"' || c == "'") extra += 5;
        }
        if (extra == 0) return s;
        bytes memory out = new bytes(b.length + extra);
        uint256 j = 0;
        for (uint256 i = 0; i < b.length; i++) {
            bytes1 c = b[i];
            bytes memory rep = c == "&" ? bytes("&amp;") : c == "<" ? bytes("&lt;") : c == ">" ? bytes("&gt;")
                : c == '"' ? bytes("&quot;") : c == "'" ? bytes("&apos;") : bytes("");
            if (rep.length == 0) {
                out[j++] = c;
            } else {
                for (uint256 k = 0; k < rep.length; k++) out[j++] = rep[k];
            }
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
