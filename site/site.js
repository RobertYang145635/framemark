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
  const hero = el(".negative img");
  const scenes = {lotus:"荷花", dusk:"湖畔晚霞", tower:"夜色与倒影"};
  const styles = {oppo:"OPPO 哈苏风格", xiaomi:"小米徕卡风格", film:"胶片齿孔", instant:"拍立得", sign:"无边框签名"};

  function previewURL(src) {
    return !hero.currentSrc || hero.currentSrc.endsWith(".avif") ?
      src.replace("prints/", "prints/light/").replace(".webp", ".avif") : src;
  }
  function firstPrint() {
    if (shot.hasAttribute("src") || print.hasAttribute("aria-busy")) return;
    shot.addEventListener("error", () => {
      if (shot.src.endsWith(".avif")) shot.src = shot.dataset.src;
    }, {once:true});
    shot.src = previewURL(shot.dataset.src);
  }
  function whenNear(target, load) {
    if (!("IntersectionObserver" in window)) {
      load();
      return;
    }
    const near = new IntersectionObserver(entries => {
      if (entries.some(entry => entry.isIntersecting)) {
        near.disconnect();
        load();
      }
    }, {rootMargin:"0px 0px 550px"});
    near.observe(target);
  }
  whenNear(print,firstPrint);

  // Only commit a selection after the requested export is decoded. Rapid
  // changes and failed requests must not pair a label with the wrong picture.
  function chooser(container, target, notice) {
    let request = 0;
    let pending;
    return async (src, accept, failed) => {
      const current = ++request;
      if (pending) pending.removeAttribute("src");
      container.setAttribute("aria-busy", "true");
      const img = new Image();
      pending = img;
      try {
        img.fetchPriority = "high";
        const preview = target === shot ? previewURL(src) : src;
        img.src = preview;
        try {
          await img.decode();
        } catch (error) {
          if (current !== request) return;
          if (preview === src) throw error;
          img.src = src;
          await img.decode();
        }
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
        if (failed) failed();
        notice.classList.remove("sr-only");
        notice.textContent = "样片加载失败，请重试。";
      } finally {
        if (current === request) {
          pending = null;
          container.removeAttribute("aria-busy");
        }
      }
    };
  }

  const showPrint = chooser(print,shot,status);
  const large = image => image.src.replace(/\/prints\/(light\/)?/, "/prints/large/").replace(/\.avif$/, ".webp");
  let requested = {scene: print.dataset.scene, look: print.dataset.look};
  function select(scene,look) {
    requested = {scene,look};
    showPrint("prints/" + scene + "-" + look + ".webp", () => {
      print.dataset.scene = scene;
      print.dataset.look = look;
      print.href = enlarge.href = large(shot);
      shot.alt = scenes[scene] + " · " + styles[look];
      print.setAttribute("aria-label", "放大查看" + shot.alt);
      for (const b of looks) b.setAttribute("aria-pressed", String(b.dataset.look === look));
      status.classList.add("sr-only");
      status.textContent = shot.alt;
    }, () => {
      requested = {scene: print.dataset.scene, look: print.dataset.look};
      if (!shot.hasAttribute("src")) shot.src = shot.dataset.src;
    });
  }
  for (const b of looks) b.addEventListener("click", () => select(requested.scene,b.dataset.look));
  swap.addEventListener("click", () => {
    const names = Object.keys(scenes);
    select(names[(names.indexOf(requested.scene) + 1) % names.length],requested.look);
  });
  const brandStatus = el("#brand-status");
  const brandProof = el("#logo-proof");
  whenNear(el(".brand-play"), () => {
    for (const img of document.querySelectorAll(".brand-play img[data-src]")) {
      if (!img.hasAttribute("src")) img.src = img.dataset.src;
    }
  });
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
  let pendingDetail;

  async function loadDetail(chosen) {
    const current = ++activePhoto;
    const img = new Image();
    pendingDetail = img;
    full.src = chosen.src;
    full.alt = chosen.alt;
    detailStatus.textContent = "正在加载高清图…";
    viewport.setAttribute("aria-busy", "true");
    try {
      img.fetchPriority = "high";
      img.src = large(chosen);
      await img.decode();
      if (current !== activePhoto || !viewer.open) return;
      full.src = img.src;
      detailStatus.textContent = "";
    } catch {
      if (current === activePhoto) detailStatus.textContent = "高清图加载失败，当前显示预览图。";
    } finally {
      if (current === activePhoto) {
        pendingDetail = null;
        viewport.removeAttribute("aria-busy");
      }
    }
  }
  function zoomTo(detail) {
    if (detail && !full.naturalWidth) return;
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
  if (viewer.showModal && typeof full.decode === "function") {
    for (const link of [print,enlarge,el(".brand-sample")]) {
      link.setAttribute("aria-haspopup","dialog");
      link.addEventListener("click", e => {
        if (e.ctrlKey || e.altKey || e.shiftKey || e.metaKey) return;
        const brand = link.classList.contains("brand-sample");
        const chosen = brand ? brandProof : shot;
        if (!chosen.hasAttribute("src")) return;
        e.preventDefault();
        loadDetail(chosen);
        el("#view-name").textContent = brand ? brandProof.alt :
          scenes[print.dataset.scene] + " · " + styles[print.dataset.look];
        viewer.showModal();
        zoomTo(false);
      });
    }
    viewer.addEventListener("close", () => {
      if (viewer.open) return;
      ++activePhoto;
      if (pendingDetail) pendingDetail.removeAttribute("src");
      pendingDetail = null;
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
