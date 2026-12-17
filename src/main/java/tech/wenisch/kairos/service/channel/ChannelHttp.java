package tech.wenisch.kairos.service.channel;

import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestTemplate;

import tools.jackson.databind.json.JsonMapper;

/** Shared JSON POST of the channel notifiers. */
final class ChannelHttp {

    private static final JsonMapper MAPPER = new JsonMapper();

    private ChannelHttp() {
    }

    static void postJson(RestTemplate client, String url, Object payload, String channel) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        try {
            ResponseEntity<String> response = client.postForEntity(url,
                    new HttpEntity<>(MAPPER.writeValueAsString(payload), headers), String.class);
            if (!response.getStatusCode().is2xxSuccessful()) {
                throw new IllegalStateException(channel + " answered " + response.getStatusCode());
            }
        } catch (IllegalStateException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new RuntimeException(channel + " send failed: " + ex.getMessage(), ex);
        }
    }
}
