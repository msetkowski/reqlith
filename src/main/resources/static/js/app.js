// Global behaviour shared by every page: CSRF for HTMX requests, Mermaid rendering, the sticky project header and the
// collapsible side navigation groups.
(function () {
  "use strict";

  // Send the Spring Security CSRF token with every HTMX request.
  document.addEventListener("htmx:configRequest", function (event) {
    var token = document.querySelector('meta[name="_csrf"]');
    var header = document.querySelector('meta[name="_csrf_header"]');
    if (token && header) {
      event.detail.headers[header.content] = token.content;
    }
  });

  // <button data-copy="text"> copies its text to the clipboard.
  document.addEventListener("click", function (event) {
    var button = event.target.closest("[data-copy]");
    if (!button || !navigator.clipboard) return;
    navigator.clipboard.writeText(button.getAttribute("data-copy")).then(function () {
      var label = button.textContent;
      button.textContent = "Copied";
      setTimeout(function () { button.textContent = label; }, 1500);
    });
  });

  // <button data-reveal="id"> shows the hidden element with that id (a form kept out of the way until needed) and
  // hides itself; <button data-conceal="id"> inside it hides it again and brings the reveal button back.
  document.addEventListener("click", function (event) {
    var reveal = event.target.closest("[data-reveal]");
    var conceal = event.target.closest("[data-conceal]");
    var id = reveal ? reveal.getAttribute("data-reveal") : conceal ? conceal.getAttribute("data-conceal") : null;
    var target = id && document.getElementById(id);
    if (!target) return;
    var opener = document.querySelector('[data-reveal="' + id + '"]');
    target.hidden = !reveal;
    if (opener) opener.hidden = !!reveal;
    if (reveal) {
      var field = target.querySelector("input, select, textarea");
      if (field) field.focus();
    } else if (opener) {
      opener.focus();
    }
  });

  // The theme picked in the account menu (data-theme on <html>), else the OS preference.
  function darkTheme() {
    var theme = document.documentElement.getAttribute("data-theme");
    if (theme) return theme === "dark";
    return window.matchMedia && window.matchMedia("(prefers-color-scheme: dark)").matches;
  }

  var mermaidReady = false;
  function initMermaid() {
    if (mermaidReady || !window.mermaid) return !!window.mermaid;
    window.mermaid.initialize({
      startOnLoad: false,
      securityLevel: "strict",
      theme: darkTheme() ? "dark" : "neutral",
      fontFamily: "IBM Plex Sans, system-ui, sans-serif"
    });
    mermaidReady = true;
    return true;
  }

  // Renders every not-yet-rendered <pre class="mermaid"> below root.
  // Server-side markdown emits mermaid fences as <pre class="mermaid">source</pre>.
  function renderMermaid(root) {
    var nodes = (root || document).querySelectorAll("pre.mermaid:not([data-processed])");
    if (!nodes.length || !initMermaid()) return Promise.resolve();
    return window.mermaid.run({ nodes: nodes, suppressErrors: true });
  }
  window.reqlith = { renderMermaid: renderMermaid };

  // On project pages the header is sticky (except on narrow screens); --header-h tells the side navigation
  // and anchor targets how much room it takes (it grows when the breadcrumbs wrap).
  function trackHeaderHeight() {
    var header = document.querySelector(".app-header");
    if (!header || !document.querySelector(".workbench")) return;
    var update = function () {
      var sticky = getComputedStyle(header).position === "sticky";
      document.documentElement.style.setProperty("--header-h", (sticky ? header.offsetHeight : 0) + "px");
    };
    update();
    if (window.ResizeObserver) new ResizeObserver(update).observe(header);
  }

  // Side navigation groups: the group of the current page stays open; the others keep the state the person chose
  // (stored per browser; storage may be unavailable, then they simply start as rendered).
  function navGroups() {
    document.querySelectorAll("details[data-nav-group]").forEach(function (group) {
      var key = "reqlith.nav." + group.getAttribute("data-nav-group");
      if (group.getAttribute("data-active") !== "true") {
        try {
          var stored = localStorage.getItem(key);
          if (stored === "open") group.open = true;
          if (stored === "closed") group.open = false;
        } catch (e) { /* no storage */ }
      }
      group.addEventListener("toggle", function () {
        try { localStorage.setItem(key, group.open ? "open" : "closed"); } catch (e) { /* no storage */ }
      });
    });
  }

  document.addEventListener("DOMContentLoaded", function () {
    navGroups();
    trackHeaderHeight();
    renderMermaid(document).finally(function () { window.mermaidDone = true; });
  });
  document.addEventListener("htmx:afterSettle", function (event) {
    renderMermaid(event.detail.elt);
  });
})();
