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
// Own addition (branch ui-m365): behaviour of the new layout (00-layout-new.html).
// - marks the menu item of the current page
// - collapses the menu (desktop: icons only, remembered per browser; phone: menu slides in and out)
(function () {
    'use strict';

    var body = document.body;
    var toggle = document.querySelector('.nu-nav-toggle');
    var nav = document.getElementById('nu-nav');
    if (!toggle || !nav) {
        return;
    }

    // current page: longest data-match prefix of the path (after the context path)
    var ctx = (document.querySelector('meta[name="ctx-path"]') || {}).content || '/';
    var path = window.location.pathname;
    if (ctx.length > 1 && path.indexOf(ctx) === 0) {
        path = '/' + path.substring(ctx.length);
    }
    var best = null;
    var bestLen = 0;
    nav.querySelectorAll('a[data-match]').forEach(function (a) {
        var m = a.getAttribute('data-match');
        if ((path === m || path.indexOf(m + '/') === 0) && m.length > bestLen) {
            best = a;
            bestLen = m.length;
        }
    });
    if (best) {
        best.setAttribute('aria-current', 'page');
    }

    // the top bar wraps to two rows on a phone: the slide-in menu starts below its real height
    var top = document.querySelector('.nu-top');
    function topHeight() {
        if (top) {
            body.style.setProperty('--nu-top-actual', top.offsetHeight + 'px');
        }
    }
    topHeight();
    window.addEventListener('resize', topHeight);

    var mobile = window.matchMedia('(max-width: 768px)');
    var KEY = 'steve-ui-nav-collapsed';

    function store(value) {
        try { window.localStorage.setItem(KEY, value); } catch (e) { /* not available: ignore */ }
    }

    function stored() {
        try { return window.localStorage.getItem(KEY); } catch (e) { return null; }
    }

    function expanded() {
        return mobile.matches ? body.classList.contains('nu-nav-open') : !body.classList.contains('nu-nav-collapsed');
    }

    function sync() {
        var open = expanded();
        toggle.setAttribute('aria-expanded', open ? 'true' : 'false');
        toggle.setAttribute('aria-label', open ? 'Collapse navigation' : 'Expand navigation');
    }

    if (stored() === '1') {
        body.classList.add('nu-nav-collapsed');
    }
    sync();

    toggle.addEventListener('click', function () {
        if (mobile.matches) {
            body.classList.toggle('nu-nav-open');
        } else {
            body.classList.toggle('nu-nav-collapsed');
            store(body.classList.contains('nu-nav-collapsed') ? '1' : '0');
        }
        sync();
    });

    document.addEventListener('keydown', function (e) {
        if (e.key === 'Escape' && mobile.matches && body.classList.contains('nu-nav-open')) {
            body.classList.remove('nu-nav-open');
            sync();
            toggle.focus();
        }
    });

    mobile.addEventListener('change', function () {
        body.classList.remove('nu-nav-open');
        sync();
    });
})();
