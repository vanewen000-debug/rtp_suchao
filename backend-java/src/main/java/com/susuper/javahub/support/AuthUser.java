package com.susuper.javahub.support;

public class AuthUser {

    public static final String REQUEST_ATTR = "authUser";

    private final long userId;
    private final String username;
    private final String role;
    private final Long cityId;

    public AuthUser(long userId, String username, String role, Long cityId) {
        this.userId = userId;
        this.username = username;
        this.role = role;
        this.cityId = cityId;
    }

    public long getUserId() {
        return userId;
    }

    public String getUsername() {
        return username;
    }

    public String getRole() {
        return role;
    }

    public Long getCityId() {
        return cityId;
    }

    public boolean isSuperAdmin() {
        return "super_admin".equals(role);
    }
}
