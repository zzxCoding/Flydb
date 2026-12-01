package com.flydb.web;

import com.sun.net.httpserver.Headers;
import java.time.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class TeamBrowserSessionsTest {
    @Test void rememberedSessionsHaveBoundedLifetimeAndServerSideSignOut() {
        final Instant[] now = {Instant.parse("2026-12-01T00:00:00Z")};
        Clock clock = new Clock() {
            public ZoneId getZone() { return ZoneOffset.UTC; }
            public Clock withZone(ZoneId zone) { return this; }
            public Instant instant() { return now[0]; }
        };
        TeamBrowserSessions sessions = new TeamBrowserSessions(clock);
        String origin = "https://flydb.example", name = "flydb_test";
        Headers request = new Headers(), response = new Headers();
        String proof = sessions.start("@qa", origin, name, true, request, response);
        String cookie = response.getFirst("Set-Cookie");
        assertThat(cookie).contains("HttpOnly","SameSite=Strict","Secure","Max-Age=604800");
        request.set("Cookie", cookie.split(";",2)[0]);
        request.set(TeamBrowserSessions.PROOF_HEADER, proof);
        assertThat(sessions.authenticate(request,origin,name)).isEqualTo("@qa");
        now[0] = now[0].plus(Duration.ofDays(7));
        assertThatThrownBy(() -> sessions.authenticate(request,origin,name)).hasFieldOrPropertyWithValue("status",401);
        response.clear();
        request.set(TeamBrowserSessions.PROOF_HEADER, sessions.start("@qa",origin,name,false,request,response));
        assertThat(response.getFirst("Set-Cookie")).doesNotContain("Max-Age");
        request.set("Cookie",response.getFirst("Set-Cookie").split(";",2)[0]);
        sessions.end(request,origin,name,new Headers());
        assertThatThrownBy(() -> sessions.authenticate(request,origin,name)).hasFieldOrPropertyWithValue("status",401);
    }
}
