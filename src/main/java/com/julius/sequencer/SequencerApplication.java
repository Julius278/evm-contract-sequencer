package com.julius.sequencer;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class SequencerApplication {

	public static void main(String[] args) {
		SpringApplication.run(SequencerApplication.class, args);
	}
}
