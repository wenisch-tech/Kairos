package tech.wenisch.kairos.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonProperty;
import tech.wenisch.kairos.entity.ResourceType;
import lombok.Data;

@Data
public class ResourceDTO {
    private String name;
    private ResourceType resourceType;
    private String target;
    private Long groupId;
    private Integer displayOrder;
    @JsonProperty("skipTLS")
    @JsonAlias("skipTls")
    private boolean skipTls;
    private boolean recursive;
    private Integer outageThreshold;
    private Integer recoveryThreshold;
    private Integer checkIntervalSeconds;
    private Integer timeoutSeconds;
    private String dnsRecordType;
    private String dnsExpectedValue;
    private Integer heartbeatIntervalSeconds;
    private Integer heartbeatGraceSeconds;
    private String httpMethod;
    private String expectedStatusCodes;
    private String bodyKeyword;
    private boolean bodyKeywordRegex;
    private boolean invertKeyword;
    private String requestHeaders;
    private String requestBody;
    private Boolean followRedirects;
}
