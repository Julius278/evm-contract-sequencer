# Workflow XML format (ContractSequencer)

Namespaces:

| Prefix | URI | Used for |
|---|---|---|
| `wf` | `urn:evm-contract-sequencer:workflow:1.0` | workflow elements |
| `evmstate` | `urn:evm:state:1.0` | reads on the product, notation of the ERC-8100 product term templates |

Read notation (`evmstate:call`): `functionName(inputTypes)(outputTypes)`, e.g. `balanceOf(address)(uint256)`,
`processState()(uint8)`. No spaces, canonical ABI types.

## Structure

```xml
<?xml version="1.0" encoding="UTF-8"?>
<!-- Workflow definition of <Contract> (<file>, <version/commit>) -->
<wf:workflow xmlns:wf="urn:evm-contract-sequencer:workflow:1.0"
             xmlns:evmstate="urn:evm:state:1.0"
             id="my-product" name="My Product">

    <wf:state evmstate:call="processState()(uint8)">
        <wf:value index="0" name="Draft"/>
        <wf:value index="1" name="Active"/>
        <wf:value index="2" name="Closed" final="true"/>
    </wf:state>

    <wf:roles>                                   <!-- optional -->
        <wf:role name="owner" evmstate:call="owner()(address)" op="eq" value="$caller"
                 description="Caller is the owner"/>
    </wf:roles>

    <wf:steps>
        <wf:step id="activate" label="Activate" from="Draft" to="Active" roles="owner"
                 transact="activate(uint256)">
            <wf:param type="uint256" name="limit" description="Upper limit in token units"/>
            <wf:guard evmstate:call="configured()(bool)" op="eq" value="true"
                      description="Product is configured"/>
        </wf:step>
    </wf:steps>
</wf:workflow>
```

## Elements and attributes

### `wf:workflow`
| Attribute | Required | Meaning |
|---|---|---|
| `id` | yes | unique workflow id (binding key in the sequencer), lower-case-with-dashes |
| `name` | yes | display name |

### `wf:state`
| Attribute / child | Required | Meaning |
|---|---|---|
| `evmstate:call` | yes | view returning the state as one 32-byte value (enum → `uint8`) |
| `wf:value index name [final]` | yes, ≥ 1 | one per state; `index` = returned value, must be 0..n-1 in document order; `final="true"` for end states; at most 256 states |

### `wf:role` (inside `wf:roles`)
A condition on the caller. `name` is referenced by `wf:step roles`. At most 256 roles.
Attributes as for conditions (below) plus `name` and optional `description`.

### `wf:step`
| Attribute | Required | Meaning |
|---|---|---|
| `id` | yes | unique step id |
| `label` | no (default `id`) | display text |
| `from` | yes | state name(s) in which the step is offered, space separated |
| `to` | yes | target state name (same as `from` if the state does not change) |
| `roles` | no | role names, space separated; any of them suffices; omitted = anybody |
| `optional` | no | `true`: listed and executable, but never proposed as next step |
| `transact` | yes | canonical signature of the function to send, e.g. `confirmTrade(address,string,int256,int256,string)` |

Children: `wf:param` (exactly one per input of `transact`, same order and types), `wf:guard` (0..n),
`wf:api` (0..1).

Steps are evaluated in document order. The **next step** is the first step that is enabled for the caller
and not optional. A step is enabled if all guards are satisfied and (if a caller is given) one of its
roles is satisfied.

### Conditions (`wf:role`, `wf:guard`)
`<evmstate:call>(arg) <op> <value>`

| Attribute | Required | Meaning |
|---|---|---|
| `evmstate:call` | yes | view on the product returning **one 32-byte value**: `uint*`, `int*` (compared as unsigned), `bool`, `address`, `bytes32` |
| `arg` | if the view has one input | `$caller` or a number; at most one input |
| `op` | no (default `eq`) | `eq`, `neq`, `gt`, `gte`, `lt`, `lte` (unsigned 256-bit comparison) |
| `value` | no (default `true`) | number (decimal or `0x` hex), `true`, `false`, an address, `$caller` (the account asking), `$now` (block timestamp) |
| `description` | recommended | short text shown to the user, e.g. "Coupon date reached" |

### `wf:param`
| Attribute | Required | Meaning |
|---|---|---|
| `type` | yes | ABI type of the input (`address`, `uint256`, `int256`, `bool`, `string`, `bytes`, `bytes32`, ...) |
| `name` | yes | input name |
| `description` | recommended | what to enter (units, sign conventions); text content in the result |
| `evmstate:call` | no | read on the product that suggests the value; must return exactly `type` (any single ABI value, also `string`) |
| `arg` | if the read has one input | `$caller` or a number |
| `value` | no | constant suggested value (ABI-encoded with `type` at publication) |
| `required` | no | `true`: the client must provide a value. Relevant for API parameters; transaction parameters are always required (and rendered with `required="true"`). |
| `reference` | no | `true`: only the reference is returned, never the value; requires an `evmstate:call` **without** input; the client sends `{"evmstate:call": "..."}` and the value is read from the product when the transaction is encoded. Use it for product terms, documents and long strings. |

No `evmstate:call` and no `value` = user input.

### `wf:api` (inside `wf:step`, optional)
An HTTP endpoint offered **in addition** to the transaction, e.g. an issuer's onboarding or a booking
system. The frontend shows and calls it; the sequencer only describes it.

| Attribute / child | Required | Meaning |
|---|---|---|
| `method` | yes | `GET`, `POST`, `PUT`, `PATCH` or `DELETE` |
| `url` | yes | URL template; placeholders `{target}` (product), `{caller}` (account asking) and `{name}` of an API parameter (path parameter); others are rejected |
| `description` | recommended | what the API does, shown to the user |
| `wf:param` | 0..n | the API's own parameters, same attributes and sources as for the transaction (`evmstate:call`, `arg`, `value`, `reference`); they may differ from the transaction parameters (more or fewer) |

```xml
<wf:api method="POST" url="/api/onboarding/{target}/investors/{caller}/subscription-requests"
        description="Request the subscription via the issuer's onboarding (KYC)">
    <wf:param type="uint256" name="notional" description="Notional to subscribe"/>
    <wf:param type="string" name="email" description="Contact e-mail"/>
    <wf:param type="string" name="securityId" evmstate:call="securityId()(string)"/>
</wf:api>
```

## Validation rules (enforced by the JS and Java parsers)

- Root element `wf:workflow` in the `wf` namespace.
- State indices 0..n-1 in document order.
- Every `from`/`to` names an existing state, every `roles` entry an existing role.
- Roles and guards: read returns exactly one 32-byte type; `arg` present exactly when the read has one input.
- Params: types and order equal the inputs of `transact`; a read's return type equals the param type;
  `reference="true"` needs an argument-free `evmstate:call`.
- `wf:api`: method from the list above, non-empty `url`, placeholders only `{target}`, `{caller}` or API parameter names.

## Result (what the sequencer returns for this definition)

`IContractSequencer.evaluateXml(product, caller[, onlyEnabled])`:

```xml
<seq:sequencerResult xmlns:seq="urn:evm-contract-sequencer:result:1.0" xmlns:evmstate="urn:evm:state:1.0"
    sequencer="0x…" workflow="my-product" workflowName="My Product" target="0x…" caller="0x…" timestamp="2026-12-03T14:19:32Z">
    <seq:lifecycle><seq:stateDef value="0" name="Draft" final="false" current="true"/>…</seq:lifecycle>
    <seq:state evmstate:call="processState()(uint8)" value="0" name="Draft" final="false"/>
    <seq:status>ACTION_AVAILABLE</seq:status>   <!-- | WAITING_FOR_OTHER_PARTY | WAITING_FOR_CONDITION | FINAL -->
    <seq:nextStep ref="activate" transact="activate(uint256)"/>
    <seq:steps>
        <seq:step id="activate" label="Activate" transact="activate(uint256)" to="Active" enabled="true" next="true" optional="false">
            <seq:param type="uint256" name="limit">Upper limit in token units</seq:param>
            <seq:roles checked="true" satisfied="true"><seq:role>owner</seq:role></seq:roles>
            <seq:guard evmstate:call="configured()(bool)" op="eq" value="true" actual="true" satisfied="true">Product is configured</seq:guard>
            <!-- optional: <seq:api method="POST" url="…{target}…" description="…"><seq:param …/></seq:api> -->
        </seq:step>
    </seq:steps>
</seq:sequencerResult>
```
