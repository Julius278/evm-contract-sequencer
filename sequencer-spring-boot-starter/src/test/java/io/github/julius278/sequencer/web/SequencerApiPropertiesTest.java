package io.github.julius278.sequencer.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import com.example.app.TestApplication;

class SequencerApiPropertiesTest {

	@Nested
	@SpringBootTest(classes = TestApplication.class, properties = { "sequencer.api.base-path=/chain", "sequencer.api.calldata-enabled=true" })
	@AutoConfigureMockMvc
	class CustomBasePath {

		@Autowired
		MockMvc mvc;

		@Test
		void endpointsUseTheConfiguredPrefix() throws Exception {
			String body = "{\"to\":\"0x00000000000000000000000000000000000000b1\",\"transact\":\"go()\",\"args\":[]}";
			mvc.perform(post("/chain/calldata").contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isOk());
			mvc.perform(post("/api/calldata").contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isNotFound());
		}
	}

	@Nested
	@SpringBootTest(classes = TestApplication.class)
	@AutoConfigureMockMvc
	class CalldataDisabledByDefault {

		@Autowired
		MockMvc mvc;

		@Autowired
		ApplicationContext context;

		@Test
		void calldataEndpointIsNotRegisteredButTheOthersAndTheEncoderAre() throws Exception {
			String body = "{\"to\":\"0x00000000000000000000000000000000000000b1\",\"transact\":\"go()\",\"args\":[]}";
			mvc.perform(post("/api/calldata").contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isNotFound());
			assertThat(context.getBeanNamesForType(SequencerCalldataController.class)).isEmpty();
			assertThat(context.getBeanNamesForType(SequencerController.class)).hasSize(1);
			// for applications that implement their own calldata endpoint
			assertThat(context.getBeanNamesForType(io.github.julius278.sequencer.client.TransactionEncoder.class)).hasSize(1);
		}
	}

	@Nested
	@SpringBootTest(classes = TestApplication.class, properties = "sequencer.api.enabled=false")
	class Disabled {

		@Autowired
		ApplicationContext context;

		@Test
		void noEndpointsButTheClientIsAvailable() {
			assertThat(context.getBeanNamesForType(SequencerController.class)).isEmpty();
			assertThat(context.getBeanNamesForType(SequencerCalldataController.class)).isEmpty();
			assertThat(context.getBeanNamesForType(io.github.julius278.sequencer.client.SequencerClient.class)).hasSize(1);
		}
	}
}
