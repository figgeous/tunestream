// Shows an element's data-tip in a popover at the pointer, on hover or on tap.
const pop = document.getElementById("pop");
const show = (t, e) => { pop.textContent = t.dataset.tip; pop.hidden = false;
  const w = pop.offsetWidth, x = Math.min(e.pageX + 12, document.documentElement.scrollWidth - w - 8);
  pop.style.left = x + "px"; pop.style.top = (e.pageY - pop.offsetHeight - 10) + "px"; };
document.addEventListener("mouseover", (e) => { const t = e.target.closest("[data-tip]"); if (t && matchMedia("(hover: hover)").matches) show(t, e); });
document.addEventListener("mousemove", (e) => { if (!pop.hidden && e.target.closest("[data-tip]") && matchMedia("(hover: hover)").matches) show(e.target.closest("[data-tip]"), e); });
document.addEventListener("mouseout", (e) => { if (matchMedia("(hover: hover)").matches && e.target.closest("[data-tip]")) pop.hidden = true; });
document.addEventListener("click", (e) => { const t = e.target.closest("[data-tip]"); if (t) show(t, e); else pop.hidden = true; });
