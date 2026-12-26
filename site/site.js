(() => {
  "use strict";

  const print = document.getElementById("print");
  const shot = document.getElementById("shot");
  const looks = Array.from(document.querySelectorAll(".looks button"));
  const status = document.getElementById("preview-status");
  const swap = document.getElementById("swap");
  const scenes = {
    alpine: { name: "ALPENGLOW", alt: "暮色中被余晖照亮的雪山", params: "180 mm　ƒ/8　1/320 s　ISO 100" },
    lake: { name: "BLUE HOUR", alt: "晨雾中的湖泊与划船人", params: "100 mm　ƒ/5.6　1/125 s　ISO 400" }
  };

  function refreshPreview() {
    const look = looks.find(button => button.dataset.look === print.dataset.look);
    status.classList.add("sr-only");
    status.textContent = scenes[print.dataset.scene].name + "，" + look.textContent + "。拍摄参数为排版示例。";
    if (print.animate && !matchMedia("(prefers-reduced-motion: reduce)").matches) {
      print.animate([{ opacity: .7, transform: "translateY(6px) scale(.985)" }, {opacity: 1, transform: "none"}],
        {duration: 370, easing: "cubic-bezier(.21,.74,.25,1)"});
    }
  }

  for (const look of looks) {
    look.addEventListener("click", () => {
      print.dataset.look = look.dataset.look;
      looks.forEach(button => button.setAttribute("aria-pressed", String(button === look)));
      refreshPreview();
    });
  }

  swap.addEventListener("click", async () => {
    const key = print.dataset.scene === "lake" ? "alpine" : "lake";
    const scene = scenes[key];
    const next = new Image();
    swap.disabled = true;
    try {
      next.src = "assets/" + key + ".webp";
      await next.decode();
      shot.src = next.src;
      shot.alt = scene.alt;
      print.dataset.scene = key;
      document.getElementById("shot-name").textContent = scene.name;
      document.getElementById("params").textContent = scene.params;
      refreshPreview();
    } catch {
      status.textContent = "样片加载失败，请稍后重试。";
      status.classList.remove("sr-only");
    } finally {
      swap.disabled = false;
    }
  });
  document.querySelector(".toolbar").hidden = false;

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
