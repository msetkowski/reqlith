// Path to production pages: a warning before leaving a changed form, and on the target state the live deltas, totals,
// KPIs and bars while targets are typed. The totals follow PathPlan: a parallel group counts once, with its longest
// step (work + wait); an empty or unreadable target means the step stays as today.
(function () {
  "use strict";

  var dirty = false;
  document.addEventListener("input", function (event) {
    var form = event.target.closest("form[data-guard]");
    if (!form) return;
    dirty = true;
    var note = form.querySelector("[data-dirty]");
    if (note) note.hidden = false;
  });
  document.addEventListener("submit", function () { dirty = false; });
  window.addEventListener("beforeunload", function (event) {
    if (dirty) { event.preventDefault(); event.returnValue = ""; }
  });

  // Days are counted in tenths, as stored (one decimal), so sums stay exact.
  function tenths(text) {
    var clean = String(text).trim().replace(",", ".");
    if (clean === "" || !/^\d*\.?\d*$/.test(clean)) return null;
    var value = Number(clean);
    return isFinite(value) ? Math.round(value * 10) : null;
  }

  function days(t) { return String(t / 10); }

  function delta(t) {
    if (t === 0) return "0";
    return (t < 0 ? "−" : "+") + days(Math.abs(t));
  }

  function tone(el, t, upIsBad) {
    el.classList.toggle("ok-text", t < 0);
    el.classList.toggle("danger-text", upIsBad && t > 0);
    el.classList.toggle("muted", t === 0 || (!upIsBad && t > 0));
  }

  function totals(rows, pick) {
    var groups = {};
    var order = [];
    rows.forEach(function (row) {
      var v = pick(row);
      var key = row.getAttribute("data-group");
      if (!(key in groups)) { order.push(key); groups[key] = v; }
      else if (v.work + v.wait > groups[key].work + groups[key].wait) groups[key] = v;
    });
    var sum = { work: 0, wait: 0 };
    order.forEach(function (key) { sum.work += groups[key].work; sum.wait += groups[key].wait; });
    sum.lead = sum.work + sum.wait;
    return sum;
  }

  function targetTable(form) {
    var rows = Array.prototype.slice.call(form.querySelectorAll("tbody tr[data-group]"));
    if (!rows.length) return;

    function current(row) {
      return { work: tenths(row.getAttribute("data-work")), wait: tenths(row.getAttribute("data-wait")) };
    }

    function target(row) {
      var now = current(row);
      var result = {};
      ["work", "wait"].forEach(function (kind) {
        var input = row.querySelector('[data-target="' + kind + '"]');
        var value = input ? tenths(input.value) : null;
        if (input) input.setAttribute("aria-invalid", input.value.trim() !== "" && value === null ? "true" : "false");
        result[kind] = value === null ? now[kind] : value;
      });
      return result;
    }

    function live(name) { return document.querySelector('[data-live="' + name + '"]'); }

    function bar(name, sum, scale) {
      var box = document.querySelector('[data-compare="' + name + '"]');
      if (!box) return;
      var work = box.querySelector(".bar.work");
      var wait = box.querySelector(".bar.wait");
      work.style.width = (scale ? Math.min(100, sum.work * 100 / scale) : 0).toFixed(1) + "%";
      wait.style.width = (scale ? Math.min(100, sum.wait * 100 / scale) : 0).toFixed(1) + "%";
      work.textContent = days(sum.work);
      wait.textContent = days(sum.wait);
      box.querySelector("strong").textContent = days(sum.lead) + " d";
    }

    function update() {
      rows.forEach(function (row) {
        var now = current(row);
        var then = target(row);
        var d = then.work + then.wait - now.work - now.wait;
        var cell = row.querySelector("[data-delta]");
        cell.textContent = delta(d);
        tone(cell, d, true);
      });
      var before = totals(rows, current);
      var after = totals(rows, target);
      live("lead").textContent = days(after.lead);
      live("work").textContent = days(after.work);
      live("wait").textContent = days(after.wait);
      live("efficiency").textContent = (after.lead ? Math.round(after.work * 100 / after.lead) : "—") + "%";
      live("total").textContent = days(after.work) + " / " + days(after.wait) + " = " + days(after.lead);
      live("delta").textContent = delta(after.lead - before.lead);
      document.querySelectorAll("[data-live-delta]").forEach(function (el) {
        var kind = el.getAttribute("data-live-delta");
        var d = after[kind] - before[kind];
        el.textContent = delta(d) + (el.getAttribute("data-suffix") || " days");
        if (kind !== "work") tone(el, d, false);
      });
      var scale = Math.max(before.lead, after.lead);
      bar("current", before, scale);
      bar("target", after, scale);
    }

    function reset(row) {
      row.querySelectorAll("input:not([type=hidden])").forEach(function (input) { input.value = ""; });
    }

    form.addEventListener("input", update);
    form.addEventListener("click", function (event) {
      var one = event.target.closest("[data-reset]");
      var all = event.target.closest("[data-reset-all]");
      if (!one && !all) return;
      if (one) reset(one.closest("tr"));
      else rows.forEach(reset);
      form.dispatchEvent(new Event("input", { bubbles: true }));
      update();
    });
  }

  document.addEventListener("DOMContentLoaded", function () {
    document.querySelectorAll("form[data-path-target]").forEach(targetTable);
  });
})();
