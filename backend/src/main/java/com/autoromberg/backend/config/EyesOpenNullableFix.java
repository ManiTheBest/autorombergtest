package com.autoromberg.backend.config;

import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class EyesOpenNullableFix {

	private static final Logger log = LoggerFactory.getLogger(EyesOpenNullableFix.class);

	/**
	 * Hibernate's schema update never drops an existing NOT NULL. Live tests are saved with
	 * eyes_open unset until the user confirms the prediction, so the column has to allow null.
	 */
	@Bean
	ApplicationRunner allowUnlabeledEyesOpen(DataSource dataSource) {
		return args -> {
			try (var connection = dataSource.getConnection();
					var statement = connection.createStatement()) {
				statement.execute("ALTER TABLE romberg_tests ALTER COLUMN eyes_open DROP NOT NULL");
			}
			log.info("romberg_tests.eyes_open allows null");
		};
	}
}
