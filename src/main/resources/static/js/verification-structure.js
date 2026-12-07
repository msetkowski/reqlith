// Structure editor of verification specs: adds and removes rows and table columns, and shows the fields that fit a
// statement's kind and operator. Rows get fresh indexes (the server reads them sorted, gaps are fine), so nothing
// is renumbered. The server builds the SpecTest text from the fields and reports problems by field.
(function () {
  "use strict";

  var UNARY = ["exists", "missing", "changed", "unchanged", "expression"];
  var TOLERANT = ["==", "!="];
  var next = Date.now() % 1000000000;

  function form() {
    return document.querySelector("form.se-editor");
  }

  function changed() {
    var f = form();
    if (f) f.dispatchEvent(new Event("input", { bubbles: true }));
  }

  function show(element, visible) {
    if (element) element.hidden = !visible;
  }

  // A statement shows the parts of its kind (assert, if, rules); an assertion hides value and tolerance as needed.
  function statement(row) {
    var kind = row.querySelector("[data-st-kind]").value;
    row.querySelectorAll("[data-kind-part]").forEach(function (part) {
      show(part, part.getAttribute("data-kind-part") === kind);
    });
    var op = row.querySelector("[data-st-op]").value;
    row.querySelector(".se-assert").classList.toggle("whole", op === "expression");
    show(row.querySelector("[data-st-right]"), UNARY.indexOf(op) < 0);
    show(row.querySelector("[data-st-within]"), TOLERANT.indexOf(op) >= 0);
  }

  function vary(row) {
    var kind = row.querySelector("[data-vary-form]").value;
    row.querySelector("[data-vary-a-label]").textContent = kind === "around" ? "around" : kind === "list" ? "in" : "from";
    row.querySelector("[data-vary-b-label]").textContent = kind === "around" ? "by" : "to";
    show(row.querySelector("[data-vary-b-label]"), kind !== "list");
    row.querySelectorAll("[data-vary-b], [data-vary-step]").forEach(function (el) { show(el, kind !== "list"); });
  }

  function numberActions() {
    document.querySelectorAll('[data-rows="actions"] .se-num').forEach(function (num, i) { num.textContent = i + 1; });
    document.querySelectorAll('[data-rows="cases"] > tr > td.num').forEach(function (num, i) { num.textContent = i + 1; });
  }

  function init(root) {
    root.querySelectorAll(".se-statement").forEach(statement);
    root.querySelectorAll(".se-vary").forEach(vary);
    numberActions();
  }

  function addRow(button) {
    var name = button.getAttribute("data-add-row");
    var template = document.querySelector('template[data-template="' + name + '"]');
    var holder = document.createElement("div");
    holder.innerHTML = template.innerHTML.replace(/__i__/g, String(next++));
    var row = holder.firstElementChild;
    document.querySelector('[data-rows="' + name + '"]').appendChild(row);
    var kind = button.getAttribute("data-kind");
    if (kind) row.querySelector("[data-st-kind]").value = kind;
    init(row.parentElement);
    var input = row.querySelector("input");
    if (input) input.focus();
  }

  // Cases table: cells carry data-col and data-side ("in", "out"), rows are indexed like other rows.
  function columns(table, side) {
    return Array.prototype.map.call(table.querySelectorAll('thead th[data-side="' + side + '"]'), function (th) {
      return th.getAttribute("data-col");
    });
  }

  function cell(rowIndex, side, col) {
    var td = document.createElement("td");
    td.setAttribute("data-col", col);
    td.setAttribute("data-side", side);
    td.innerHTML = '<input class="input sm mono" aria-label="' + (side === "in" ? "Input value" : "Expected value") + '" name="cases.rows[' +
      rowIndex + "]." + side + "[" + col + ']">';
    return td;
  }

  function addCaseRow(table) {
    var index = next++;
    var tr = document.createElement("tr");
    tr.setAttribute("data-row", "");
    tr.setAttribute("data-index", index);
    tr.innerHTML = '<td class="num"></td><td class="sep" aria-hidden="true"></td>' +
      '<td class="note"><input class="input sm" aria-label="Note" name="cases.rows[' + index + '].note"></td>' +
      '<td><button class="se-x" type="button" data-remove-row aria-label="Remove row">×</button></td>';
    var sep = tr.querySelector(".sep");
    columns(table, "in").forEach(function (col) { tr.insertBefore(cell(index, "in", col), sep); });
    var note = tr.querySelector(".note");
    columns(table, "out").forEach(function (col) { tr.insertBefore(cell(index, "out", col), note); });
    table.querySelector("tbody").appendChild(tr);
    numberActions();
    var input = tr.querySelector("input");
    if (input) input.focus();
  }

  function addColumn(table, side) {
    var col = String(next++);
    var th = document.createElement("th");
    th.className = side;
    th.setAttribute("data-col", col);
    th.setAttribute("data-side", side);
    th.innerHTML = '<div class="row se-col"><input class="input sm mono" aria-label="' + (side === "in" ? "Input column" : "Output column") +
      '" placeholder="' + (side === "in" ? "input.path" : "output.path") + '" name="cases.' + (side === "in" ? "inputs" : "outputs") + "[" + col +
      ']"><button class="se-x" type="button" data-remove-col aria-label="Remove column">×</button></div>';
    var headRow = table.querySelector("thead tr");
    headRow.insertBefore(th, headRow.querySelector(side === "in" ? "th.sep" : "th.note"));
    table.querySelectorAll("tbody tr").forEach(function (tr) {
      tr.insertBefore(cell(tr.getAttribute("data-index"), side, col), tr.querySelector(side === "in" ? "td.sep" : "td.note"));
    });
    th.querySelector("input").focus();
  }

  document.addEventListener("click", function (event) {
    var target = event.target;
    var table = document.querySelector("[data-cases]");
    if (target.closest("[data-add-row]")) {
      addRow(target.closest("[data-add-row]"));
    } else if (target.closest("[data-remove-row]")) {
      target.closest("[data-row]").remove();
      numberActions();
    } else if (target.closest("[data-add-case-row]") && table) {
      addCaseRow(table);
    } else if (target.closest("[data-add-col]") && table) {
      addColumn(table, target.closest("[data-add-col]").getAttribute("data-add-col"));
    } else if (target.closest("[data-remove-col]") && table) {
      var th = target.closest("th");
      var selector = '[data-side="' + th.getAttribute("data-side") + '"][data-col="' + th.getAttribute("data-col") + '"]';
      table.querySelectorAll(selector).forEach(function (el) { el.remove(); });
    } else {
      return;
    }
    changed();
  });

  document.addEventListener("change", function (event) {
    var row = event.target.closest(".se-statement");
    if (row && event.target.matches("[data-st-kind], [data-st-op]")) statement(row);
    var varyRow = event.target.closest(".se-vary");
    if (varyRow && event.target.matches("[data-vary-form]")) vary(varyRow);
  });

  document.addEventListener("DOMContentLoaded", function () { init(document); });
})();
