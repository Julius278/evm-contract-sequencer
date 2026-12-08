package io.github.julius278.sequencer.demo;

import java.io.ByteArrayInputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.web3j.crypto.Credentials;
import org.web3j.protocol.Web3j;
import org.web3j.protocol.core.methods.response.TransactionReceipt;
import org.web3j.tx.RawTransactionManager;
import org.web3j.tx.ReadonlyTransactionManager;
import org.web3j.tx.gas.StaticGasProvider;

import io.github.julius278.sequencer.contracts.ContractSequencer;
import io.github.julius278.sequencer.web.SequencerApiExceptionHandler;
import io.github.julius278.sequencer.workflow.OnChainDefinitions;
import io.github.julius278.sequencer.workflow.WorkflowDefinition;
import io.github.julius278.sequencer.workflow.WorkflowPublisher;
import io.github.julius278.sequencer.workflow.WorkflowXmlParser;

/**
 * Admin endpoints of the demo (admin.html). Everything is read with view calls on the sequencer (no event logs):
 * the workflow description and version, the API endpoint of a step, the current state of a product. Changes:
 * replace the API endpoint of one step (setStepApi) or publish a complete workflow XML (defineWorkflow).
 * Transactions are signed with the first demo account, which owns the demo sequencer. In a real application
 * the owner (e.g. a multisig) signs; this backend would never hold the key.
 */
@RestController
@RequestMapping("/api/demo/admin/sequencers/{sequencer}")
@ConditionalOnProperty(name = "sequencer.demo.enabled", havingValue = "true")
public class DemoAdminController {

	private static final String ZERO = "0x0000000000000000000000000000000000000000";

	private final Web3j web3j;
	private final DemoProperties properties;

	public DemoAdminController(Web3j web3j, DemoProperties properties) {
		this.web3j = web3j;
		this.properties = properties;
	}

	@GetMapping("/workflows")
	public List<String> workflows(@PathVariable String sequencer) throws Exception {
		ContractSequencer contract = reader(sequencer);
		List<String> ids = new ArrayList<>();
		long count = contract.workflowCount().send().longValue();
		for (long i = 0; i < count; i++) {
			ids.add(contract.workflowIdAt(BigInteger.valueOf(i)).send());
		}
		return ids;
	}

	/** Workflow description (states, roles, step ids) and version (number of changes, block of the last change). */
	@GetMapping("/workflows/{id}")
	public Map<String, Object> workflow(@PathVariable String sequencer, @PathVariable String id) throws Exception {
		ContractSequencer contract = reader(sequencer);
		var d = contract.describeWorkflow(id).send();
		var version = contract.workflowVersion(id).send();
		List<Map<String, Object>> states = new ArrayList<>();
		for (int i = 0; i < d.component4().size(); i++) {
			states.add(Map.of("index", i, "name", d.component4().get(i), "final", d.component5().testBit(i)));
		}
		Map<String, Object> result = new LinkedHashMap<>();
		result.put("id", d.component1());
		result.put("name", d.component2());
		result.put("stateCall", d.component3());
		result.put("states", states);
		result.put("roles", d.component6());
		result.put("steps", d.component7());
		result.put("version", version.component1());
		result.put("changedAtBlock", version.component2());
		return result;
	}

	/** The current state of a product and the steps offered there (with label and target state). */
	@GetMapping("/products/{product}")
	public Map<String, Object> product(@PathVariable String sequencer, @PathVariable String product) throws Exception {
		ContractSequencer.SequencerResult r = reader(sequencer).evaluate(product, ZERO).send();
		List<Map<String, Object>> steps = new ArrayList<>();
		for (ContractSequencer.StepResult s : r.steps) {
			steps.add(Map.of("id", s.id, "label", s.label, "to", s.toStateName, "optional", s.optional, "hasApi", !s.api.method.isEmpty()));
		}
		return Map.of("product", product, "workflow", r.workflowId, "state", r.stateName, "steps", steps);
	}

	/** The complete API endpoint of a step, read with getStepApi (null if the step has none). */
	@GetMapping("/workflows/{id}/steps/{stepId}/api")
	public Map<String, Object> stepApi(@PathVariable String sequencer, @PathVariable String id, @PathVariable String stepId)
			throws Exception {
		WorkflowDefinition.Api api = OnChainDefinitions.api(reader(sequencer).getStepApi(id, stepId).send());
		Map<String, Object> result = new LinkedHashMap<>();
		result.put("workflow", id);
		result.put("step", stepId);
		result.put("api", api == null ? null : Map.of("method", api.method(), "url", api.url(), "description", api.description(),
				"params", api.params().stream().map(DemoAdminController::param).toList()));
		return result;
	}

	/** @param apiXml a {@code <wf:api>} element; null or empty removes the step's API endpoint */
	public record ApiRequest(String apiXml) {
	}

	/** Replaces the API endpoint of one step (setStepApi), e.g. with an additional required parameter. */
	@PutMapping("/workflows/{id}/steps/{stepId}/api")
	public Map<String, Object> updateStepApi(@PathVariable String sequencer, @PathVariable String id, @PathVariable String stepId,
			@RequestBody ApiRequest request) throws Exception {
		WorkflowDefinition.Api api = request.apiXml() == null || request.apiXml().isBlank() ? null
				: WorkflowXmlParser.parseApi(request.apiXml(), stepId);
		TransactionReceipt receipt = publisher().updateStepApi(sequencer, id, stepId, api);
		return Map.of("workflow", id, "step", stepId, "transaction", transaction(receipt, 1),
				"version", reader(sequencer).workflowVersion(id).send().component1());
	}

	public record XmlRequest(String xml) {
	}

	@PostMapping("/workflows/validate")
	public Map<String, Object> validate(@RequestBody XmlRequest request) {
		WorkflowDefinition wf = parse(request.xml());
		return Map.of("valid", true, "id", wf.id(), "states", wf.states().size(), "roles", wf.roles().size(), "steps", wf.steps().size());
	}

	/** Publishes a complete workflow XML (defineWorkflow, gas-aware, usually one transaction); replaces a workflow with the same id. */
	@PutMapping("/workflows")
	public Map<String, Object> publish(@PathVariable String sequencer, @RequestBody XmlRequest request) throws Exception {
		WorkflowDefinition wf = parse(request.xml());
		WorkflowPublisher.Result result = publisher().publish(sequencer, wf);
		List<Map<String, Object>> transactions = new ArrayList<>();
		for (int i = 0; i < result.receipts().size(); i++) {
			transactions.add(transaction(result.receipts().get(i), result.stepsPerTransaction().get(i)));
		}
		return Map.of("workflow", wf.id(), "transactions", transactions,
				"version", reader(sequencer).workflowVersion(wf.id()).send().component1());
	}

	@ExceptionHandler(IllegalArgumentException.class)
	public ResponseEntity<Map<String, String>> badRequest(IllegalArgumentException e) {
		return SequencerApiExceptionHandler.error(HttpStatus.BAD_REQUEST, e.getMessage());
	}

	@ExceptionHandler(IllegalStateException.class)
	public ResponseEntity<Map<String, String>> failed(IllegalStateException e) {
		return SequencerApiExceptionHandler.error(HttpStatus.UNPROCESSABLE_CONTENT, e.getMessage());
	}

	private ContractSequencer reader(String sequencer) {
		return ContractSequencer.load(sequencer, web3j, new ReadonlyTransactionManager(web3j, ZERO),
				new StaticGasProvider(properties.gasPrice(), properties.gasLimit()));
	}

	private WorkflowPublisher publisher() {
		Credentials owner = Credentials.create(properties.accounts().get(0).privateKey());
		return new WorkflowPublisher(web3j, new RawTransactionManager(web3j, owner, properties.chainId()),
				new StaticGasProvider(properties.gasPrice(), properties.gasLimit()));
	}

	private static WorkflowDefinition parse(String xml) {
		if (xml == null || xml.isBlank()) {
			throw new IllegalArgumentException("No XML given");
		}
		return WorkflowXmlParser.parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)), "admin");
	}

	private static Map<String, Object> transaction(TransactionReceipt receipt, int steps) {
		return Map.of("hash", receipt.getTransactionHash(), "gasUsed", receipt.getGasUsed().toString(), "steps", steps);
	}

	private static Map<String, Object> param(WorkflowDefinition.Param p) {
		Map<String, Object> param = new LinkedHashMap<>();
		param.put("type", p.type());
		param.put("name", p.name());
		param.put("description", p.description());
		param.put("required", p.required());
		param.put("readOnly", p.readOnly());
		param.put("source", p.call() != null ? (p.byReference() ? "reference" : "read") : p.constant() != null ? "constant" : "input");
		param.put("call", p.call());
		param.put("arg", io.github.julius278.sequencer.workflow.WorkflowXmlWriter.argText(p.argKind(), p.arg(), p.argCall()));
		param.put("on", p.onCallee() ? "callee" : "product");
		param.put("value", p.constant());
		return param;
	}
}
