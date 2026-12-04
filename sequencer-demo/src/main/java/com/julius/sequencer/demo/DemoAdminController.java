package com.julius.sequencer.demo;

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

import com.julius.sequencer.contracts.ContractSequencer;
import com.julius.sequencer.web.SequencerApiExceptionHandler;
import com.julius.sequencer.workflow.PublishedWorkflowReader;
import com.julius.sequencer.workflow.WorkflowDefinition;
import com.julius.sequencer.workflow.WorkflowPublisher;
import com.julius.sequencer.workflow.WorkflowXmlParser;
import com.julius.sequencer.workflow.WorkflowXmlWriter;

/**
 * Admin endpoints of the demo (admin.html): read the published definition of a workflow from the chain, edit
 * it as XML and write it back (defineWorkflow), or replace the API endpoint of a single step (setStepApi).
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
	private final PublishedWorkflowReader reader;

	public DemoAdminController(Web3j web3j, DemoProperties properties) {
		this.web3j = web3j;
		this.properties = properties;
		this.reader = new PublishedWorkflowReader(web3j);
	}

	@GetMapping("/workflows")
	public List<String> workflows(@PathVariable String sequencer) throws Exception {
		ContractSequencer contract = ContractSequencer.load(sequencer, web3j, new ReadonlyTransactionManager(web3j, ZERO),
				new StaticGasProvider(properties.gasPrice(), properties.gasLimit()));
		List<String> ids = new ArrayList<>();
		long count = contract.workflowCount().send().longValue();
		for (long i = 0; i < count; i++) {
			ids.add(contract.workflowIdAt(BigInteger.valueOf(i)).send());
		}
		return ids;
	}

	/** Published definition (as XML and as steps with their API endpoints) and the history of changes. */
	@GetMapping("/workflows/{id}")
	public Map<String, Object> workflow(@PathVariable String sequencer, @PathVariable String id) throws Exception {
		PublishedWorkflowReader.Published published = reader.read(sequencer, id);
		Map<String, Object> result = new LinkedHashMap<>();
		result.put("id", id);
		result.put("xml", WorkflowXmlWriter.write(published.workflow()));
		result.put("steps", published.workflow().steps().stream().map(DemoAdminController::step).toList());
		result.put("history", published.history());
		List<Map<String, Object>> versions = new ArrayList<>();
		for (int i = 0; i < published.versions().size(); i++) {
			Map<String, Object> version = new LinkedHashMap<>();
			version.put("change", published.history().get(i));
			version.put("definition", definition(published.versions().get(i)));
			version.put("xml", WorkflowXmlWriter.write(published.versions().get(i)));
			versions.add(version);
		}
		result.put("versions", versions);
		return result;
	}

	public record XmlRequest(String xml) {
	}

	@PostMapping("/workflows/{id}/validate")
	public Map<String, Object> validate(@PathVariable String id, @RequestBody XmlRequest request) {
		WorkflowDefinition wf = parse(id, request.xml());
		return Map.of("valid", true, "id", wf.id(), "states", wf.states().size(), "roles", wf.roles().size(), "steps", wf.steps().size());
	}

	/** Writes the edited definition back (defineWorkflow, gas-aware, usually one transaction). */
	@PutMapping("/workflows/{id}")
	public Map<String, Object> publish(@PathVariable String sequencer, @PathVariable String id, @RequestBody XmlRequest request)
			throws Exception {
		WorkflowPublisher.Result result = publisher().publish(sequencer, parse(id, request.xml()));
		List<Map<String, Object>> transactions = new ArrayList<>();
		for (int i = 0; i < result.receipts().size(); i++) {
			transactions.add(transaction(result.receipts().get(i), result.stepsPerTransaction().get(i)));
		}
		return Map.of("workflow", id, "transactions", transactions);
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
		return Map.of("workflow", id, "step", stepId, "transaction", transaction(receipt, 1));
	}

	@ExceptionHandler(IllegalArgumentException.class)
	public ResponseEntity<Map<String, String>> badRequest(IllegalArgumentException e) {
		return SequencerApiExceptionHandler.error(HttpStatus.BAD_REQUEST, e.getMessage());
	}

	@ExceptionHandler(IllegalStateException.class)
	public ResponseEntity<Map<String, String>> failed(IllegalStateException e) {
		return SequencerApiExceptionHandler.error(HttpStatus.UNPROCESSABLE_CONTENT, e.getMessage());
	}

	private WorkflowPublisher publisher() {
		Credentials owner = Credentials.create(properties.accounts().get(0).privateKey());
		return new WorkflowPublisher(web3j, new RawTransactionManager(web3j, owner, properties.chainId()),
				new StaticGasProvider(properties.gasPrice(), properties.gasLimit()));
	}

	private static WorkflowDefinition parse(String id, String xml) {
		if (xml == null || xml.isBlank()) {
			throw new IllegalArgumentException("No XML given");
		}
		WorkflowDefinition wf = WorkflowXmlParser.parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)), "admin");
		if (!wf.id().equals(id)) {
			throw new IllegalArgumentException("The XML defines workflow '" + wf.id() + "', not '" + id + "'");
		}
		return wf;
	}

	private static Map<String, Object> transaction(TransactionReceipt receipt, int steps) {
		return Map.of("hash", receipt.getTransactionHash(), "gasUsed", receipt.getGasUsed().toString(), "steps", steps);
	}

	/** Definition for the visualisation: states, roles, steps with guards, parameters and API endpoint. */
	private static Map<String, Object> definition(WorkflowDefinition wf) {
		Map<String, Object> d = new LinkedHashMap<>();
		d.put("id", wf.id());
		d.put("name", wf.name());
		d.put("stateCall", wf.stateCall());
		d.put("states", wf.states().stream().map(st -> Map.of("index", st.index(), "name", st.name(), "final", st.finalState())).toList());
		d.put("roles", wf.roles().stream().map(r -> Map.of("name", r.name(), "condition", WorkflowXmlWriter.describe(r.condition()),
				"description", r.condition().description())).toList());
		d.put("steps", wf.steps().stream().map(DemoAdminController::step).toList());
		return d;
	}

	private static Map<String, Object> step(WorkflowDefinition.Step s) {
		Map<String, Object> step = new LinkedHashMap<>();
		step.put("id", s.id());
		step.put("label", s.label());
		step.put("from", s.from());
		step.put("to", s.to());
		step.put("roles", s.roles());
		step.put("optional", s.optional());
		step.put("transact", s.transact());
		step.put("params", s.params().stream().map(DemoAdminController::param).toList());
		step.put("guards", s.guards().stream().map(g -> Map.of("condition", WorkflowXmlWriter.describe(g), "description", g.description())).toList());
		if (s.api() != null) {
			Map<String, Object> api = new LinkedHashMap<>();
			api.put("method", s.api().method());
			api.put("url", s.api().url());
			api.put("description", s.api().description());
			api.put("params", s.api().params().stream().map(DemoAdminController::param).toList());
			step.put("api", api);
		}
		return step;
	}

	private static Map<String, Object> param(WorkflowDefinition.Param p) {
		Map<String, Object> param = new LinkedHashMap<>();
		param.put("type", p.type());
		param.put("name", p.name());
		param.put("description", p.description());
		param.put("required", p.required());
		param.put("source", p.call() != null ? (p.byReference() ? "reference" : "read") : p.constant() != null ? "constant" : "input");
		param.put("call", p.call());
		param.put("arg", switch (p.argKind()) {
			case CALLER -> "$caller";
			case CONSTANT -> p.arg().toString();
			default -> "";
		});
		param.put("value", p.constant());
		return param;
	}
}
