package com.julius.sequencer.workflow;

import java.io.StringWriter;
import java.math.BigInteger;
import java.util.List;

import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.web3j.abi.datatypes.Address;

import com.julius.sequencer.abi.EvmCall;
import com.julius.sequencer.workflow.WorkflowDefinition.ArgKind;
import com.julius.sequencer.workflow.WorkflowDefinition.Condition;
import com.julius.sequencer.workflow.WorkflowDefinition.OperandKind;
import com.julius.sequencer.workflow.WorkflowDefinition.Param;
import com.julius.sequencer.workflow.WorkflowDefinition.Step;

/**
 * Writes a WorkflowDefinition as workflow XML (the format WorkflowXmlParser reads), e.g. to edit a definition
 * read from the chain (PublishedWorkflowReader) in an admin UI. Comments of the original file are not restored.
 */
public final class WorkflowXmlWriter {

	private static final String WF = WorkflowXmlParser.WF_NS;
	private static final String EVMSTATE = WorkflowXmlParser.EVMSTATE_NS;

	private WorkflowXmlWriter() {
	}

	public static String write(WorkflowDefinition wf) {
		try {
			Document doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().newDocument();
			Element root = doc.createElementNS(WF, "wf:workflow");
			root.setAttributeNS("http://www.w3.org/2000/xmlns/", "xmlns:evmstate", EVMSTATE);
			root.setAttribute("id", wf.id());
			root.setAttribute("name", wf.name());
			doc.appendChild(root);

			Element state = child(doc, root, "state");
			state.setAttributeNS(EVMSTATE, "evmstate:call", wf.stateCall());
			for (WorkflowDefinition.State s : wf.states()) {
				Element value = child(doc, state, "value");
				value.setAttribute("index", String.valueOf(s.index()));
				value.setAttribute("name", s.name());
				if (s.finalState()) {
					value.setAttribute("final", "true");
				}
			}

			if (!wf.roles().isEmpty()) {
				Element roles = child(doc, root, "roles");
				for (WorkflowDefinition.Role r : wf.roles()) {
					Element role = child(doc, roles, "role");
					role.setAttribute("name", r.name());
					condition(role, r.condition());
				}
			}

			Element steps = child(doc, root, "steps");
			for (Step s : wf.steps()) {
				Element step = child(doc, steps, "step");
				step.setAttribute("id", s.id());
				step.setAttribute("label", s.label());
				step.setAttribute("from", String.join(" ", s.from()));
				step.setAttribute("to", s.to());
				if (!s.roles().isEmpty()) {
					step.setAttribute("roles", String.join(" ", s.roles()));
				}
				if (s.optional()) {
					step.setAttribute("optional", "true");
				}
				step.setAttribute("transact", s.transact());
				params(doc, step, s.params(), false);
				for (Condition g : s.guards()) {
					condition(child(doc, step, "guard"), g);
				}
				if (s.api() != null) {
					Element api = child(doc, step, "api");
					api.setAttribute("method", s.api().method());
					api.setAttribute("url", s.api().url());
					if (!s.api().description().isEmpty()) {
						api.setAttribute("description", s.api().description());
					}
					params(doc, api, s.api().params(), true);
				}
			}

			Transformer t = TransformerFactory.newInstance().newTransformer();
			t.setOutputProperty(OutputKeys.INDENT, "yes");
			t.setOutputProperty("{http://xml.apache.org/xslt}indent-amount", "4");
			StringWriter out = new StringWriter();
			t.transform(new DOMSource(doc), new StreamResult(out));
			return out.toString();
		} catch (Exception e) {
			throw new IllegalStateException("Cannot write workflow XML", e);
		}
	}

	/** @param api true: required is written (transaction parameters are always required) */
	private static void params(Document doc, Element parent, List<Param> params, boolean api) {
		for (Param p : params) {
			Element param = child(doc, parent, "param");
			param.setAttribute("type", p.type());
			param.setAttribute("name", p.name());
			if (!p.description().isEmpty()) {
				param.setAttribute("description", p.description());
			}
			if (p.call() != null) {
				param.setAttributeNS(EVMSTATE, "evmstate:call", p.call());
				arg(param, p.argKind(), p.arg());
				if (p.byReference()) {
					param.setAttribute("reference", "true");
				}
			} else if (p.constant() != null) {
				param.setAttribute("value", p.constant());
			}
			if (api && p.required()) {
				param.setAttribute("required", "true");
			}
		}
	}

	private static void condition(Element e, Condition c) {
		e.setAttributeNS(EVMSTATE, "evmstate:call", c.call());
		arg(e, c.argKind(), c.arg());
		e.setAttribute("op", c.op().symbol());
		e.setAttribute("value", operand(c));
		if (!c.description().isEmpty()) {
			e.setAttribute("description", c.description());
		}
	}

	private static void arg(Element e, ArgKind kind, BigInteger arg) {
		if (kind == ArgKind.CALLER) {
			e.setAttribute("arg", "$caller");
		} else if (kind == ArgKind.CONSTANT) {
			e.setAttribute("arg", arg.toString());
		}
	}

	/** Short text of a condition, e.g. {@code issuer()(address) eq $caller} or {@code balanceOf(address)($caller) gt 0}. */
	public static String describe(Condition c) {
		String arg = c.argKind() == ArgKind.CALLER ? "($caller)" : c.argKind() == ArgKind.CONSTANT ? "(" + c.arg() + ")" : "";
		return c.call() + arg + " " + c.op().symbol() + " " + operand(c);
	}

	private static String operand(Condition c) {
		if (c.operandKind() == OperandKind.CALLER) {
			return "$caller";
		}
		if (c.operandKind() == OperandKind.NOW) {
			return "$now";
		}
		String type = EvmCall.parse(c.call()).outputs().get(0);
		return switch (type) {
			case "bool" -> c.operand().signum() != 0 ? "true" : "false";
			case "address" -> new Address(c.operand()).toString();
			default -> c.operand().toString();
		};
	}

	private static Element child(Document doc, Element parent, String name) {
		Element e = doc.createElementNS(WF, "wf:" + name);
		parent.appendChild(e);
		return e;
	}
}
