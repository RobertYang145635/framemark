(() => {
  "use strict";
  const el = s => document.querySelector(s);
  const motion = matchMedia("(prefers-reduced-motion: reduce)");
  const print = el("#print");
  const shot = el("#shot");
  const swap = el("#swap");
  const enlarge = el("#enlarge");
  const status = el("#preview-status");
  const looks = [...document.querySelectorAll(".looks button")];
  const brands = [...document.querySelectorAll(".brands-row button")];
  const scenes = {lotus:"荷花", dusk:"湖畔晚霞", tower:"夜色与倒影"};
  const styles = {oppo:"OPPO 哈苏风格", xiaomi:"小米徕卡风格", film:"胶片齿孔", instant:"拍立得", sign:"无边框签名"};

  // Only commit a selection after the requested export is decoded. Rapid
  // changes and failed requests must not pair a label with the wrong picture.
  function chooser(container, target, notice) {
    let request = 0;
    return async (src, accept) => {
      const current = ++request;
      container.setAttribute("aria-busy", "true");
      const img = new Image();
      try {
        img.src = src;
        await img.decode();
        if (current !== request) return;
        target.src = img.src;
        target.width = img.naturalWidth;
        target.height = img.naturalHeight;
        accept();
        if (!motion.matches && target.animate) {
          target.animate([{opacity:.55, transform:"translateY(4px)"}, {opacity:1,transform:"none"}],
            {duration:340, easing:"cubic-bezier(.22,.72,.2,1)"});
        }
      } catch {
        if (current !== request) return;
        notice.classList.remove("sr-only");
        notice.textContent = "样片加载失败，请重试。";
      } finally {
        if (current === request) container.removeAttribute("aria-busy");
      }
    };
  }

  const showPrint = chooser(print,shot,status);
  const large = image => image.src.replace("/prints/", "/prints/large/");
  function select(scene,look) {
    showPrint("prints/" + scene + "-" + look + ".webp", () => {
      print.dataset.scene = scene;
      print.dataset.look = look;
      print.href = enlarge.href = large(shot);
      shot.alt = scenes[scene] + " · " + styles[look];
      print.setAttribute("aria-label", "放大查看" + shot.alt);
      for (const b of looks) b.setAttribute("aria-pressed", String(b.dataset.look === look));
      status.classList.add("sr-only");
      status.textContent = shot.alt;
    });
  }
  for (const b of looks) b.addEventListener("click", () => select(print.dataset.scene,b.dataset.look));
  swap.addEventListener("click", () => {
    const names = Object.keys(scenes);
    select(names[(names.indexOf(print.dataset.scene) + 1) % names.length],print.dataset.look);
  });
  const brandStatus = el("#brand-status");
  const brandProof = el("#logo-proof");
  const showBrand = chooser(el(".brands-row"),brandProof,brandStatus);
  for (const b of brands) {
    b.addEventListener("click", () => {
      showBrand("prints/print-" + b.dataset.brand + ".webp", () => {
        for (const item of brands) item.setAttribute("aria-pressed", String(item === b));
        const name = b.querySelector("img").alt;
        el(".brand-sample").href = large(brandProof);
        brandStatus.textContent = "经典双行　/　手动选择 " + name;
        brandProof.alt = "经典双行模板，手动选择 " + name + " 标志";
      });
    });
  }
  if (typeof shot.decode === "function") {
    el(".looks").hidden = swap.hidden = el(".brands-row").hidden = false;
  }
  const viewer = el("#viewer");
  const full = el("#full");
  const viewport = el(".viewer-image");
  const zoom = el("#zoom");
  const detailStatus = el("#detail-status");
  let activePhoto = 0;

  async function loadDetail(chosen) {
    const current = ++activePhoto;
    const img = new Image();
    full.src = chosen.src;
    full.alt = chosen.alt;
    detailStatus.textContent = "正在加载高清图…";
    viewport.setAttribute("aria-busy", "true");
    try {
      img.src = large(chosen);
      await img.decode();
      if (current !== activePhoto || !viewer.open) return;
      full.src = img.src;
      detailStatus.textContent = "";
    } catch {
      if (current === activePhoto) detailStatus.textContent = "高清图加载失败，当前显示预览图。";
    } finally {
      if (current === activePhoto) viewport.removeAttribute("aria-busy");
    }
  }
  function zoomTo(detail) {
    viewport.classList.toggle("detail", detail);
    zoom.setAttribute("aria-pressed", String(detail));
    zoom.textContent = detail ? "适合屏幕" : "放大细节";
    if (detail) {
      const fit = Math.min(viewport.clientWidth * .94, viewport.clientHeight * full.naturalWidth / full.naturalHeight);
      const width = Math.max(fit * 1.6, Math.min(fit * 3.2, full.naturalWidth / devicePixelRatio));
      viewport.style.setProperty("--detail-width", width + "px");
      viewport.scrollTop = viewport.scrollHeight;
      viewport.scrollLeft = viewport.scrollWidth;
    } else viewport.scrollTo(0,0);
  }
  if (viewer.showModal) {
    for (const link of [print,enlarge,el(".brand-sample")]) {
      link.setAttribute("aria-haspopup","dialog");
      link.addEventListener("click", e => {
        if (e.ctrlKey || e.altKey || e.shiftKey || e.metaKey) return;
        e.preventDefault();
        const brand = link.classList.contains("brand-sample");
        const chosen = brand ? brandProof : shot;
        loadDetail(chosen);
        el("#view-name").textContent = brand ? brandStatus.textContent :
          scenes[print.dataset.scene] + " · " + styles[print.dataset.look];
        viewer.showModal();
        zoomTo(false);
      });
    }
    viewer.addEventListener("close", () => {
      ++activePhoto;
      viewport.removeAttribute("aria-busy");
      full.removeAttribute("src");
      detailStatus.textContent = "";
    });
    el("#dismiss").addEventListener("click", () => viewer.close());
    viewport.addEventListener("click", e => { if (e.target === viewport) viewer.close(); });
    for (const btn of [zoom,full]) btn.addEventListener("click", () => zoomTo(!viewport.classList.contains("detail")));
  }

  const dialog = document.getElementById("scan");
  if (!dialog.showModal) return;
  const qrImage = document.getElementById("qr-img");
  const labels = { android: "Android 正式版", windows: "Windows 正式版", bridge: "RC62 迁移版" };
  for (const link of document.querySelectorAll("a[data-qr]")) {
    link.setAttribute("aria-haspopup", "dialog");
    link.addEventListener("click", event => {
      if (event.altKey || event.ctrlKey || event.metaKey || event.shiftKey) return;
      event.preventDefault();
      const key = link.dataset.qr;
      const title = labels[key] + "下载二维码";
      document.getElementById("qr-title").textContent = title;
      qrImage.alt = title + "，左侧为主线路，右侧为备用线路。";
      qrImage.src = link.href;
      document.getElementById("save").href = link.href;
      document.getElementById("direct").href = document.querySelector('[data-package="' + key + '"]').href;
      dialog.showModal();
    });
  }
  document.getElementById("close").addEventListener("click", () => dialog.close());
  dialog.addEventListener("click", event => {
    if (event.target !== dialog) return;
    const bounds = dialog.getBoundingClientRect();
    if (event.clientX < bounds.left || event.clientX > bounds.right ||
        event.clientY < bounds.top || event.clientY > bounds.bottom) dialog.close();
  });
})();
