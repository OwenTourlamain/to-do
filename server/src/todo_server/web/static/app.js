// Wide screens: open tasks next to the list or in a pop-up, and drag them between days.
// Everything here is an extra. Without it, and on phones, the links and forms are plain pages.
(() => {
  const wide = matchMedia("(min-width: 64rem)");
  const dialog = document.getElementById("dialog");
  const dialogBody = dialog.querySelector(".dialog-body");
  const pane = document.getElementById("pane");
  let openId = null; // the task in the pane
  let latest = 0; // so that a slow answer can't replace a newer one

  async function load(url, options) {
    const response = await fetch(url, options);
    const page = new DOMParser().parseFromString(await response.text(), "text/html");
    return { ok: response.ok, url: new URL(response.url), page };
  }

  function show(box, page) {
    const part = page.querySelector("[data-part]");
    box.innerHTML = part ? part.outerHTML : "";
    htmx.process(box);
    if (box === dialogBody) {
      dialog.querySelector("h2").textContent = part?.dataset.title ?? "";
      dialog.ariaLabel = part?.dataset.title ?? part?.querySelector("h1")?.textContent ?? "";
    }
    return Boolean(part);
  }

  function markOpen() {
    for (const link of document.querySelectorAll("[data-open]")) {
      const row = link.closest(".task, .project");
      row?.classList.toggle("open", pane !== null && link.dataset.open === openId);
    }
  }

  async function openInPane(id) {
    const turn = ++latest;
    const { page } = await load(`/tasks/${id}`);
    if (turn !== latest) return;
    openId = show(pane, page) ? id : null;
    markOpen();
  }

  async function openInDialog(url) {
    const { page } = await load(url);
    if (!show(dialogBody, page)) return refresh();
    if (!dialog.open) dialog.showModal();
    dialogBody.querySelector("[autofocus]")?.focus();
  }

  const openTask = (id) => (pane ? openInPane(id) : openInDialog(`/tasks/${id}`));

  // Bring the lists up to date without losing the place on the page.
  async function refresh() {
    const from = new URLSearchParams(location.search).get("from");
    const { page } = await load(location.pathname + (from ? `?from=${encodeURIComponent(from)}` : ""));
    for (const old of document.querySelectorAll("[data-live]")) {
      const fresh = page.getElementById(old.id);
      if (!fresh) continue;
      old.innerHTML = fresh.innerHTML;
      htmx.process(old);
    }
    markOpen();
  }

  function say(page) {
    const [notice, fresh] = [document.getElementById("notice"), page.getElementById("notice")];
    if (notice && fresh) notice.innerHTML = fresh.innerHTML;
  }

  async function send(url, fields, box) {
    const answer = await load(url, { method: "POST", body: new URLSearchParams(fields) });
    if (!answer.ok) {
      // The page says what was wrong, in the same part that was sent.
      const target = box === dialogBody ? box : (pane ?? dialogBody);
      if (show(target, answer.page) && target === dialogBody && !dialog.open) dialog.showModal();
      return;
    }
    const to = answer.url.pathname;
    const isList = ["/", "/projects", "/timeline"].includes(to);
    const elsewhere = isList && (to === "/projects") !== (location.pathname === "/projects");
    if (elsewhere || !document.querySelector("[data-live]")) {
      location.href = answer.url;
      return;
    }
    if (dialog.open) dialog.close();
    say(answer.page);
    await refresh();
    if (pane && openId) await openInPane(openId);
  }

  // These run before htmx's own handlers, and stop those where they take over.
  const takeOver = (event) => {
    event.preventDefault();
    event.stopImmediatePropagation();
  };

  document.addEventListener("click", (event) => {
    if (event.button || event.ctrlKey || event.metaKey || event.shiftKey) return;
    const close = event.target.closest("[data-close]");
    if (close && dialog.contains(close)) {
      takeOver(event);
      dialog.close();
      return;
    }
    // Outside the pop-up. Not from a form, where a stray click would lose what was typed.
    if (event.target === dialog && !dialogBody.querySelector("#task-form")) dialog.close();
    if (!wide.matches) return;
    const open = event.target.closest("[data-open]");
    const popUp = event.target.closest("a[data-dialog]");
    if (!open && !popUp) return;
    takeOver(event);
    if (popUp) openInDialog(popUp.href);
    else openTask(open.dataset.open);
  }, true);

  document.addEventListener("submit", (event) => {
    const form = event.target;
    if (form.dataset.confirm && !confirm(form.dataset.confirm)) return takeOver(event);
    const box = form.closest("#pane, .dialog-body, #notice");
    if (!box || !wide.matches) return;
    takeOver(event);
    if (form.dataset.sending) return; // a double click
    form.dataset.sending = "yes";
    const url = event.submitter?.getAttribute("formaction") ?? form.getAttribute("action");
    send(url, new FormData(form, event.submitter), box).finally(() => delete form.dataset.sending);
  }, true);

  // Dragging a task to a day. The same move is offered when the task is open.
  let dragged = null;
  const dayUnder = (event) => dragged && event.target.closest?.("[data-day]");
  document.addEventListener("dragstart", (event) => {
    dragged = event.target.closest?.("[data-move]") ?? null;
    if (!dragged) return;
    event.dataTransfer.effectAllowed = "move";
    event.dataTransfer.setData("text/plain", dragged.querySelector(".title").textContent);
    dragged.classList.add("dragged");
  });
  document.addEventListener("dragover", (event) => {
    const day = dayUnder(event);
    for (const other of document.querySelectorAll(".drop")) if (other !== day) other.classList.remove("drop");
    if (!day) return;
    event.preventDefault();
    day.classList.add("drop");
  });
  document.addEventListener("drop", (event) => {
    const day = dayUnder(event);
    if (!day) return;
    event.preventDefault();
    const { move, was } = dragged.dataset;
    if (day.dataset.day === was) return;
    const back = location.pathname === "/timeline" ? "timeline" : "list";
    send(`/tasks/${move}/move`, { day: day.dataset.day, was, back });
  });
  document.addEventListener("dragend", () => {
    dragged?.classList.remove("dragged");
    dragged = null;
    for (const day of document.querySelectorAll(".drop")) day.classList.remove("drop");
  });

  // The minute refresh of the list replaces its rows.
  document.addEventListener("htmx:afterSettle", markOpen);

  const first = document.querySelector("#now [data-open]");
  const openFirst = () => {
    if (wide.matches && pane && !openId && first) openInPane(first.dataset.open);
  };
  wide.addEventListener("change", openFirst);
  openFirst();
})();
