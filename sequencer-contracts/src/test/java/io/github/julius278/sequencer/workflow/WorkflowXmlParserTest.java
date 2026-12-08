package io.github.julius278.sequencer.workflow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;

import io.github.julius278.sequencer.contracts.ContractSequencer;
import io.github.julius278.sequencer.workflow.WorkflowDefinition.ArgKind;
import io.github.julius278.sequencer.workflow.WorkflowDefinition.Op;
import io.github.julius278.sequencer.workflow.WorkflowDefinition.OperandKind;

class WorkflowXmlParserTest {

	private WorkflowDefinition smartBond() throws Exception {
		try (var in = getClass().getResourceAsStream("/workflows/smart-bond-workflow.xml")) {
			return WorkflowXmlParser.parse(in, "smart-bond-workflow.xml");
		}
	}

	@Test
	void parsesStatesRolesStepsAndGuards() throws Exception {
		WorkflowDefinition wf = smartBond();
		assertThat(wf.id()).isEqualTo("smart-bond");
		assertThat(wf.stateCall()).isEqualTo("processState()(uint8)");
		assertThat(wf.states()).hasSize(7);
		assertThat(wf.finalStateMask()).isEqualTo(BigInteger.valueOf(0b1110000));
		assertThat(wf.roles()).extracting(WorkflowDefinition.Role::name).containsExactly("issuer", "investor", "holder", "confirmer");
		assertThat(wf.roles().get(2).condition().argKind()).isEqualTo(ArgKind.CALLER);
		assertThat(wf.roles().get(2).condition().op()).isEqualTo(Op.GT);

		var cancel = wf.steps().stream().filter(s -> s.id().equals("cancelIssuance")).findFirst().orElseThrow();
		assertThat(wf.fromStateMask(cancel)).isEqualTo(BigInteger.valueOf(0b11));
		assertThat(cancel.optional()).isTrue();

		var payCoupon = wf.steps().stream().filter(s -> s.id().equals("payCoupon")).findFirst().orElseThrow();
		assertThat(payCoupon.transact()).isEqualTo("initiateSettlement()");
		assertThat(payCoupon.guards().get(1).operandKind()).isEqualTo(OperandKind.NOW);
	}

	@Test
	void parsesParameterSourcesAndReferences() throws Exception {
		var subscribe = smartBond().steps().stream().filter(s -> s.id().equals("subscribe")).findFirst().orElseThrow();
		var withParty = subscribe.params().get(0);
		var tradeData = subscribe.params().get(1);
		var position = subscribe.params().get(2);
		var settlementData = subscribe.params().get(4);
		assertThat(withParty.call()).isEqualTo("issuer()(address)");
		assertThat(tradeData.byReference()).isTrue();
		assertThat(tradeData.call()).isEqualTo("securityData()(string)");
		assertThat(position.call()).isNull();
		assertThat(position.constant()).isNull();
		assertThat(settlementData.constant()).isEqualTo("subscription");

		// encoded as the sequencer stores it
		ContractSequencer.Param encoded = WorkflowPublisher.toContract(settlementData);
		assertThat(encoded.sourceKind).isEqualTo(BigInteger.ONE);
		assertThat(encoded.constantValue).hasSize(96); // abi.encode("subscription"): offset, length, data
		ContractSequencer.Param reference = WorkflowPublisher.toContract(tradeData);
		assertThat(reference.sourceKind).isEqualTo(BigInteger.TWO);
		assertThat(reference.byReference).isTrue();
	}

	@Test
	void encodesTheCompleteWorkflowForOneDefineWorkflowCall() throws Exception {
		WorkflowDefinition wf = smartBond();
		var steps = wf.steps().stream().map(s -> WorkflowPublisher.toContract(wf, s)).toList();
		var input = WorkflowPublisher.toWorkflowInput(wf, steps);
		assertThat(input.roles).hasSize(4);
		assertThat(input.steps).hasSize(11);
		assertThat(input.steps.get(1).params).hasSize(5);
		String data = org.web3j.abi.FunctionEncoder.encode(new org.web3j.abi.datatypes.Function(
				"defineWorkflow", java.util.List.of(input), java.util.List.of()));
		// selector of the Solidity signature: web3j encodes the nested structs as the expected tuple types
		String selector = org.web3j.crypto.Hash.sha3String(
				"defineWorkflow((string,string,bytes4,string,string[],uint256,(string,(bytes4,uint8,uint256,uint8,uint8,uint256,string,string,bool))[],"
						+ "(string,string,string,uint256,uint8,uint256,bool,(string,string,string,uint8,bytes4,uint8,uint256,string,bytes,bool,bool,bool,bool)[],"
						+ "(bytes4,uint8,uint256,uint8,uint8,uint256,string,string,bool)[],"
						+ "(string,string,string,(string,string,string,uint8,bytes4,uint8,uint256,string,bytes,bool,bool,bool,bool)[]),bytes4,string)[]))").substring(0, 10);
		assertThat(data).startsWith(selector);
	}

	@Test
	void parsesTheOptionalApiEndpointOfAStep() throws Exception {
		WorkflowDefinition wf = smartBond();
		var subscribe = wf.steps().stream().filter(s -> s.id().equals("subscribe")).findFirst().orElseThrow();
		var api = subscribe.api();
		assertThat(api.method()).isEqualTo("POST");
		assertThat(api.url()).isEqualTo("/api/demo/onboarding/{target}/investors/{caller}/subscription-requests");
		assertThat(api.params()).extracting(WorkflowDefinition.Param::name).containsExactly("notional", "email", "securityId");
		assertThat(api.params().get(2).call()).isEqualTo("securityId()(string)");
		assertThat(wf.steps().stream().filter(s -> s.id().equals("redeem")).findFirst().orElseThrow().api()).isNull();

		ContractSequencer.StepInput encoded = WorkflowPublisher.toContract(wf, subscribe);
		assertThat(encoded.api.method).isEqualTo("POST");
		assertThat(encoded.api.params).hasSize(3);

		assertThatThrownBy(() -> parse("""
				<wf:state evmstate:call="state()(uint8)"><wf:value index="0" name="A"/></wf:state>
				<wf:steps><wf:step id="s" from="A" to="A" transact="go()">
				<wf:api method="POST" url="/x/{target}/{unknown}"/></wf:step></wf:steps>"""))
				.hasMessageContaining("placeholder {unknown}");
		assertThatThrownBy(() -> parse("""
				<wf:state evmstate:call="state()(uint8)"><wf:value index="0" name="A"/></wf:state>
				<wf:steps><wf:step id="s" from="A" to="A" transact="go()">
				<wf:api method="FETCH" url="/x"/></wf:step></wf:steps>"""))
				.hasMessageContaining("api method must be one of");
	}

	@Test
	void transactionParametersAreAlwaysRequiredApiParametersOnlyIfMarked() throws Exception {
		var subscribe = smartBond().steps().stream().filter(s -> s.id().equals("subscribe")).findFirst().orElseThrow();
		assertThat(subscribe.params()).allMatch(WorkflowDefinition.Param::required);
		assertThat(subscribe.api().params()).extracting(WorkflowDefinition.Param::required).containsExactly(true, true, false);
	}

	@Test
	void writesXmlThatParsesToTheSameDefinition() throws Exception {
		WorkflowDefinition original = smartBond();
		String xml = WorkflowXmlWriter.write(original);
		WorkflowDefinition reparsed = WorkflowXmlParser.parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)), "written");
		assertThat(withoutSource(reparsed)).isEqualTo(withoutSource(original));
		assertThat(xml).contains("<wf:api ").contains("method=\"POST\"").contains("required=\"true\"");
	}

	@Test
	void convertsTheApiEndpointReadFromTheChainBackToTheDefinition() throws Exception {
		var subscribe = smartBond().steps().stream().filter(s -> s.id().equals("subscribe")).findFirst().orElseThrow();
		assertThat(OnChainDefinitions.api(WorkflowPublisher.toContract(subscribe.api()))).isEqualTo(subscribe.api());
		assertThat(OnChainDefinitions.api(WorkflowPublisher.toContract((WorkflowDefinition.Api) null))).isNull();
	}

	@Test
	void parsesASingleApiElement() {
		var api = WorkflowXmlParser.parseApi("""
				<wf:api method="post" url="/onboarding/{target}/{caller}">
				  <wf:param type="string" name="taxId" required="true"/>
				</wf:api>""", "subscribe");
		assertThat(api.method()).isEqualTo("POST");
		assertThat(api.params().get(0).required()).isTrue();
		assertThatThrownBy(() -> WorkflowXmlParser.parseApi("<wf:api method=\"POST\" url=\"/x/{nope}\"/>", "s"))
				.hasMessageContaining("placeholder {nope}");
	}

	private static WorkflowDefinition withoutSource(WorkflowDefinition wf) {
		return new WorkflowDefinition(wf.id(), wf.name(), wf.stateCall(), wf.states(), wf.roles(), wf.steps(), "");
	}

	@Test
	void rejectsInvalidDefinitions() {
		assertThatThrownBy(() -> parse("""
				<wf:state evmstate:call="state()(uint8)"><wf:value index="0" name="A"/></wf:state>
				<wf:steps><wf:step id="s" from="A" to="B" transact="go()"/></wf:steps>"""))
				.hasMessageContaining("Unknown state 'B'");
		assertThatThrownBy(() -> parse("""
				<wf:state evmstate:call="name()(string)"><wf:value index="0" name="A"/></wf:state><wf:steps/>"""))
				.hasMessageContaining("single 32-byte value");
		assertThatThrownBy(() -> parse("""
				<wf:state evmstate:call="state()(uint8)"><wf:value index="0" name="A"/></wf:state>
				<wf:steps><wf:step id="s" from="A" to="A" transact="go(string)">
				<wf:param type="string" name="x" evmstate:call="data(address)(string)" arg="$caller" reference="true"/>
				</wf:step></wf:steps>"""))
				.hasMessageContaining("references must be reads without argument");
		assertThatThrownBy(() -> parse("""
				<wf:state evmstate:call="state()(uint8)"><wf:value index="0" name="A"/></wf:state>
				<wf:steps><wf:step id="s" from="A" to="A" transact="go(uint256)"/></wf:steps>"""))
				.hasMessageContaining("params do not match");
	}

	@Test
	void parsesReadOnlyParametersAndRejectsThemWithoutSuggestedValue() throws Exception {
		WorkflowDefinition wf = smartBond();
		var confirm = wf.steps().stream().filter(s -> s.id().equals("confirmSubscription")).findFirst().orElseThrow();
		assertThat(confirm.params()).extracting(WorkflowDefinition.Param::readOnly).containsExactly(true, false, true, true, true);
		var subscribe = wf.steps().stream().filter(s -> s.id().equals("subscribe")).findFirst().orElseThrow();
		assertThat(subscribe.api().params()).extracting(WorkflowDefinition.Param::readOnly).containsExactly(false, false, true);
		assertThat(WorkflowPublisher.toContract(subscribe.api().params().get(2)).readOnly).isTrue();
		assertThat(WorkflowXmlParser.parse(new ByteArrayInputStream(WorkflowXmlWriter.write(wf).getBytes(StandardCharsets.UTF_8)), "written")
				.steps()).isEqualTo(wf.steps());

		String step = """
				<wf:state evmstate:call="processState()(uint8)"><wf:value index="0" name="A"/></wf:state>
				<wf:steps><wf:step id="s" from="A" to="A" transact="go(uint256)">%s</wf:step></wf:steps>""";
		assertThatThrownBy(() -> parse(step.formatted("<wf:param type=\"uint256\" name=\"x\" readonly=\"true\"/>")))
				.hasMessageContaining("readonly=\"true\" needs a suggested value");
		assertThat(parse(step.formatted("<wf:param type=\"uint256\" name=\"x\" value=\"7\" readonly=\"true\"/>")).steps().get(0)
				.params().get(0).readOnly()).isTrue();
	}

	private static WorkflowDefinition parse(String body) {
		String xml = "<wf:workflow xmlns:wf=\"urn:evm-contract-sequencer:workflow:1.0\" xmlns:evmstate=\"urn:evm:state:1.0\" id=\"x\" name=\"x\">"
				+ body + "</wf:workflow>";
		return WorkflowXmlParser.parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)), "test");
	}

	@Test
	void parsesCalleesReadsOnTheTargetAndArgumentReads() throws Exception {
		WorkflowDefinition wf;
		try (var in = getClass().getResourceAsStream("/workflows/dvp-bond-workflow.xml")) {
			wf = WorkflowXmlParser.parse(in, "dvp-bond-workflow.xml");
		}
		var asset = wf.steps().get(0);
		var incept = wf.steps().get(1);
		assertThat(asset.calleeCall()).isNull();
		assertThat(incept.calleeCall()).isEqualTo("paymentContract()(address)");

		var status = incept.guards().get(1);
		assertThat(status.onCallee()).isTrue();
		assertThat(status.argKind()).isEqualTo(ArgKind.PRODUCT_READ);
		assertThat(status.argCall()).isEqualTo("currentTransferId()(uint256)");
		assertThat(status.arg()).isEqualTo(new BigInteger(1, io.github.julius278.sequencer.abi.EvmCall.parse("currentTransferId()(uint256)").selector()));
		assertThat(WorkflowXmlWriter.describe(status)).isEqualTo("callee.paymentStatus(uint256)(uint8)(currentTransferId()(uint256)) eq 0");

		var callback = incept.params().get(5);
		assertThat(callback.constant()).isEqualTo(WorkflowDefinition.Param.SELF);
		ContractSequencer.Param encoded = WorkflowPublisher.toContract(callback);
		assertThat(encoded.sourceKind).isEqualTo(BigInteger.valueOf(WorkflowDefinition.SourceKind.SELF.ordinal()));
		assertThat(encoded.constantValue).isEmpty();

		ContractSequencer.StepInput input = WorkflowPublisher.toContract(wf, incept);
		assertThat(input.calleeCall).isEqualTo("paymentContract()(address)");
		assertThat(input.calleeSelector).isEqualTo(io.github.julius278.sequencer.abi.EvmCall.parse("paymentContract()(address)").selector());
		assertThat(input.guards.get(1).onCallee).isTrue();

		// written and parsed again: same definition
		WorkflowDefinition again = WorkflowXmlParser.parse(
				new ByteArrayInputStream(WorkflowXmlWriter.write(wf).getBytes(StandardCharsets.UTF_8)), "written");
		assertThat(again.steps()).isEqualTo(wf.steps());
	}

	@Test
	void rejectsInvalidCallees() {
		String step = """
				  <wf:state evmstate:call="processState()(uint8)"><wf:value index="0" name="A"/></wf:state>
				  <wf:steps>
				    <wf:step id="s" from="A" to="A" transact="pay(uint256)" %s>
				      <wf:param type="uint256" name="id" evmstate:call="currentTransferId()(uint256)"/>
				      <wf:guard %s evmstate:call="paymentStatus(uint256)(uint8)" arg="%s" op="eq" value="0"/>
				    </wf:step>
				  </wf:steps>""";
		String callee = "evmstate:callee=\"paymentContract()(address)\"";
		assertThat(parse(step.formatted(callee, "on=\"callee\"", "currentTransferId()(uint256)")).steps()).hasSize(1);
		assertThatThrownBy(() -> parse(step.formatted("", "on=\"callee\"", "1"))).hasMessageContaining("needs evmstate:callee");
		assertThatThrownBy(() -> parse(step.formatted("evmstate:callee=\"paymentContract()(uint256)\"", "", "1")))
				.hasMessageContaining("returning address");
		assertThatThrownBy(() -> parse(step.formatted(callee, "", "currentTransferId()(string)"))).hasMessageContaining("32-byte");
		assertThatThrownBy(() -> parse(step.formatted(callee, "on=\"elsewhere\"", "1"))).hasMessageContaining("on must be");
	}
}
