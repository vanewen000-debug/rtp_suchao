package com.susuper.javahub.config;

import com.susuper.javahub.support.ApiException;
import com.susuper.javahub.support.AuthUser;
import com.susuper.javahub.support.JwtService;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

@Component
public class AuthInterceptor implements HandlerInterceptor {

    private final JwtService jwtService;

    public AuthInterceptor(JwtService jwtService) {
        this.jwtService = jwtService;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        String header = request.getHeader("Authorization");
        if (header == null || !header.startsWith("Bearer ")) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "missing token");
        }
        String token = header.substring("Bearer ".length()).trim();
        try {
            AuthUser user = jwtService.parse(token);
            request.setAttribute(AuthUser.REQUEST_ATTR, user);
            return true;
        } catch (Exception ex) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "invalid token");
        }
    }
}
