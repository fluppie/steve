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

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.regex.Pattern;

/**
 * Own addition (branch ui-m365): decides per request whether the old (upstream) or the new layout is used.
 *
 * The choice is stored per browser in the cookie {@link #COOKIE_NAME} (set via /manager/newui and /manager/oldui,
 * see {@link UiLayoutController}). Without that cookie, the server-wide default applies
 * ("steve.ui.default-layout", "old" unless configured otherwise), so an update changes nothing for anyone who did
 * not choose.
 *
 * Templates use it as {@code ${@uiLayout.newUi}}, {@code ${@uiLayout.accentColor}} and {@code ${@uiLayout.appName}}.
 */
@Slf4j
@Component("uiLayout")
public class UiLayout {

    public static final String COOKIE_NAME = "steve-ui";
    public static final String NEW = "new";
    public static final String OLD = "old";

    private static final String DEFAULT_ACCENT = "#0f548c";
    private static final Pattern HEX_COLOR = Pattern.compile("^#[0-9a-fA-F]{6}$");

    private final boolean newIsDefault;
    private final String accentColor;
    private final String appName;

    public UiLayout(@Value("${steve.ui.default-layout:old}") String defaultLayout,
                    @Value("${steve.ui.accent-color:" + DEFAULT_ACCENT + "}") String accentColor,
                    @Value("${steve.ui.app-name:SteVe}") String appName) {
        this.newIsDefault = NEW.equalsIgnoreCase(defaultLayout.trim());

        // only a plain #rrggbb value: the color is written into a style attribute
        if (HEX_COLOR.matcher(accentColor.trim()).matches()) {
            this.accentColor = accentColor.trim();
        } else {
            log.warn("steve.ui.accent-color '{}' is not a #rrggbb color, using {}", accentColor, DEFAULT_ACCENT);
            this.accentColor = DEFAULT_ACCENT;
        }

        this.appName = appName.isBlank() ? "SteVe" : appName.trim();
    }

    public boolean isNewUi() {
        String choice = cookieValue();
        if (NEW.equals(choice)) {
            return true;
        } else if (OLD.equals(choice)) {
            return false;
        }
        return newIsDefault;
    }

    public String getAccentColor() {
        return accentColor;
    }

    public String getAppName() {
        return appName;
    }

    /**
     * Name of the signed-in web user, or null on pages without a signed-in user (e.g. the sign-in page).
     */
    public String getUserName() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated() || auth instanceof AnonymousAuthenticationToken) {
            return null;
        }
        return auth.getName();
    }

    private static String cookieValue() {
        if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs)) {
            return null;
        }
        HttpServletRequest request = attrs.getRequest();
        Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return null;
        }
        for (Cookie cookie : cookies) {
            if (COOKIE_NAME.equals(cookie.getName())) {
                return cookie.getValue();
            }
        }
        return null;
    }
}
