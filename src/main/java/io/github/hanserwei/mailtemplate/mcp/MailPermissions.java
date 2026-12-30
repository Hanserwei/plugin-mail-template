package io.github.hanserwei.mailtemplate.mcp;

import static io.github.hanserwei.mailtemplate.contract.Requests.JSON;

import io.github.hanserwei.mailtemplate.service.Caller;
import java.util.stream.Collectors;
import reactor.core.publisher.Mono;
import run.halo.app.core.extension.Role;
import run.halo.app.core.user.service.RoleService;
import run.halo.app.extension.ExtensionUtil;
import run.halo.app.extension.ReactiveExtensionClient;

/** The MCP gateway checks key scope. Its synthetic ROLE_super-role is not the owner's RBAC. */
record MailPermissions(ReactiveExtensionClient client, RoleService roles) {
    enum Permission {
        VIEW("view"), MANAGE("manage"), VERIFY("verify");

        final String role;
        final String permission;

        Permission(String suffix) {
            this.role = "mail-template-role-" + suffix;
            this.permission = "plugin:mail-template:" + suffix;
        }

        boolean grantedBy(Role candidate) {
            var metadata = candidate.getMetadata();
            if (metadata == null || !role.equals(metadata.getName()) || ExtensionUtil.isDeleted(candidate)
                || metadata.getAnnotations() == null) {
                return false;
            }
            var value = metadata.getAnnotations().get(Role.UI_PERMISSIONS_ANNO);
            if (value == null) {
                return false;
            }
            var items = JSON.readTree(value);
            return items.isArray() && items.valueStream()
                .anyMatch(item -> item.isString() && permission.equals(item.asString()));
        }
    }

    Mono<Boolean> allowed(Permission required) {
        return Caller.name().flatMap(name -> Caller.active(client, name)
                .flatMap(user -> roles.getRolesByUsername(name).collect(Collectors.toSet()))
                .filter(names -> !names.isEmpty())
                .flatMap(names -> roles.listPermissions(names).any(required::grantedBy)))
            .defaultIfEmpty(false).onErrorReturn(false);
    }
}
