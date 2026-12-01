/*
 * SteVe - SteckdosenVerwaltung - https://github.com/steve-community/steve
 * Copyright (C) 2013-2026 SteVe Community Team
 * All Rights Reserved.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */
package de.rwth.idsg.steve.web.ui;

import de.rwth.idsg.steve.config.SteveProperties;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;

import java.net.URI;
import java.net.URISyntaxException;
import java.time.Duration;

/**
 * Own addition (branch ui-m365): switch between the old and the new layout.
 *
 * Both addresses store the choice in a long-lived cookie and send the user back to the page they came from
 * (only pages of this server under /manager), otherwise to Home. They are reachable without signing in, so that the
 * choice also applies to the sign-in page; the cookie only changes the look.
 */
@Controller
@RequestMapping(SteveProperties.SPRING_MANAGER_MAPPING)
public class UiLayoutController {

    public static final String NEW_UI_PATH = "/newui";
    public static final String OLD_UI_PATH = "/oldui";

    private static final Duration COOKIE_LIFETIME = Duration.ofDays(3650);
    private static final String HOME = SteveProperties.SPRING_MANAGER_MAPPING + "/home";

    @GetMapping(NEW_UI_PATH)
    public String newUi(HttpServletRequest request, HttpServletResponse response) {
        return choose(UiLayout.NEW, request, response);
    }

    @GetMapping(OLD_UI_PATH)
    public String oldUi(HttpServletRequest request, HttpServletResponse response) {
        return choose(UiLayout.OLD, request, response);
    }

    private static String choose(String layout, HttpServletRequest request, HttpServletResponse response) {
        String contextPath = request.getContextPath();

        ResponseCookie cookie = ResponseCookie.from(UiLayout.COOKIE_NAME, layout)
            .path(contextPath.isEmpty() ? "/" : contextPath)
            .maxAge(COOKIE_LIFETIME)
            .httpOnly(true)
            .secure(request.isSecure())
            .sameSite("Lax")
            .build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());

        return "redirect:" + backTarget(request, contextPath);
    }

    /**
     * The page the user came from, relative to the context path, or Home. Only pages of this server under /manager are
     * accepted, never the switch addresses themselves.
     */
    private static String backTarget(HttpServletRequest request, String contextPath) {
        String referer = request.getHeader(HttpHeaders.REFERER);
        if (referer == null || referer.isBlank()) {
            return HOME;
        }

        URI uri;
        try {
            uri = new URI(referer);
        } catch (URISyntaxException e) {
            return HOME;
        }

        if (uri.getHost() != null && !uri.getHost().equalsIgnoreCase(request.getServerName())) {
            return HOME;
        }

        String path = uri.getRawPath();
        String managerPrefix = contextPath + SteveProperties.SPRING_MANAGER_MAPPING + "/";
        if (path == null || !path.startsWith(managerPrefix)) {
            return HOME;
        }

        String target = path.substring(contextPath.length());
        if (target.equals(SteveProperties.SPRING_MANAGER_MAPPING + NEW_UI_PATH)
            || target.equals(SteveProperties.SPRING_MANAGER_MAPPING + OLD_UI_PATH)) {
            return HOME;
        }
        if (uri.getRawQuery() != null) {
            target += "?" + uri.getRawQuery();
        }
        return target;
    }
}
