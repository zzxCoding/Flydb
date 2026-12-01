package com.flydb.web;

import com.sun.net.httpserver.Headers;
import java.time.Clock;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/** 浏览器用短期会话访问工作台，个人凭据只在首次登录时使用。 */
final class TeamBrowserSessions {
    static final String PROOF_HEADER = "X-Flydb-Session";
    private static final int MAX_PER_ACTOR = 32;
    private final Map<String, Session> active = new LinkedHashMap<>();
    private final Clock clock;

    TeamBrowserSessions(Clock clock) { this.clock = clock; }

    private static final class Session {
        final String actor, proof, origin;
        final long deadline;
        Session(String actor, String proof, String origin, long deadline) {
            this.actor = actor; this.proof = proof; this.origin = origin; this.deadline = deadline;
        }
    }

    synchronized String start(String actor, String origin, String cookieName, boolean remember, Headers request, Headers response) {
        long now = clock.millis();
        active.values().removeIf(s -> s.deadline <= now);
        String previous = cookie(request, cookieName);
        Session existing = active.get(previous);
        if (existing != null && existing.origin.equals(origin)) active.remove(previous);
        // 每个账号独立限制同时登录的设备数量，保留最近创建的会话。
        int count = 0;
        String oldest = null;
        for (Map.Entry<String, Session> entry : active.entrySet()) {
            if (entry.getValue().actor.equals(actor)) {
                if (oldest == null) oldest = entry.getKey();
                count++;
            }
        }
        if (count >= MAX_PER_ACTOR) active.remove(oldest);
        Duration ttl = remember ? Duration.ofDays(7) : Duration.ofHours(12);
        String key = WebServer.random(), proof = WebServer.random();
        active.put(key, new Session(actor, proof, origin, now + ttl.toMillis()));
        response.add("Set-Cookie", cookieName + "=" + key + flags(origin) + (remember ? "; Max-Age=" + ttl.getSeconds() : ""));
        return proof;
    }

    synchronized String authenticate(Headers request, String origin, String cookieName) {
        String key = cookie(request, cookieName);
        Session session = active.get(key);
        if (session != null && session.deadline <= clock.millis()) {
            active.remove(key);
            session = null;
        }
        // Cookie 由浏览器自动发送，配对值限定在登录页面的源（包括端口）。
        if (session == null || !session.origin.equals(origin) || !session.proof.equals(request.getFirst(PROOF_HEADER)))
            throw new WebException(401, "SESSION_EXPIRED", "登录已失效，请重新登录");
        return session.actor;
    }

    synchronized void end(Headers request, String origin, String cookieName, Headers response) {
        authenticate(request, origin, cookieName);
        active.remove(cookie(request, cookieName));
        response.add("Set-Cookie", cookieName + "=" + flags(origin) + "; Max-Age=0");
    }
    synchronized void revokeActor(String actor) { active.values().removeIf(s -> s.actor.equals(actor)); }

    private static String flags(String origin) {
        return "; Path=/; HttpOnly; SameSite=Strict" + (origin.startsWith("https://") ? "; Secure" : "");
    }

    private static String cookie(Headers request, String name) {
        String header = request.getFirst("Cookie");
        if (header != null) for (String part : header.split(";")) {
            String pair = part.trim();
            if (pair.startsWith(name + "=")) return pair.substring(name.length() + 1);
        }
        return "";
    }
}
