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
package de.rwth.idsg.steve.web.api;

import de.rwth.idsg.steve.config.SteveProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;

/**
 * Own addition (branch production): registers {@link ApiAccessLogFilter} for the REST API only, ahead of Spring
 * Security, so that rejected calls (401) are measured too.
 */
@Configuration
public class ApiAccessLogConfiguration {

    @Bean
    public FilterRegistrationBean<ApiAccessLogFilter> apiAccessLogFilter() {
        FilterRegistrationBean<ApiAccessLogFilter> bean = new FilterRegistrationBean<>(new ApiAccessLogFilter());
        bean.addUrlPatterns(SteveProperties.API_MAPPING + "/*");
        bean.setOrder(Ordered.HIGHEST_PRECEDENCE);
        bean.setName("apiAccessLogFilter");
        return bean;
    }
}
