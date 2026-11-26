package com.soartv.security;

import com.soartv.common.BizException;
import com.soartv.common.ErrorCode;
import com.soartv.config.AppProperties;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import java.util.List;
import java.util.Map;

@Component
public class JwtService {

    private static final String CLAIM_TYPE = "typ";
    private static final String CLAIM_ROLES = "roles";
    private static final String CLAIM_CANVAS = "cid";
    private static final String TYPE_ACCESS = "access";
    private static final String TYPE_COLLAB = "collab";

    private final SecretKey key;
    private final String issuer;
    private final long accessMinutes;

    public JwtService(AppProperties props) {
        String secret = props.getJwt().getSecret();
        if (secret == null || secret.getBytes(StandardCharsets.UTF_8).length < 32) {
            throw new IllegalStateException("app.jwt.secret 必须至少 32 字节");
        }
        this.key = Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
        this.issuer = props.getJwt().getIssuer();
        this.accessMinutes = props.getJwt().getAccessTokenMinutes();
    }

    public String issueAccessToken(Long userId, String username, List<String> roles) {
        Instant now = Instant.now();
        return Jwts.builder()
                .issuer(issuer)
                .subject(String.valueOf(userId))
                .claims(Map.of("username", username, CLAIM_ROLES, roles, CLAIM_TYPE, TYPE_ACCESS))
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plus(accessMinutes, ChronoUnit.MINUTES)))
                .signWith(key)
                .compact();
    }

    public AuthUser parseAccessToken(String token) {
        try {
            Claims claims = Jwts.parser().verifyWith(key).requireIssuer(issuer).build()
                    .parseSignedClaims(token).getPayload();
            if (!TYPE_ACCESS.equals(claims.get(CLAIM_TYPE, String.class))) {
                throw new BizException(ErrorCode.TOKEN_EXPIRED);
            }
            Long userId = Long.valueOf(claims.getSubject());
            String username = claims.get("username", String.class);
            @SuppressWarnings("unchecked")
            List<String> roles = claims.get(CLAIM_ROLES, List.class);
            return new AuthUser(userId, username, roles == null ? java.util.Set.of() : java.util.Set.copyOf(roles));
        } catch (io.jsonwebtoken.ExpiredJwtException ex) {
            throw new BizException(ErrorCode.TOKEN_EXPIRED);
        } catch (JwtException | IllegalArgumentException ex) {
            throw new BizException(ErrorCode.UNAUTHORIZED);
        }
    }

    /**
     * 协同票据：WebSocket 握手带不了 Authorization 头，所以先走一次 REST 换一张
     * 短时票据，直接把「用户 + 画布」绑进签名里，握手时校验即可。
     */
    public String issueCollabTicket(Long userId, String username, Long canvasId, int minutes) {
        Instant now = Instant.now();
        return Jwts.builder()
                .issuer(issuer)
                .subject(String.valueOf(userId))
                .claims(Map.of("username", username, CLAIM_TYPE, TYPE_COLLAB, CLAIM_CANVAS, canvasId))
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plus(minutes, ChronoUnit.MINUTES)))
                .signWith(key)
                .compact();
    }

    /** 校验协同票据，并确认它确实是发给这张画布的（不能拿 A 画的票进 B 画）。 */
    public AuthUser parseCollabTicket(String token, Long canvasId) {
        try {
            Claims claims = Jwts.parser().verifyWith(key).requireIssuer(issuer).build()
                    .parseSignedClaims(token).getPayload();
            if (!TYPE_COLLAB.equals(claims.get(CLAIM_TYPE, String.class))) {
                throw new BizException(ErrorCode.UNAUTHORIZED);
            }
            Object rawCanvas = claims.get(CLAIM_CANVAS);
            long ticketCanvas = rawCanvas instanceof Number n ? n.longValue()
                    : Long.parseLong(String.valueOf(rawCanvas));
            if (canvasId == null || ticketCanvas != canvasId) {
                throw new BizException(ErrorCode.UNAUTHORIZED);
            }
            Long userId = Long.valueOf(claims.getSubject());
            String username = claims.get("username", String.class);
            return new AuthUser(userId, username, java.util.Set.of());
        } catch (io.jsonwebtoken.ExpiredJwtException ex) {
            throw new BizException(ErrorCode.TOKEN_EXPIRED);
        } catch (JwtException | IllegalArgumentException ex) {
            throw new BizException(ErrorCode.UNAUTHORIZED);
        }
    }

    public long accessTokenSeconds() {
        return accessMinutes * 60;

    }
}
