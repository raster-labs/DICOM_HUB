package com.kauvery.dicomhub.security.auth;

import com.kauvery.dicomhub.domain.entity.HubUser;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;

/**
 * Authenticated Spring Security principal backed by a verified on-premise HubUser
 * and cryptographically validated JWT session.
 */
public class HubUserPrincipal implements UserDetails {

    private final HubUser user;
    private final String jti;
    private final List<GrantedAuthority> authorities;

    public HubUserPrincipal(HubUser user, String jti) {
        this.user = user;
        this.jti = jti;
        this.authorities = buildAuthorities(user);
    }

    private static List<GrantedAuthority> buildAuthorities(HubUser user) {
        List<GrantedAuthority> list = new ArrayList<>();
        String role = user.getUserRole() != null ? user.getUserRole().trim().toUpperCase(Locale.ROOT) : "OPERATOR";
        list.add(new SimpleGrantedAuthority("ROLE_" + role));
        boolean isSuper = "SUPER_USER".equals(role);
        if (isSuper || user.isCanViewDicomConfig()) {
            list.add(new SimpleGrantedAuthority("PERM_DICOM_VIEW"));
        }
        if (isSuper || user.isCanCreateDicomConfig()) {
            list.add(new SimpleGrantedAuthority("PERM_DICOM_CREATE"));
        }
        if (isSuper || user.isCanEditDicomConfig()) {
            list.add(new SimpleGrantedAuthority("PERM_DICOM_EDIT"));
        }
        if (isSuper || user.isCanDeleteDicomConfig()) {
            list.add(new SimpleGrantedAuthority("PERM_DICOM_DELETE"));
        }
        if (isSuper || user.isCanManageUsers()) {
            list.add(new SimpleGrantedAuthority("PERM_MANAGE_USERS"));
        }
        return List.copyOf(list);
    }

    public HubUser getUser() {
        return user;
    }

    public UUID getUserId() {
        return user.getId();
    }

    public UUID getSiteId() {
        return user.getSiteId();
    }

    public String getJti() {
        return jti;
    }

    @Override
    public Collection<? extends GrantedAuthority> getAuthorities() {
        return authorities;
    }

    @Override
    public String getPassword() {
        return user.getPasswordHash();
    }

    @Override
    public String getUsername() {
        return user.getUsername();
    }

    @Override
    public boolean isEnabled() {
        return user.isActive();
    }

    @Override
    public boolean isAccountNonLocked() {
        return user.getLockedUntil() == null || !user.getLockedUntil().isAfter(java.time.OffsetDateTime.now());
    }
}
