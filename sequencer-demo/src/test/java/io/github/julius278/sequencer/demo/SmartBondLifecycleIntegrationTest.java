package io.github.julius278.sequencer.demo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import javax.xml.parsers.DocumentBuilderFactory;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.web3j.protocol.Web3j;
import org.web3j.protocol.core.DefaultBlockParameterName;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Walks a bond through its lifecycle via the REST API like the frontend does: it reads the XML the
 * sequencer renders on chain (next step, transact signature, suggested values) and adds only what a
 * user would type in. The backend passes the XML through and signs the transaction (demo wallet).
 *
 * Needs a running node with the demo deployment: {@code npm run node}, {@code npm run deploy:demo},
 * then {@code SEQUENCER_IT_RPC_URL=http://127.0.0.1:8545 mvn test}.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("demo")
@EnabledIfEnvironmentVariable(named = "SEQUENCER_IT_RPC_URL", matches = ".+")
class SmartBondLifecycleIntegrationTest {

	static final int EIP170_MAX_RUNTIME = 24576;
	static final String SEQ = "urn:evm-contract-sequencer:result:1.0";

	@DynamicPropertySource
	static void rpc(DynamicPropertyRegistry registry) {
		registry.add("sequencer.rpc-url", () -> System.getenv("SEQUENCER_IT_RPC_URL"));
	}

	@Autowired
	MockMvc mvc;

	@Autowired
	Web3j web3j;

	final ObjectMapper json = new ObjectMapper();

	@Test
	void followsTheSequencerThroughTheLifecycle() throws Exception {
		JsonNode deployment = getJson("/api/demo/deployment");
		JsonNode target = deployment.get("targets").get(0);
		String product = target.get("address").asString();

		for (String field : List.of("sequencer", "xmlRenderer", "sequencerRegistry", "factory", "settlementToken", "bondImplementation")) {
			assertDeployedCodeWithinEip170(deployment.get(field).asString());
		}
		assertDeployedCodeWithinEip170(product);
		assertThat(getJson("/api/contracts/" + product + "/sequencer").get("sequencer").asString())
				.isEqualToIgnoringCase(deployment.get("sequencer").asString());

		List<String> visited = new ArrayList<>();
		Map<String, Object> subscription = Map.of("position", 500, "paymentAmount", -500);
		visited.add(executeNext(product, "issuer", "initIssuancePhase", Map.of()));

		// the subscribe step also offers an API endpoint with its own parameters, called like the frontend does
		String investor = accountAddress("investorA");
		Element api = childElements(stepById(stepsXml(product, investor), "subscribe"), "api").get(0);
		assertThat(api.getAttribute("method")).isEqualTo("POST");
		Map<String, Object> apiBody = new HashMap<>();
		for (Element p : childElements(api, "param")) {
			apiBody.put(p.getAttribute("name"), p.hasAttribute("value") ? p.getAttribute("value") : null);
		}
		assertThat(apiBody.keySet()).containsExactlyInAnyOrder("notional", "email", "securityId");
		assertThat(apiBody.get("securityId")).isEqualTo("DE000SEQ0001");
		apiBody.put("notional", 500);
		apiBody.put("email", "investor-a@example.com");
		String apiUrl = api.getAttribute("url").replace("{target}", product).replace("{caller}", investor);
		JsonNode apiResult = postJson(apiUrl, apiBody);
		assertThat(apiResult.get("status").asString()).isEqualTo("RECEIVED");
		assertThat(apiResult.get("investor").asString()).isEqualTo(investor);
		visited.add(executeNext(product, "investorA", "subscribe", subscription));
		visited.add(executeNext(product, "issuer", "confirmSubscription", Map.of()));
		visited.add(executeNext(product, "investorB", "subscribe", subscription));
		visited.add(executeNext(product, "issuer", "confirmSubscription", Map.of()));
		visited.add(executeNext(product, "issuer", "terminateIssuancePhase", Map.of()));
		for (JsonNode couponDate : target.get("couponDates")) {
			advanceTo(couponDate.asLong());
			visited.add(executeNext(product, "issuer", "payCoupon", Map.of()));
		}
		visited.add(executeNext(product, "issuer", "initRedemptionPhase", Map.of()));
		visited.add(executeNext(product, "issuer", "redeem", Map.of()));

		Element end = stepsXml(product, accountAddress("issuer"));
		Element state = first(end, "state");
		assertThat(state.getAttribute("name")).isEqualTo("Matured");
		assertThat(state.getAttribute("final")).isEqualTo("true");
		assertThat(first(end, "status").getTextContent()).isEqualTo("FINAL");
		assertThat(end.getElementsByTagNameNS(SEQ, "step").getLength()).isZero();
		assertThat(visited).first().isEqualTo("initIssuancePhase -> IssuancePhase");
		assertThat(visited).last().isEqualTo("redeem -> Matured");
	}

	@Test
	void passesTheOnChainXmlThroughAndTheContractDecidesWhatIsAllowed() throws Exception {
		String product = getJson("/api/demo/deployment").get("targets").get(1).get("address").asString();

		String xml = mvc.perform(get("/api/contracts/" + product + "/steps")).andExpect(status().isOk())
				.andReturn().getResponse().getContentAsString();
		assertThat(xml).startsWith("<?xml").contains("xmlns:evmstate=\"urn:evm:state:1.0\"")
				.contains("evmstate:call=\"processState()(uint8)\"")
				.contains("<seq:nextStep ref=\"initIssuancePhase\" transact=\"initIssuancePhase()\"/>")
				.contains("<seq:stateDef value=\"0\" name=\"NotIssued\" final=\"false\" current=\"true\"/>");

		String error = mvc.perform(post("/api/demo/transactions").contentType(MediaType.APPLICATION_JSON)
				.content(json.writeValueAsString(Map.of("account", "investorA", "to", product, "transact", "initIssuancePhase()", "args", List.of()))))
				.andExpect(status().isUnprocessableContent()).andReturn().getResponse().getContentAsString();
		assertThat(error).contains("Only the issuer");

		// the sequencer can also be found through a separate ISequencerRegistry
		JsonNode deployment = getJson("/api/demo/deployment");
		String registry = deployment.get("sequencerRegistry").asString();
		assertThat(getJson("/api/registries/" + registry + "/sequencer-of/" + product).get("sequencer").asString())
				.isEqualToIgnoringCase(deployment.get("sequencer").asString());
		String viaRegistry = mvc.perform(get("/api/contracts/" + product + "/steps?registry=" + registry))
				.andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
		assertThat(viaRegistry.replaceFirst("timestamp=\"[^\"]+\"", "")).isEqualTo(xml.replaceFirst("timestamp=\"[^\"]+\"", ""));

		// registry keyed by the factory: get the sequencer of the factory, then pass it explicitly for the product
		String factory = deployment.get("factory").asString();
		String sequencerOfFactory = getJson("/api/registries/" + registry + "/sequencer-of/" + factory).get("sequencer").asString();
		String viaSequencer = mvc.perform(get("/api/contracts/" + product + "/steps?sequencer=" + sequencerOfFactory))
				.andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
		assertThat(viaSequencer.replaceFirst("timestamp=\"[^\"]+\"", "")).isEqualTo(xml.replaceFirst("timestamp=\"[^\"]+\"", ""));

		JsonNode calldata = postJson("/api/calldata", Map.of("to", product, "transact", "initIssuancePhase()", "args", List.of()));
		assertThat(calldata.get("data").asString()).hasSize(10); // selector only

		// references are resolved on the product when encoding: securityData() ends up in the calldata
		JsonNode withReference = postJson("/api/calldata", Map.of("to", product,
				"transact", "inceptTrade(address,string,int256,int256,string)",
				"args", List.of(product, Map.of("evmstate:call", "securityData()(string)"), 1, -1, "x")));
		assertThat(withReference.get("data").asString()).contains("3c7370663a426f6e645465726d73"); // "<spf:BondTerms"

		// onlyEnabled: an investor can do nothing in NotIssued -> no steps, same state and status
		String filtered = mvc.perform(get("/api/contracts/" + product + "/steps?onlyEnabled=true&caller=" + accountAddress("investorA")))
				.andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
		assertThat(filtered).contains("onlyEnabled=\"true\"").contains("<seq:status>WAITING_FOR_OTHER_PARTY</seq:status>")
				.doesNotContain("<seq:step ");
	}

	/**
	 * The Java tooling of evm-contract-sequencer-contracts (SequencerDeployer, WorkflowPublisher) produces the
	 * same on-chain workflow as the JavaScript tooling used by npm run deploy:demo.
	 */
	@Test
	void javaDeployerAndPublisherMatchTheJavascriptTooling() throws Exception {
		JsonNode deployment = getJson("/api/demo/deployment");
		String product = deployment.get("targets").get(1).get("address").asString();
		var operator = org.web3j.crypto.Credentials.create("0xac0974bec39a17e36ba4a6b4d238ff944bacb478cbed5efcae784d7bf4f2ff80");
		var deployer = new io.github.julius278.sequencer.workflow.SequencerDeployer(web3j,
				new org.web3j.tx.RawTransactionManager(web3j, operator, 31337),
				new org.web3j.tx.gas.StaticGasProvider(java.math.BigInteger.valueOf(10_000_000_000L), java.math.BigInteger.valueOf(12_000_000)));

		var sequencer = deployer.deploy();
		java.math.BigInteger nonceBefore = web3j.ethGetTransactionCount(operator.getAddress(), DefaultBlockParameterName.LATEST).send().getTransactionCount();
		deployer.publish(sequencer, java.nio.file.Path.of("workflows", "smart-bond-workflow.xml"));
		java.math.BigInteger nonceAfter = web3j.ethGetTransactionCount(operator.getAddress(), DefaultBlockParameterName.LATEST).send().getTransactionCount();
		assertThat(nonceAfter.subtract(nonceBefore)).as("transactions to publish the workflow").isEqualTo(java.math.BigInteger.ONE);
		deployer.bindContract(sequencer, product, "smart-bond");

		String caller = accountAddress("issuer");
		String viaJava = sequencer.evaluateXml(product, caller).send();
		String viaJs = mvc.perform(get("/api/contracts/" + product + "/steps?caller=" + caller)).andExpect(status().isOk())
				.andReturn().getResponse().getContentAsString();
		java.util.function.UnaryOperator<String> withoutSequencerAddress = xml -> xml.replaceFirst("sequencer=\"0x[0-9a-f]{40}\"", "")
				.replaceFirst("timestamp=\"[^\"]+\"", "");
		assertThat(withoutSequencerAddress.apply(viaJava)).isEqualTo(withoutSequencerAddress.apply(viaJs));
	}

	/**
	 * Large workflow with a gas provider whose fixed gas limit (10 M) is far too small for one transaction:
	 * the publisher estimates every transaction, splits automatically and ignores the provider's gas limit.
	 */
	@Test
	void javaPublisherSplitsAutomaticallyAndNeverRunsOutOfGas() throws Exception {
		var operator = org.web3j.crypto.Credentials.create("0xac0974bec39a17e36ba4a6b4d238ff944bacb478cbed5efcae784d7bf4f2ff80");
		var gasProvider = new org.web3j.tx.gas.StaticGasProvider(java.math.BigInteger.valueOf(10_000_000_000L), java.math.BigInteger.valueOf(10_000_000));
		var deployer = new io.github.julius278.sequencer.workflow.SequencerDeployer(web3j,
				new org.web3j.tx.RawTransactionManager(web3j, operator, 31337), gasProvider);
		var sequencer = deployer.deploy();

		var wf = io.github.julius278.sequencer.workflow.WorkflowXmlParser.parse(java.nio.file.Path.of("workflows", "smart-bond-workflow.xml"));
		var steps = new java.util.ArrayList<io.github.julius278.sequencer.workflow.WorkflowDefinition.Step>();
		for (int n = 0; n < 4; n++) {
			for (var s : wf.steps()) {
				steps.add(new io.github.julius278.sequencer.workflow.WorkflowDefinition.Step(s.id() + "-" + n, s.label(), s.transact(), s.params(),
						s.from(), s.to(), s.roles(), s.optional(), s.guards(), s.api(), s.calleeCall()));
			}
		}
		var big = new io.github.julius278.sequencer.workflow.WorkflowDefinition("big", wf.name(), wf.stateCall(), wf.states(), wf.roles(), steps, "test");

		var result = deployer.publisher().publish(sequencer.getContractAddress(), big);
		assertThat(result.receipts()).hasSizeGreaterThan(1);
		assertThat(result.stepsPerTransaction().stream().mapToInt(Integer::intValue).sum()).isEqualTo(44);
		result.receipts().forEach(r -> assertThat(r.isStatusOK()).isTrue());

		// explicit gas budget per transaction
		var budgeted = deployer.publisher().withMaxGasPerTransaction(java.math.BigInteger.valueOf(3_000_000)).publish(sequencer.getContractAddress(), wf);
		assertThat(budgeted.receipts()).hasSizeGreaterThan(2);
		budgeted.receipts().forEach(r -> assertThat(r.getGasUsed()).isLessThanOrEqualTo(java.math.BigInteger.valueOf(3_000_000)));

		// a revert is reported before anything is sent
		var stranger = org.web3j.crypto.Credentials.create("0x5de4111afa1a4b94908f83103eb1f1706367c2e68ca870fc3fb9a804cdab365a");
		var strangerPublisher = new io.github.julius278.sequencer.workflow.WorkflowPublisher(web3j, new org.web3j.tx.RawTransactionManager(web3j, stranger, 31337), gasProvider);
		java.math.BigInteger nonce = web3j.ethGetTransactionCount(stranger.getAddress(), DefaultBlockParameterName.LATEST).send().getTransactionCount();
		org.assertj.core.api.Assertions.assertThatThrownBy(() -> strangerPublisher.publish(sequencer.getContractAddress(), wf))
				.hasMessageContaining("defineWorkflow would revert").hasMessageContaining("OwnableUnauthorizedAccount");
		assertThat(web3j.ethGetTransactionCount(stranger.getAddress(), DefaultBlockParameterName.LATEST).send().getTransactionCount()).isEqualTo(nonce);
	}

	/**
	 * Admin flow (admin.html), with view calls only (no event logs): a backend endpoint gets an additional required
	 * parameter. The API endpoint of the step is loaded from the chain (getStepApi), edited and written back with
	 * one transaction (setStepApi); the workflow version counts up.
	 */
	@Test
	void adminLoadsAndReplacesTheApiEndpointOfAStep() throws Exception {
		var operator = org.web3j.crypto.Credentials.create("0xac0974bec39a17e36ba4a6b4d238ff944bacb478cbed5efcae784d7bf4f2ff80");
		var deployer = new io.github.julius278.sequencer.workflow.SequencerDeployer(web3j,
				new org.web3j.tx.RawTransactionManager(web3j, operator, 31337),
				new org.web3j.tx.gas.StaticGasProvider(java.math.BigInteger.valueOf(10_000_000_000L), java.math.BigInteger.valueOf(10_000_000)));
		var sequencer = deployer.deploy();
		deployer.publish(sequencer, java.nio.file.Path.of("workflows", "smart-bond-workflow.xml"));
		String admin = "/api/demo/admin/sequencers/" + sequencer.getContractAddress();

		assertThat(getJson(admin + "/workflows").get(0).asString()).isEqualTo("smart-bond");
		JsonNode workflow = getJson(admin + "/workflows/smart-bond");
		assertThat(workflow.get("version").asInt()).isEqualTo(1);
		assertThat(workflow.get("steps").toString()).contains("subscribe");

		// the product's current state and the steps offered there
		String product = getJson("/api/demo/deployment").get("targets").get(1).get("address").asString();
		deployer.bindContract(sequencer, product, "smart-bond");
		JsonNode current = getJson(admin + "/products/" + product);
		assertThat(current.get("state").asString()).isEqualTo("NotIssued");
		assertThat(current.get("steps").get(0).get("id").asString()).isEqualTo("initIssuancePhase");

		// load the API endpoint of a step, add a required parameter, write it back
		JsonNode api = getJson(admin + "/workflows/smart-bond/steps/subscribe/api").get("api");
		assertThat(api.get("params")).hasSize(3);
		String apiXml = """
				<wf:api method="POST" url="/api/demo/onboarding/{target}/investors/{caller}/subscription-requests">
				  <wf:param type="uint256" name="notional" required="true"/>
				  <wf:param type="string" name="taxId" description="Tax identification number" required="true"/>
				</wf:api>""";
		JsonNode updated = json.readTree(mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
				.put(admin + "/workflows/smart-bond/steps/subscribe/api").contentType(MediaType.APPLICATION_JSON)
				.content(json.writeValueAsString(Map.of("apiXml", apiXml))))
				.andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
		assertThat(updated.get("version").asInt()).isEqualTo(2);
		JsonNode reloaded = getJson(admin + "/workflows/smart-bond/steps/subscribe/api").get("api");
		assertThat(reloaded.at("/params/1/name").asString()).isEqualTo("taxId");
		assertThat(reloaded.at("/params/1/required").asBoolean()).isTrue();

		// complete workflow from an XML file
		String xml = java.nio.file.Files.readString(java.nio.file.Path.of("workflows", "smart-bond-workflow.xml"))
				.replace("label=\"Cancel the issuance\"", "label=\"Cancel the issuance (admin)\"");
		postJson(admin + "/workflows/validate", Map.of("xml", xml));
		mvc.perform(post(admin + "/workflows/validate").contentType(MediaType.APPLICATION_JSON)
				.content(json.writeValueAsString(Map.of("xml", "<broken")))).andExpect(status().isBadRequest());
		JsonNode published = json.readTree(mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
				.put(admin + "/workflows").contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("xml", xml))))
				.andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
		assertThat(published.get("version").asInt()).isEqualTo(3);
	}

	/** Reads the next step from the XML, fills its arguments from the suggested values and user input, sends it. */
	private String executeNext(String product, String account, String expected, Map<String, Object> userInput) throws Exception {
		Element root = stepsXml(product, accountAddress(account));
		String ref = first(root, "nextStep").getAttribute("ref");
		assertThat(ref).as("next step for " + account).isEqualTo(expected);
		Element step = stepById(root, ref);
		List<Object> args = new ArrayList<>();
		for (Element p : childElements(step, "param")) {
			String name = p.getAttribute("name");
			Object value = userInput.containsKey(name) ? userInput.get(name)
					: "true".equals(p.getAttribute("reference")) ? Map.of("evmstate:call", p.getAttributeNS("urn:evm:state:1.0", "call"))
					: p.hasAttribute("value") ? p.getAttribute("value") : null;
			assertThat(value).as(expected + "." + name).isNotNull();
			args.add(value);
		}
		Map<String, Object> body = new HashMap<>();
		body.put("account", account);
		body.put("to", product);
		body.put("transact", step.getAttribute("transact"));
		body.put("args", args);
		postJson("/api/demo/transactions", body);
		String after = first(stepsXml(product, accountAddress(account)), "state").getAttribute("name");
		return expected + " -> " + after;
	}

	private Element stepsXml(String product, String caller) throws Exception {
		String xml = mvc.perform(get("/api/contracts/" + product + "/steps?caller=" + caller)).andExpect(status().isOk())
				.andReturn().getResponse().getContentAsString();
		assertThat(xml).as("product terms are only referenced").doesNotContain("BondTerms");
		DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
		factory.setNamespaceAware(true);
		Document doc = factory.newDocumentBuilder().parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
		return doc.getDocumentElement();
	}

	/** Direct children only (the parameters of a step's API endpoint are nested in seq:api). */
	private static List<Element> childElements(Element parent, String localName) {
		List<Element> result = new ArrayList<>();
		NodeList nodes = parent.getChildNodes();
		for (int i = 0; i < nodes.getLength(); i++) {
			if (nodes.item(i) instanceof Element e && SEQ.equals(e.getNamespaceURI()) && localName.equals(e.getLocalName())) {
				result.add(e);
			}
		}
		return result;
	}

	private static Element first(Element root, String localName) {
		return (Element) root.getElementsByTagNameNS(SEQ, localName).item(0);
	}

	private static Element stepById(Element root, String id) {
		NodeList steps = root.getElementsByTagNameNS(SEQ, "step");
		for (int i = 0; i < steps.getLength(); i++) {
			if (((Element) steps.item(i)).getAttribute("id").equals(id)) {
				return (Element) steps.item(i);
			}
		}
		throw new AssertionError("step " + id + " not in XML");
	}

	private void advanceTo(long timestamp) throws Exception {
		long now = getJson("/api/demo/time").get("timestamp").asLong();
		if (timestamp > now) {
			mvc.perform(post("/api/demo/advance-time?seconds=" + (timestamp - now))).andExpect(status().isOk());
		}
	}

	private void assertDeployedCodeWithinEip170(String contract) throws Exception {
		String code = web3j.ethGetCode(contract, DefaultBlockParameterName.LATEST).send().getCode();
		assertThat((code.length() - 2) / 2).as(contract).isPositive().isLessThanOrEqualTo(EIP170_MAX_RUNTIME);
	}

	private String accountAddress(String name) throws Exception {
		for (JsonNode a : getJson("/api/demo/accounts")) {
			if (a.get("name").asString().equals(name)) {
				return a.get("address").asString();
			}
		}
		throw new IllegalArgumentException(name);
	}

	private JsonNode getJson(String url) throws Exception {
		String body = mvc.perform(get(url).accept(MediaType.APPLICATION_JSON)).andExpect(status().isOk())
				.andReturn().getResponse().getContentAsString();
		return json.readTree(body);
	}

	private JsonNode postJson(String url, Object body) throws Exception {
		String response = mvc.perform(post(url).accept(MediaType.APPLICATION_JSON).contentType(MediaType.APPLICATION_JSON)
				.content(json.writeValueAsString(body))).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
		return json.readTree(response);
	}
}
