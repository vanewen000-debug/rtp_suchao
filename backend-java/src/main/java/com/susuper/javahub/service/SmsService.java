package com.susuper.javahub.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.susuper.javahub.config.AppProperties;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

@Service
public class SmsService {

    private static final Logger log = LoggerFactory.getLogger(SmsService.class);

    private final JdbcTemplate jdbcTemplate;
    private final AppProperties properties;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final HttpClient httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    public SmsService(JdbcTemplate jdbcTemplate, AppProperties properties) {
        this.jdbcTemplate = jdbcTemplate;
        this.properties = properties;
    }

    public void sendCityAlert(long cityId, String message) {
        if (properties.getSmsApiUrl() == null || properties.getSmsApiUrl().isBlank()) {
            return;
        }
        try {
            for (String phone : resolvePhones(cityId)) {
                send(phone, message);
            }
            jdbcTemplate.update(
                "UPDATE alert_logs SET sms_sent=1 WHERE id=(" +
                    "SELECT id FROM alert_logs WHERE city_id=? AND sms_sent=0 ORDER BY created_at DESC LIMIT 1" +
                    ")",
                cityId
            );
        } catch (Exception ex) {
            log.warn("send sms failed for city {}", cityId, ex);
        }
    }

    private Set<String> resolvePhones(long cityId) {
        Set<String> phones = new LinkedHashSet<String>();
        jdbcTemplate.query(
            "SELECT phone FROM users WHERE city_id=? AND role='city_admin' AND phone IS NOT NULL",
            rs -> {
                String value = rs.getString(1);
                if (value != null && !value.isBlank()) {
                    phones.add(value.trim());
                }
            },
            cityId
        );
        for (String phone : properties.getSmsSuperAdminPhones().split(",")) {
            if (!phone.isBlank()) {
                phones.add(phone.trim());
            }
        }
        return phones;
    }

    private void send(String phone, String message) throws Exception {
        String body = objectMapper.writeValueAsString(new SmsPayload(phone, message, properties.getSmsApiKey()));
        HttpRequest request = HttpRequest.newBuilder(URI.create(properties.getSmsApiUrl()))
            .header("Content-Type", "application/json")
            .timeout(Duration.ofSeconds(10))
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build();
        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new IllegalStateException("sms api returned http " + response.statusCode());
        }
    }

    private static class SmsPayload {
        public final String phone;
        public final String message;
        public final String key;

        private SmsPayload(String phone, String message, String key) {
            this.phone = phone;
            this.message = message;
            this.key = key;
        }
    }
}
