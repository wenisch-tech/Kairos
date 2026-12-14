package tech.wenisch.kairos.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

class LiteLlmSyncServiceTest {

    private final LiteLlmSyncService service =
            new LiteLlmSyncService(null, null, null, null, null, null, null, null, null, null, null);

    @Test
    void parsesHealthyAndUnhealthyModels() throws Exception {
        String body = """
                {"healthy_endpoints":[{"model":"gpt-4o","api_base":"https://a"}],
                 "unhealthy_endpoints":[{"model":"claude","error":"401 invalid key"}],
                 "healthy_count":1,"unhealthy_count":1}
                """;
        List<LiteLlmSyncService.ModelHealth> models = service.parseHealth(body);
        assertEquals(2, models.size());
        assertEquals("claude", models.get(0).name());
        assertFalse(models.get(0).healthy());
        assertEquals("401 invalid key", models.get(0).message());
        assertEquals("gpt-4o", models.get(1).name());
        assertTrue(models.get(1).healthy());
    }

    @Test
    void disambiguatesDuplicateModelNamesByApiBase() throws Exception {
        String body = """
                {"healthy_endpoints":[{"model":"gpt-4o","api_base":"https://a"},{"model":"gpt-4o","api_base":"https://b"}],
                 "unhealthy_endpoints":[]}
                """;
        List<LiteLlmSyncService.ModelHealth> models = service.parseHealth(body);
        assertEquals("gpt-4o (https://a)", models.get(0).name());
        assertEquals("gpt-4o (https://b)", models.get(1).name());
    }

    @Test
    void rejectsUnexpectedPayload() {
        assertThrows(IllegalStateException.class, () -> service.parseHealth("{\"error\":\"nope\"}"));
    }

    @Test
    void normalizesBaseUrl() {
        assertEquals("https://llm.example.com", LiteLlmSyncService.normalizeBaseUrl("llm.example.com/"));
        assertEquals("http://llm:4000", LiteLlmSyncService.normalizeBaseUrl("http://llm:4000/health"));
        assertThrows(IllegalArgumentException.class, () -> LiteLlmSyncService.normalizeBaseUrl(" "));
    }

    @Test
    void replacesProviderModelsWithAliasesFromModelInfo() throws Exception {
        String health = """
                {"healthy_endpoints":[{"model":"openai/gpt-4o","api_base":"https://a"}],
                 "unhealthy_endpoints":[{"model":"anthropic/claude","error":"boom"}]}
                """;
        String info = """
                {"data":[
                 {"model_name":"fast","litellm_params":{"model":"openai/gpt-4o","api_base":"https://a"}},
                 {"model_name":"smart","litellm_params":{"model":"anthropic/claude"}}]}
                """;
        List<LiteLlmSyncService.ModelHealth> models = service.parseHealth(health, service.parseModelInfo(info));
        assertEquals(2, models.size());
        var byName = new java.util.HashMap<String, LiteLlmSyncService.ModelHealth>();
        models.forEach(m -> byName.put(m.name(), m));
        assertTrue(byName.get("fast").healthy());
        assertFalse(byName.get("smart").healthy());
        assertEquals("boom", byName.get("smart").message());
    }

    @Test
    void keepsProviderModelOnlyWithoutConfiguredName() throws Exception {
        String health = """
                {"healthy_endpoints":[{"model":"hosted_vllm/gemma","api_base":"https://a"},
                                      {"model":"hosted_vllm/qwen","api_base":"https://a"}],
                 "unhealthy_endpoints":[]}
                """;
        String info = """
                {"data":[{"model_name":"gemma","litellm_params":{"model":"hosted_vllm/gemma","api_base":"https://a"}}]}
                """;
        List<LiteLlmSyncService.ModelHealth> models = service.parseHealth(health, service.parseModelInfo(info));
        assertEquals(List.of("gemma", "hosted_vllm/qwen"),
                models.stream().map(LiteLlmSyncService.ModelHealth::name).toList());
    }
}
