package io.github.hanserwei.mailtemplate;

import org.springframework.stereotype.Component;
import run.halo.app.plugin.BasePlugin;
import run.halo.app.plugin.PluginContext;

@Component
public class MailTemplatePlugin extends BasePlugin {
    public MailTemplatePlugin(PluginContext context) {
        super(context);
    }
}
