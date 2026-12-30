package io.github.hanserwei.mailtemplate.mcp;

import io.github.hanserwei.mailtemplate.service.MailTemplateService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import run.halo.app.core.user.service.RoleService;
import run.halo.app.extension.ReactiveExtensionClient;

@Configuration(proxyBeanMethods = false)
@ConditionalOnClass(name = "run.halo.mcpserver.api.McpToolProvider")
public class McpToolConfiguration {
    @Bean
    MailTemplateMcpToolProvider mailTemplateMcpToolProvider(MailTemplateService service,
                                                           ReactiveExtensionClient client,
                                                           RoleService roles) {
        return new MailTemplateMcpToolProvider(service, new MailPermissions(client, roles));
    }
}
