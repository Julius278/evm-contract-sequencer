package com.julius.sequencer.web;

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
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.example.app.TestApplication;

import com.julius.sequencer.client.ChainCalls;
import com.julius.sequencer.client.ChainException;

/** The endpoints are registered by the auto-configuration alone (no application code besides the starter). */
@SpringBootTest(classes = TestApplication.class, properties = "sequencer.sequencer-address=0x00000000000000000000000000000000000000aa")
@AutoConfigureMockMvc
class SequencerControllerTest {

	static final String PRODUCT = "0x00000000000000000000000000000000000000b1";
	static final String SEQUENCER = "0x00000000000000000000000000000000000000c1";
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
				.andExpect(status().isUnprocessableEntity())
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
}
