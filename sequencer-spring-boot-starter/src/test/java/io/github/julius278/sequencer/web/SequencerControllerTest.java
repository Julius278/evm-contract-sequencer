package io.github.julius278.sequencer.web;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.example.app.TestApplication;

import io.github.julius278.sequencer.client.ChainCalls;
import io.github.julius278.sequencer.client.ChainException;

/** The endpoints are registered by the auto-configuration alone (no application code besides the starter). */
@SpringBootTest(classes = TestApplication.class, properties = {
		"sequencer.api.calldata-enabled=true",
		"sequencer.registry-address=0x00000000000000000000000000000000000000f1",
		"sequencer.sequencer-address=0x00000000000000000000000000000000000000aa" })
@AutoConfigureMockMvc
class SequencerControllerTest {

	static final String PRODUCT = "0x00000000000000000000000000000000000000b1";
	static final String SEQUENCER = "0x00000000000000000000000000000000000000c1";
	static final String CONFIGURED_REGISTRY = "0x00000000000000000000000000000000000000f1";
	static final String REGISTRY = "0x00000000000000000000000000000000000000f2";
	static final String ZERO = "0x0000000000000000000000000000000000000000";
	static final String XML = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<seq:sequencerResult/>\n";

	@Autowired
	MockMvc mvc;

	@MockitoBean
	ChainCalls calls;

	@Test
	void passesTheOnChainXmlThroughUnchanged() throws Exception {
		when(calls.address(PRODUCT, "sequencer")).thenReturn(SEQUENCER);
		when(calls.evaluateXml(SEQUENCER, PRODUCT, "0x00000000000000000000000000000000000000c0", true)).thenReturn(XML);
		mvc.perform(get("/api/contracts/" + PRODUCT + "/steps?caller=0x00000000000000000000000000000000000000c0&onlyEnabled=true"))
				.andExpect(status().isOk())
				.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_XML))
				.andExpect(content().string(XML));
	}

	@Test
	void usesTheConfiguredSequencerForProductsWithoutSequencerView() throws Exception {
		when(calls.address(PRODUCT, "sequencer")).thenReturn(null);
		mvc.perform(get("/api/contracts/" + PRODUCT + "/sequencer"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.sequencer").value("0x00000000000000000000000000000000000000aa"));
	}

	@Test
	void reportsRevertsAsUnprocessable() throws Exception {
		when(calls.address(PRODUCT, "sequencer")).thenReturn(SEQUENCER);
		when(calls.evaluateXml(eq(SEQUENCER), eq(PRODUCT), anyString(), eq(false)))
				.thenThrow(new ChainException("evaluateXml reverted: No workflow bound to target"));
		mvc.perform(get("/api/contracts/" + PRODUCT + "/steps"))
				.andExpect(status().isUnprocessableContent())
				.andExpect(jsonPath("$.error").value("evaluateXml reverted: No workflow bound to target"));
	}

	@Test
	void encodesCalldataAndResolvesReferencesOnTheTarget() throws Exception {
		when(calls.read(PRODUCT, "securityData()(string)")).thenReturn("terms");
		mvc.perform(post("/api/calldata").contentType(MediaType.APPLICATION_JSON).content("""
				{"to":"%s","transact":"go(string,uint256)","args":[{"evmstate:call":"securityData()(string)"},"7"]}""".formatted(PRODUCT)))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data").value(org.hamcrest.Matchers.startsWith("0x")))
				.andExpect(jsonPath("$.data").value(org.hamcrest.Matchers.containsString("7465726d73"))); // "terms"
	}

	@Test
	void resolvesReferencesOnTheContractNamedWithAt() throws Exception {
		// step sent to another contract (step callee), reference read on the product
		String payment = "0x00000000000000000000000000000000000000bb";
		when(calls.read(PRODUCT, "securityData()(string)")).thenReturn("terms");
		mvc.perform(post("/api/calldata").contentType(MediaType.APPLICATION_JSON).content("""
				{"to":"%s","transact":"go(string,uint256)","args":[{"evmstate:call":"securityData()(string)","at":"%s"},"7"]}"""
				.formatted(payment, PRODUCT)))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data").value(org.hamcrest.Matchers.containsString("7465726d73")));
	}

	@Test
	void namesTheSequencerOfARegistry() throws Exception {
		when(calls.address(REGISTRY, "sequencerOf", PRODUCT)).thenReturn(SEQUENCER);
		mvc.perform(get("/api/registries/" + REGISTRY + "/sequencer-of/" + PRODUCT))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.registry").value(REGISTRY))
				.andExpect(jsonPath("$.target").value(PRODUCT))
				.andExpect(jsonPath("$.sequencer").value(SEQUENCER));
	}

	@Test
	void reportsRegistriesWithoutSequencerForTheTarget() throws Exception {
		when(calls.address(REGISTRY, "sequencerOf", PRODUCT)).thenReturn(ZERO);
		mvc.perform(get("/api/registries/" + REGISTRY + "/sequencer-of/" + PRODUCT))
				.andExpect(status().isUnprocessableContent())
				.andExpect(jsonPath("$.error").value("Registry " + REGISTRY + " has no sequencer for " + PRODUCT));
		when(calls.address(PRODUCT, "sequencerOf", PRODUCT)).thenReturn(null);
		mvc.perform(get("/api/registries/" + PRODUCT + "/sequencer-of/" + PRODUCT))
				.andExpect(status().isUnprocessableContent())
				.andExpect(jsonPath("$.error").value(PRODUCT + " is no ISequencerRegistry (sequencerOf(address) failed)"));
	}

	@Test
	void stepsWithAnExplicitRegistryUseItsSequencer() throws Exception {
		when(calls.address(REGISTRY, "sequencerOf", PRODUCT)).thenReturn(SEQUENCER);
		when(calls.evaluateXml(SEQUENCER, PRODUCT, ZERO, false)).thenReturn(XML);
		mvc.perform(get("/api/contracts/" + PRODUCT + "/steps?registry=" + REGISTRY))
				.andExpect(status().isOk())
				.andExpect(content().string(XML));
		mvc.perform(get("/api/contracts/" + PRODUCT + "/sequencer?registry=" + REGISTRY))
				.andExpect(jsonPath("$.sequencer").value(SEQUENCER));
	}

	@Test
	void theConfiguredRegistryIsTheFirstFallbackForProductsWithoutSequencerView() throws Exception {
		when(calls.address(PRODUCT, "sequencer")).thenReturn(null);
		when(calls.address(CONFIGURED_REGISTRY, "sequencerOf", PRODUCT)).thenReturn(SEQUENCER);
		mvc.perform(get("/api/contracts/" + PRODUCT + "/sequencer"))
				.andExpect(jsonPath("$.sequencer").value(SEQUENCER));
	}

	@Test
	void stepsWithAnExplicitSequencerReadNothingFromTheProduct() throws Exception {
		when(calls.evaluateXml(SEQUENCER, PRODUCT, ZERO, true)).thenReturn(XML);
		mvc.perform(get("/api/contracts/" + PRODUCT + "/steps?onlyEnabled=true&sequencer=" + SEQUENCER))
				.andExpect(status().isOk())
				.andExpect(content().string(XML));
		org.mockito.Mockito.verify(calls, org.mockito.Mockito.never()).address(PRODUCT, "sequencer");
	}

	@Test
	void rejectsSequencerAndRegistryTogether() throws Exception {
		mvc.perform(get("/api/contracts/" + PRODUCT + "/steps?sequencer=" + SEQUENCER + "&registry=" + REGISTRY))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.error").value("Give either sequencer or registry, not both"));
	}

	@Test
	void stepsWithAWorkflowEvaluateUnboundProductsWithThatWorkflow() throws Exception {
		when(calls.evaluateXmlWith(SEQUENCER, "fixed-rate-bond", PRODUCT, ZERO, false)).thenReturn(XML);
		mvc.perform(get("/api/contracts/" + PRODUCT + "/steps-xml?sequencer=" + SEQUENCER + "&workflow=fixed-rate-bond"))
				.andExpect(status().isOk())
				.andExpect(content().string(XML));

		when(calls.address(REGISTRY, "sequencerOf", PRODUCT)).thenReturn(SEQUENCER);
		when(calls.evaluateXmlWith(SEQUENCER, "fixed-rate-bond", PRODUCT, "0x00000000000000000000000000000000000000c0", true))
				.thenReturn(XML);
		mvc.perform(get("/api/contracts/" + PRODUCT + "/steps?registry=" + REGISTRY + "&workflow=fixed-rate-bond"
				+ "&caller=0x00000000000000000000000000000000000000c0&onlyEnabled=true"))
				.andExpect(status().isOk())
				.andExpect(content().string(XML));

		when(calls.address(PRODUCT, "sequencer")).thenReturn(SEQUENCER);
		when(calls.evaluateXmlWith(SEQUENCER, "fixed-rate-bond", PRODUCT, ZERO, false)).thenReturn(XML);
		mvc.perform(get("/api/contracts/" + PRODUCT + "/steps?workflow=fixed-rate-bond"))
				.andExpect(status().isOk())
				.andExpect(content().string(XML));
		org.mockito.Mockito.verify(calls, org.mockito.Mockito.never())
				.evaluateXml(anyString(), anyString(), anyString(), org.mockito.ArgumentMatchers.anyBoolean());
	}

	@Test
	void anEmptyWorkflowUsesTheBinding() throws Exception {
		when(calls.evaluateXml(SEQUENCER, PRODUCT, ZERO, false)).thenReturn(XML);
		mvc.perform(get("/api/contracts/" + PRODUCT + "/steps?sequencer=" + SEQUENCER + "&workflow="))
				.andExpect(status().isOk())
				.andExpect(content().string(XML));
	}

	@Test
	void reportsUnknownWorkflowsAsUnprocessable() throws Exception {
		when(calls.evaluateXmlWith(eq(SEQUENCER), eq("unknown"), eq(PRODUCT), anyString(), eq(false)))
				.thenThrow(new ChainException("evaluateXmlWith on " + SEQUENCER + " reverted: Unknown workflow"));
		mvc.perform(get("/api/contracts/" + PRODUCT + "/steps?sequencer=" + SEQUENCER + "&workflow=unknown"))
				.andExpect(status().isUnprocessableContent())
				.andExpect(jsonPath("$.error").value("evaluateXmlWith on " + SEQUENCER + " reverted: Unknown workflow"));
	}

	@Test
	void theStepsXmlAliasAcceptsTheSameParameters() throws Exception {
		when(calls.evaluateXml(SEQUENCER, PRODUCT, ZERO, true)).thenReturn(XML);
		mvc.perform(get("/api/contracts/" + PRODUCT + "/steps-xml?onlyEnabled=true&sequencer=" + SEQUENCER))
				.andExpect(status().isOk())
				.andExpect(content().string(XML));
		mvc.perform(get("/api/contracts/" + PRODUCT + "/steps-xml?sequencer=" + SEQUENCER + "&registry=" + REGISTRY))
				.andExpect(status().isBadRequest());
		mvc.perform(get("/api/contracts/" + PRODUCT + "/steps.xml")).andExpect(status().isNotFound());
	}
}
