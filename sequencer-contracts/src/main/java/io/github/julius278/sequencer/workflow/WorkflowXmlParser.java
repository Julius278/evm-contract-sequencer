package io.github.julius278.sequencer.workflow;

import java.io.InputStream;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import io.github.julius278.sequencer.abi.EvmCall;
import io.github.julius278.sequencer.workflow.WorkflowDefinition.ArgKind;
import io.github.julius278.sequencer.workflow.WorkflowDefinition.Condition;
import io.github.julius278.sequencer.workflow.WorkflowDefinition.Op;
import io.github.julius278.sequencer.workflow.WorkflowDefinition.OperandKind;
import io.github.julius278.sequencer.workflow.WorkflowDefinition.Param;
import io.github.julius278.sequencer.workflow.WorkflowDefinition.Role;
import io.github.julius278.sequencer.workflow.WorkflowDefinition.State;
import io.github.julius278.sequencer.workflow.WorkflowDefinition.Step;

/**
 * Parses and validates a workflow XML definition. Same rules as js/workflow.js (npm package).
 */
public final class WorkflowXmlParser {

	public static final String WF_NS = "urn:evm-contract-sequencer:workflow:1.0";
	public static final String EVMSTATE_NS = "urn:evm:state:1.0";

	/** Return types roles and guards can compare (one 32-byte word). */
	private static final Set<String> WORD_TYPES = Set.of("bool", "address", "bytes32");

	private WorkflowXmlParser() {
	}

	public static WorkflowDefinition parse(Path file) {
		try (InputStream in = Files.newInputStream(file)) {
			return parse(in, file.toString());
		} catch (java.io.IOException e) {
			throw new IllegalArgumentException("Cannot read " + file + ": " + e.getMessage(), e);
		}
	}

	public static WorkflowDefinition parse(InputStream xml, String source) {
		Element root = load(xml).getDocumentElement();
		if (!WF_NS.equals(root.getNamespaceURI()) || !"workflow".equals(root.getLocalName())) {
			throw new IllegalArgumentException(source + ": root element must be wf:workflow");
		}
		Element stateElement = single(root, "state");
		String stateCall = requireWordCall(stateElement.getAttributeNS(EVMSTATE_NS, "call"), source);

		List<State> states = new ArrayList<>();
		for (Element value : children(stateElement, "value")) {
			int index = Integer.parseInt(value.getAttribute("index"));
			if (index != states.size()) {
				throw new IllegalArgumentException(source + ": state indices must be 0..n-1 in order, got " + index);
			}
			states.add(new State(index, value.getAttribute("name"), Boolean.parseBoolean(value.getAttribute("final"))));
		}

		List<Role> roles = new ArrayList<>();
		Element rolesElement = optional(root, "roles");
		if (rolesElement != null) {
			for (Element role : children(rolesElement, "role")) {
				Condition condition = condition(role, source);
				if (condition.onCallee()) {
					throw new IllegalArgumentException(source + ": role " + role.getAttribute("name")
							+ ": roles are read on the product, on=\"callee\" is not possible");
				}
				roles.add(new Role(role.getAttribute("name"), condition));
			}
		}

		List<Step> steps = new ArrayList<>();
		for (Element step : children(single(root, "steps"), "step")) {
			String transact = step.getAttribute("transact");
			// transaction parameters are always required (ABI)
			List<Param> params = children(step, "param").stream().map(p -> param(p, source).withRequired(true)).toList();
			List<Condition> guards = children(step, "guard").stream().map(g -> condition(g, source)).toList();
			Element apiElement = optional(step, "api");
			WorkflowDefinition.Api api = apiElement == null ? null : api(apiElement, step.getAttribute("id"), source);
			String calleeCall = callee(step, source);
			boolean onCallee = params.stream().anyMatch(Param::onCallee) || guards.stream().anyMatch(Condition::onCallee)
					|| (api != null && api.params().stream().anyMatch(Param::onCallee));
			if (onCallee && calleeCall == null) {
				throw new IllegalArgumentException(source + ": step " + step.getAttribute("id") + ": on=\"callee\" needs evmstate:callee on the step");
			}
			steps.add(new Step(step.getAttribute("id"),
					step.hasAttribute("label") ? step.getAttribute("label") : step.getAttribute("id"),
					transact, params, words(step.getAttribute("from")), step.getAttribute("to"),
					words(step.getAttribute("roles")), Boolean.parseBoolean(step.getAttribute("optional")), guards, api, calleeCall));
		}

		WorkflowDefinition wf = new WorkflowDefinition(root.getAttribute("id"), root.getAttribute("name"), stateCall,
				List.copyOf(states), List.copyOf(roles), List.copyOf(steps), source);
		for (Step step : wf.steps()) {
			wf.fromStateMask(step);
			wf.stateIndex(step.to());
			wf.roleMask(step);
			List<String> types = EvmCall.parse(step.transact()).inputs();
			if (!types.equals(step.params().stream().map(Param::type).toList())) {
				throw new IllegalArgumentException(source + ": step " + step.id() + " params do not match " + step.transact());
			}
		}
		return wf;
	}

	/**
	 * Parses a single {@code <wf:api>} element (e.g. edited in an admin UI). The element may omit the namespace
	 * declarations; they are added if missing. The step is not known here: parameters with {@code on="callee"} are
	 * only accepted by the contract (setStepApi) if the step has an evmstate:callee.
	 */
	public static WorkflowDefinition.Api parseApi(String apiXml, String stepId) {
		String xml = apiXml.contains("xmlns:wf=") ? apiXml
				: apiXml.replaceFirst("<wf:api", "<wf:api xmlns:wf=\"" + WF_NS + "\" xmlns:evmstate=\"" + EVMSTATE_NS + "\"");
		Element root = load(new java.io.ByteArrayInputStream(xml.getBytes(java.nio.charset.StandardCharsets.UTF_8))).getDocumentElement();
		if (!WF_NS.equals(root.getNamespaceURI()) || !"api".equals(root.getLocalName())) {
			throw new IllegalArgumentException("Root element must be wf:api");
		}
		return api(root, stepId, "api of step " + stepId);
	}

	private static final Set<String> API_METHODS = Set.of("GET", "POST", "PUT", "PATCH", "DELETE");
	private static final java.util.regex.Pattern PLACEHOLDER = java.util.regex.Pattern.compile("\\{([^}]*)}");

	private static WorkflowDefinition.Api api(Element e, String stepId, String source) {
		String method = e.getAttribute("method").toUpperCase();
		if (!API_METHODS.contains(method)) {
			throw new IllegalArgumentException(source + ": step " + stepId + ": api method must be one of " + API_METHODS);
		}
		String url = e.getAttribute("url");
		if (url.isBlank()) {
			throw new IllegalArgumentException(source + ": step " + stepId + ": api needs a url");
		}
		List<Param> params = children(e, "param").stream().map(p -> param(p, source)).toList();
		java.util.Set<String> names = new java.util.HashSet<>(Set.of("target", "caller"));
		params.forEach(p -> names.add(p.name()));
		var m = PLACEHOLDER.matcher(url);
		while (m.find()) {
			if (!names.contains(m.group(1))) {
				throw new IllegalArgumentException(source + ": step " + stepId + ": api url placeholder {" + m.group(1)
						+ "} is neither target, caller nor an api parameter");
			}
		}
		return new WorkflowDefinition.Api(method, url, e.getAttribute("description"), params);
	}

	/** evmstate:callee of a step: view without arguments on the product returning an address; null if not given. */
	private static String callee(Element step, String source) {
		String call = step.getAttributeNS(EVMSTATE_NS, "callee");
		if (call.isEmpty()) {
			return null;
		}
		EvmCall parsed = EvmCall.parse(call);
		if (!parsed.inputs().isEmpty() || !parsed.outputs().equals(List.of("address"))) {
			throw new IllegalArgumentException(source + ": step " + step.getAttribute("id") + ": evmstate:callee " + call
					+ " must be a view without arguments returning address");
		}
		return call;
	}

	/** on="callee": the read runs on the step's callee; on="product" (default): on the product. */
	private static boolean onCallee(Element e, String source) {
		String on = e.getAttribute("on");
		if (!on.isEmpty() && !on.equals("product") && !on.equals("callee")) {
			throw new IllegalArgumentException(source + ": on must be product or callee, got " + on);
		}
		return on.equals("callee");
	}

	private static Param param(Element e, String source) {
		String type = e.getAttribute("type");
		String name = e.getAttribute("name");
		boolean byReference = Boolean.parseBoolean(e.getAttribute("reference"));
		// the client shows the suggested value but must not let the user change it (e.g. an identifier of the product)
		boolean readOnly = Boolean.parseBoolean(e.getAttribute("readonly"));
		boolean onCallee = onCallee(e, source);
		String call = e.getAttributeNS(EVMSTATE_NS, "call");
		if (!call.isEmpty()) {
			EvmCall parsed = EvmCall.parse(call);
			if (parsed.outputs().size() != 1 || !parsed.outputs().get(0).equals(type)) {
				throw new IllegalArgumentException(source + ": " + call + " must return exactly the parameter type " + type);
			}
			Arg arg = arg(e, call, parsed.inputs().size(), source);
			if (byReference && arg.kind() != ArgKind.NONE) {
				throw new IllegalArgumentException(source + ": " + call + ": references must be reads without argument");
			}
			if (readOnly && byReference) {
				throw new IllegalArgumentException(source + ": parameter " + name + ": readonly=\"true\" is not possible for a reference");
			}
			return new Param(type, name, e.getAttribute("description"), call, arg.kind(), arg.value(), arg.call(), null, byReference,
					Boolean.parseBoolean(e.getAttribute("required")), onCallee, readOnly);
		}
		if (byReference) {
			throw new IllegalArgumentException(source + ": parameter " + name + ": reference=\"true\" needs an evmstate:call");
		}
		if (onCallee) {
			throw new IllegalArgumentException(source + ": parameter " + name + ": on=\"callee\" needs an evmstate:call");
		}
		String constant = e.hasAttribute("value") ? e.getAttribute("value") : null;
		if (Param.SELF.equals(constant) && !type.equals("address")) {
			throw new IllegalArgumentException(source + ": parameter " + name + ": value=\"$self\" needs type address");
		}
		if (readOnly && constant == null) {
			throw new IllegalArgumentException(source + ": parameter " + name + ": readonly=\"true\" needs a suggested value (evmstate:call or value)");
		}
		return new Param(type, name, e.getAttribute("description"), null, ArgKind.NONE, BigInteger.ZERO, null, constant, false,
				Boolean.parseBoolean(e.getAttribute("required")), false, readOnly);
	}

	private static Condition condition(Element e, String source) {
		String call = requireWordCall(e.getAttributeNS(EVMSTATE_NS, "call"), source);
		Arg arg = arg(e, call, EvmCall.parse(call).inputs().size(), source);
		Op op = Op.of(e.hasAttribute("op") ? e.getAttribute("op") : "eq");
		String value = e.hasAttribute("value") ? e.getAttribute("value") : "true";
		OperandKind kind = switch (value) {
			case "$caller" -> OperandKind.CALLER;
			case "$now" -> OperandKind.NOW;
			default -> OperandKind.CONSTANT;
		};
		BigInteger operand = kind == OperandKind.CONSTANT ? number(value) : BigInteger.ZERO;
		return new Condition(call, arg.kind(), arg.value(), arg.call(), op, kind, operand, e.getAttribute("description"),
				onCallee(e, source));
	}

	private record Arg(ArgKind kind, BigInteger value, String call) {
	}

	/**
	 * arg: $caller, $self (the product address), a number, or the evmstate:call of a view without arguments on the
	 * product whose 32-byte result is passed (e.g. {@code currentTransferId()(uint256)}; value = its selector).
	 */
	private static Arg arg(Element e, String call, int inputs, String source) {
		if (e.hasAttribute("arg")) {
			if (inputs != 1) {
				throw new IllegalArgumentException(source + ": arg given but " + call + " takes no single argument");
			}
			String value = e.getAttribute("arg");
			if (value.equals("$caller")) {
				return new Arg(ArgKind.CALLER, BigInteger.ZERO, null);
			}
			if (value.equals("$self")) {
				return new Arg(ArgKind.SELF, BigInteger.ZERO, null);
			}
			if (value.startsWith("selector:0x") && value.length() == 19) {
				// round trip of a read argument read back from the chain (see WorkflowXmlWriter.argText)
				return new Arg(ArgKind.PRODUCT_READ, new BigInteger(value.substring(11), 16), null);
			}
			if (value.contains("(")) {
				EvmCall read = EvmCall.parse(requireWordCall(value, source));
				if (!read.inputs().isEmpty()) {
					throw new IllegalArgumentException(source + ": arg " + value + " of " + call + " must be a view without arguments");
				}
				return new Arg(ArgKind.PRODUCT_READ, new BigInteger(1, read.selector()), value);
			}
			return new Arg(ArgKind.CONSTANT, number(value), null);
		}
		if (inputs != 0) {
			throw new IllegalArgumentException(source + ": " + call + " needs an arg attribute");
		}
		return new Arg(ArgKind.NONE, BigInteger.ZERO, null);
	}

	private static String requireWordCall(String call, String source) {
		EvmCall parsed = EvmCall.parse(call);
		if (parsed.outputs().size() != 1) {
			throw new IllegalArgumentException(source + ": " + call + " must return exactly one value");
		}
		String type = parsed.outputs().get(0);
		if (!(WORD_TYPES.contains(type) || type.matches("u?int\\d*"))) {
			throw new IllegalArgumentException(source + ": " + call + " must return a single 32-byte value (uint, bool, address, bytes32)");
		}
		return call;
	}

	private static BigInteger number(String value) {
		return switch (value) {
			case "true" -> BigInteger.ONE;
			case "false" -> BigInteger.ZERO;
			default -> value.startsWith("0x") ? new BigInteger(value.substring(2), 16) : new BigInteger(value);
		};
	}

	private static List<String> words(String value) {
		return value == null || value.isBlank() ? List.of() : Arrays.asList(value.trim().split("\\s+"));
	}

	private static Document load(InputStream xml) {
		try {
			DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
			factory.setNamespaceAware(true);
			factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
			factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
			return factory.newDocumentBuilder().parse(xml);
		} catch (Exception e) {
			throw new IllegalArgumentException("Cannot read workflow XML: " + e.getMessage(), e);
		}
	}

	private static List<Element> children(Element parent, String localName) {
		List<Element> result = new ArrayList<>();
		NodeList nodes = parent.getChildNodes();
		for (int i = 0; i < nodes.getLength(); i++) {
			Node n = nodes.item(i);
			if (n instanceof Element e && WF_NS.equals(e.getNamespaceURI()) && localName.equals(e.getLocalName())) {
				result.add(e);
			}
		}
		return result;
	}

	private static Element optional(Element parent, String localName) {
		List<Element> list = children(parent, localName);
		return list.isEmpty() ? null : list.get(0);
	}

	private static Element single(Element parent, String localName) {
		Element e = optional(parent, localName);
		if (e == null) {
			throw new IllegalArgumentException("Missing element wf:" + localName);
		}
		return e;
	}
}
