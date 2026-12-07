// SpecTest text editor island: a transparent textarea over server-highlighted text (same font and metrics).
// While typing, the overlay shows the plain text at once; the server's highlighting replaces it when the live check
// (HTMX, see verification/show.html) answers for exactly the text in the editor.
(function () {
  "use strict";

  var area = document.querySelector("[data-spec-editor]");
  var overlay = document.querySelector("[data-spec-highlight]");
  var gutter = document.querySelector("[data-spec-gutter]");
  var sent = null;

  function escape(text) {
    return text.replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;");
  }

  // The server's lines have no final line break; a final break needs a character after it, or the overlay is one
  // line shorter than the textarea.
  function showOverlay(html) {
    overlay.innerHTML = html.replace(/\n$/, "") + (area.value.slice(-1) === "\n" ? "\n " : "");
  }

  function renumber() {
    var count = area.value.replace(/\n$/, "").split("\n").length;
    if (gutter.textContent.split("\n").length === count) return;
    var numbers = [];
    for (var i = 1; i <= count; i++) numbers.push(i);
    gutter.textContent = numbers.join("\n");
  }

  function sync() {
    overlay.style.transform = "translate(" + -area.scrollLeft + "px," + -area.scrollTop + "px)";
    gutter.style.transform = "translateY(" + -area.scrollTop + "px)";
  }

  function edited() {
    area.dispatchEvent(new Event("input", { bubbles: true }));
  }

  function lineStart(text, position) {
    return text.lastIndexOf("\n", position - 1) + 1;
  }

  if (area) {
    showOverlay(overlay.innerHTML);
    area.addEventListener("input", function () {
      showOverlay(escape(area.value));
      renumber();
      sync();
    });
    area.addEventListener("scroll", sync);

    area.addEventListener("keydown", function (event) {
      // Tabs are not allowed in SpecTest: Tab inserts two spaces.
      if (event.key === "Tab" && !event.shiftKey && !event.ctrlKey && !event.altKey && !event.metaKey) {
        event.preventDefault();
        area.setRangeText("  ", area.selectionStart, area.selectionEnd, "end");
        edited();
      } else if (event.key === "Enter" && !event.shiftKey && !event.ctrlKey && !event.altKey && !event.metaKey) {
        // Keep the indentation; one step deeper after a line ending in ":".
        var start = lineStart(area.value, area.selectionStart);
        var line = area.value.slice(start, area.selectionStart);
        var indent = line.match(/^ */)[0] + (/:\s*$/.test(line) ? "  " : "");
        event.preventDefault();
        area.setRangeText("\n" + indent, area.selectionStart, area.selectionEnd, "end");
        edited();
      } else if (event.key === "s" && (event.ctrlKey || event.metaKey)) {
        event.preventDefault();
        area.form.requestSubmit();
      }
    });

    document.addEventListener("htmx:configRequest", function (event) {
      if (event.detail.elt === area) sent = area.value;
    });
    document.addEventListener("htmx:afterSettle", function () {
      var next = document.getElementById("spec-highlight-next");
      if (next && sent === area.value) showOverlay(next.innerHTML);
    });
  }

  // Dismissing a requirement change leaves the page: ask before unsaved text is lost.
  document.addEventListener("submit", function (event) {
    if (event.target.id !== "spec-dismiss" || !area || area.value === area.defaultValue) return;
    if (!confirm("Leave without saving your changes to the text?")) event.preventDefault();
  }, true);

  // Problems and outline entries jump to their line (and column, in the editor).
  document.addEventListener("click", function (event) {
    var button = event.target.closest("[data-goto-line]");
    if (!button) return;
    var line = parseInt(button.getAttribute("data-goto-line"), 10);
    var column = parseInt(button.getAttribute("data-goto-column"), 10) || 1;
    var height = parseFloat(getComputedStyle(overlay).lineHeight);
    if (area) {
      var lines = area.value.split("\n");
      var offset = 0;
      for (var i = 0; i < line - 1 && i < lines.length; i++) offset += lines[i].length + 1;
      offset += Math.min(column - 1, (lines[line - 1] || "").length);
      area.focus();
      area.setSelectionRange(offset, offset);
      area.scrollTop = Math.max(0, (line - 4) * height);
      sync();
    } else {
      overlay.closest(".spec-code").scrollTop = Math.max(0, (line - 4) * height);
    }
  });
})();
