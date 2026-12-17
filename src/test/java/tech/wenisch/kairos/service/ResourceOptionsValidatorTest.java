package tech.wenisch.kairos.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import tech.wenisch.kairos.entity.ResourceType;

class ResourceOptionsValidatorTest {

    private static String validate(ResourceType type, Integer interval, Integer timeout, Integer outage,
            String codes, String keyword, boolean regex, String headers) {
        return ResourceOptionsValidator.validate(new ResourceOptionsValidator.Options(type, interval, timeout,
                outage, null, null, null, codes, keyword, regex, headers));
    }

    @Test
    void acceptsDefaultsAndSensibleValues() {
        assertThat(validate(ResourceType.HTTP, null, null, null, null, null, false, null)).isNull();
        assertThat(validate(ResourceType.HTTP, 60, 10, 3, "200-299,301", "ok.*", true, "X-Token: abc")).isNull();
    }

    @Test
    void rejectsOutOfRangeNumbers() {
        assertThat(validate(ResourceType.TCP, 10, null, null, null, null, false, null)).isNotNull();
        assertThat(validate(ResourceType.TCP, null, 0, null, null, null, false, null)).isNotNull();
        assertThat(validate(ResourceType.TCP, null, 301, null, null, null, false, null)).isNotNull();
        assertThat(validate(ResourceType.TCP, null, null, 0, null, null, false, null)).isNotNull();
        assertThat(validate(ResourceType.TCP, null, null, 101, null, null, false, null)).isNotNull();
    }

    @Test
    void rejectsBadHttpOptions() {
        assertThat(validate(ResourceType.HTTP, null, null, null, "abc", null, false, null)).isNotNull();
        assertThat(validate(ResourceType.HTTP, null, null, null, null, "(", true, null)).isNotNull();
        assertThat(validate(ResourceType.HTTP, null, null, null, null, null, false, "Host: evil")).isNotNull();
        assertThat(validate(ResourceType.HTTP, null, null, null, null, null, false, "no colon here")).isNotNull();
        assertThat(validate(ResourceType.HTTP, null, null, null, null, null, false, "Bad Name: x")).isNotNull();
    }

    @Test
    void httpOptionsAreIgnoredForOtherTypes() {
        assertThat(validate(ResourceType.TCP, null, null, null, "abc", "(", true, "Host: x")).isNull();
    }
}
