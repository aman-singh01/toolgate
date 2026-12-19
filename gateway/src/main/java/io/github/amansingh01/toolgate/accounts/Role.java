package io.github.amansingh01.toolgate.accounts;

import java.util.List;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

/**
 * What a person may do. Each role includes the ones below it: a viewer reads pins, the audit log,
 * held calls and sessions; an approver can also approve or deny held calls; an admin can do
 * everything, including secrets, pin reviews and accounts.
 */
public enum Role {
    VIEWER,
    APPROVER,
    ADMIN;

    public List<GrantedAuthority> authorities() {
        return switch (this) {
            case ADMIN -> List.of(authority(ADMIN), authority(APPROVER), authority(VIEWER));
            case APPROVER -> List.of(authority(APPROVER), authority(VIEWER));
            case VIEWER -> List.of(authority(VIEWER));
        };
    }

    private static GrantedAuthority authority(Role role) {
        return new SimpleGrantedAuthority("ROLE_" + role.name());
    }
}
