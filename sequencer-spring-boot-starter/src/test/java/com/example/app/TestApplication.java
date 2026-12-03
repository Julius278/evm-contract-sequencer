package com.example.app;

import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * Stands for an application that only adds the starter dependency. Deliberately outside the starter's
 * packages: the sequencer beans must come from the auto-configuration, not from component scanning.
 */
@SpringBootApplication
public class TestApplication {
}
