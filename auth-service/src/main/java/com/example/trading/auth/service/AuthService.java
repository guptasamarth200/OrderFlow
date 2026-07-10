package com.example.trading.auth.service;

import com.example.trading.auth.dto.AuthResponse;
import com.example.trading.auth.dto.LoginRequest;
import com.example.trading.auth.dto.RegisterRequest;
import com.example.trading.auth.model.RefreshToken;
import com.example.trading.auth.model.UserAccount;
import com.example.trading.auth.repository.RefreshTokenRepository;
import com.example.trading.auth.repository.UserAccountRepository;
import com.example.trading.common.security.JwtTokenService;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;

@Service
public class AuthService {
    private final UserAccountRepository users;
    private final RefreshTokenRepository refreshTokens;
    private final PasswordEncoder passwordEncoder;
    private final JwtTokenService jwtTokenService;

    public AuthService(UserAccountRepository users, RefreshTokenRepository refreshTokens, PasswordEncoder passwordEncoder, JwtTokenService jwtTokenService) {
        this.users = users;
        this.refreshTokens = refreshTokens;
        this.passwordEncoder = passwordEncoder;
        this.jwtTokenService = jwtTokenService;
    }

    @Transactional
    public AuthResponse register(RegisterRequest request) {
        users.findByEmail(request.email()).ifPresent(existing -> { throw new IllegalArgumentException("email already registered"); });
        UserAccount user = new UserAccount();
        user.setEmail(request.email().toLowerCase());
        user.setPasswordHash(passwordEncoder.encode(request.password()));
        users.save(user);
        return issue(user);
    }

    @Transactional
    public AuthResponse login(LoginRequest request) {
        UserAccount user = users.findByEmail(request.email().toLowerCase()).orElseThrow(() -> new IllegalArgumentException("invalid credentials"));
        if (!passwordEncoder.matches(request.password(), user.getPasswordHash())) {
            throw new IllegalArgumentException("invalid credentials");
        }
        return issue(user);
    }

    private AuthResponse issue(UserAccount user) {
        String access = jwtTokenService.createAccessToken(user.getId().toString(), user.getRole());
        String refresh = UUID.randomUUID() + "." + UUID.randomUUID();
        RefreshToken token = new RefreshToken();
        token.setUserId(user.getId());
        token.setTokenHash(sha256(refresh));
        token.setExpiresAt(Instant.now().plusSeconds(2_592_000));
        refreshTokens.save(token);
        return new AuthResponse(user.getId(), access, refresh, user.getRole());
    }

    private String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
