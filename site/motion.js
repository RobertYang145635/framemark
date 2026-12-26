(() => {
  "use strict";
  const el = selector => document.querySelector(selector);
  const all = selector => Array.from(document.querySelectorAll(selector));
  const reduced = matchMedia("(prefers-reduced-motion: reduce)");
  const short = matchMedia("(max-height:510px) and (orientation:landscape)");
  const story = el(".story");
  const stage = el(".stage");
  const nav = el(".navigation");
  const cover = el(".opening");
  const title = el(".opening h1");
  const intro = el(".opening-copy");
  const front = el(".front");
  const rear = el(".rear");
  const negative = el(".negative");
  const label = el(".front .film-label");
  const mark = el(".film-signature");
  const captions = all(".story-copy > div");
  const buttons = all(".track button");
  const play = el(".play");
  const tour = el("[data-tour]");
  const player = el(".transport");
  const skip = el(".skip-story");
  const stops = [0, .355, .66, 1];
  const clamp = t => Math.max(0, Math.min(1, t));
  const mix = (a, b, t) => a + (b - a) * t;
  const ease = (a, b, t) => {
    const n = clamp((t - a) / (b - a));
    return n * n * (3 - 2 * n);
  };

  let view;
  let frame = 0;
  let playing = 0;
  let position = 0;
  let lastStep = -1;

  // Layout is measured on resize. The scroll handler only updates the scene.
  function measure() {
    story.classList.toggle("live", !reduced.matches);
    tour.hidden = reduced.matches;
    const w = stage.clientWidth, h = stage.clientHeight;
    const imageH = negative.offsetHeight;
    const fill = Math.max(w / negative.offsetWidth * 1.025, h / imageH * (w < h ? 1.205 : 1.14));
    view = {
      w, h, imageH, fill,
      width: front.offsetWidth, inset: negative.offsetTop,
      label: label.offsetHeight,
      extent: Math.max(0, story.offsetHeight - h),
      portrait: w / h < .92,
      short: short.matches
    };
    lastStep = -1;
    paint();
  }

  function draw(p) {
    const { w, h, imageH, fill, width, label: lh, portrait, short } = view;
    const framed = ease(.03, .318, p);
    const signed = ease(.41, .63, p);
    const spread = ease(.718, .972, p);
    const unframed = signed * (1 - spread);
    const paired = Math.min(1, w / width * (portrait ? .617 : .422),
      h / width * (portrait ? .47 : .75), short ? .63 : 1);
    const scale = mix(mix(mix(fill, 1, framed), 1.14, signed), paired, spread);
    // Keep the full-screen photo sharp. Perspective rasterizes it at print size.
    const tilt = framed < 1 ? 3 * Math.sin(ease(.76, 1, framed) * Math.PI) : 0;
    const center = short ? w * .224 * framed : 0;
    const dx = Math.min(w * (short ? .064 : .214), paired * width * .49) * (portrait ? .56 : 1);
    const dy = h * (portrait ? .114 : short ? .087 : .013);
    // Anchor the summit in the empty space between wordmark and caption at any aspect ratio.
    const openingY = Math.min(h * ((portrait ? .39 : .362) - .55) + imageH * fill * .169,
      imageH * fill * .5 - h * .561) - view.inset * fill * .5;
    const y = openingY * (1 - framed) + unframed * lh / 2;
    const openingAlpha = 1 - ease(.008, .132, p);
    const controls = ease(.113, .216, p);
    cover.style.opacity = openingAlpha;
    cover.inert = p > .11;
    title.style.transform = "translate3d(0," + (-60 * (1 - openingAlpha)) + "px,0) scale(" + (1 + .05 * (1 - openingAlpha)) + ")";
    intro.style.transform = "translate3d(0," + 44 * (1 - openingAlpha) + "px,0)";
    player.hidden = skip.hidden = !(controls > 0);
    player.style.opacity = skip.style.opacity = controls;
    player.style.transform = "translateY(" + (1 - controls) * 18 + "px)";

    front.style.transform = "translate(-50%,-50%) translate3d(" + (center - dx * spread) + "px," +
      (y + dy * spread) + "px,0) rotateX(" + tilt +
      "deg) rotateY(" + Math.sin(signed * Math.PI) * -6.5 + "deg) rotateZ(" +
      (-4.4 * spread - 1.9 * Math.sin(framed * Math.PI)) + "deg) scale(" + scale + ")";
    rear.style.transform = "translate(-50%,-50%) translate3d(" + (center + dx * spread) + "px," +
      mix(42, -dy, spread) + "px,0) rotate(" + mix(-12, 5.6, spread) + "deg) scale(" +
      mix(paired * .82, paired, spread) + ")";
    rear.style.opacity = ease(.718, .846, p);
    front.style.backgroundColor = "rgba(255,255,255," + (1 - unframed) * ease(.15, .24, p) + ")";
    front.style.boxShadow = unframed > .015 ? "none" : "";
    negative.style.transform = "translateY(" + (1 - framed) * lh * .5 + "px) scale(" + (1 + unframed * .066) + ")";
    label.style.opacity = ease(.206, .322, p) * (1 - unframed);
    label.style.transform = "translateY(" + -28 * unframed + "%)";
    mark.style.opacity = ease(.48, .591, p) * (1 - spread);
    mark.style.clipPath = "inset(0 " + (100 - ease(.49, .625, p) * 100) + "% 0 0)";
    stage.style.setProperty("--shade", 1 - framed);
    let step = 0;
    captions.forEach((caption, i) => {
      const at = stops[i + 1];
      const enter = ease(at - (i ? .17 : .126), at - .035, p);
      const leave = i === 2 ? 0 : ease(at + .055, at + .163, p);
      const alpha = enter * (1 - leave);
      caption.style.opacity = alpha;
      caption.style.transform = "translateY(" + ((1 - enter) * 25 - leave * 28) + "px) scale(" + (.96 + .04 * alpha) + ")";
      if (p >= at - .15) step = i + 1;
    });
    if (lastStep !== step) {
      buttons.forEach((btn, i) => btn.setAttribute("aria-pressed", String(step === i)));
      captions.forEach((caption, i) => caption.setAttribute("aria-hidden", String(step !== i + 1)));
      lastStep = step;
    }
  }

  function paint() {
    frame = 0;
    nav.classList.toggle("scrolled", scrollY > 75);
    if (!view.extent || reduced.matches) return;
    const p = clamp(scrollY / view.extent);
    if (position !== p || lastStep < 0) {
      position = p;
      draw(p);
    }
  }
  function pause() {
    if (playing) cancelAnimationFrame(playing);
    playing = 0;
    play.classList.remove("playing");
    play.setAttribute("aria-label", "播放演示");
    play.title = "播放演示";
  }
  function start() {
    if (playing) { pause(); return; }
    if (reduced.matches) return;
    const from = position >= .985 ? 0 : position;
    const began = performance.now();
    play.classList.add("playing");
    play.setAttribute("aria-label", "暂停演示");
    play.title = "暂停演示";
    function tick(now) {
      const p = clamp(from + (now - began) / 10400);
      window.scrollTo({ top: view.extent * p, behavior: "instant" });
      paint();
      if (p < 1) playing = requestAnimationFrame(tick);
      else pause();
    }
    playing = requestAnimationFrame(tick);
  }
  function configure() {
    pause();
    if (reduced.matches) {
      [cover, title, intro, front, rear, negative, label, mark, stage].forEach(e => e.removeAttribute("style"));
      cover.inert = false;
      player.hidden = skip.hidden = true;
      captions.forEach(e => {e.removeAttribute("style"); e.setAttribute("aria-hidden", "true");});
    }
    measure();
  }

  configure();
  tour.addEventListener("click", start);
  play.addEventListener("click", start);
  buttons.forEach((btn,i) => btn.addEventListener("click", () => {
    pause();
    window.scrollTo({top: stops[i] * view.extent, behavior: "smooth"});
  }));
  addEventListener("scroll", () => { if (!frame) frame = requestAnimationFrame(paint); }, {passive:true});
  for (const event of ["wheel","touchstart","pointerdown","keydown"]) {
    addEventListener(event, e => {
      if (playing && !play.contains(e.target)) pause();
    }, {passive:true});
  }
  document.addEventListener("visibilitychange", () => { if (document.hidden) pause(); });
  addEventListener("resize", () => {
    if (view.w !== stage.clientWidth || view.h !== stage.clientHeight) configure();
  });
  reduced.addEventListener("change", configure);
  addEventListener("load", measure);
  if (document.fonts) document.fonts.ready.then(measure);
  if ("IntersectionObserver" in window && !reduced.matches) {
    const observer = new IntersectionObserver(entries => {
      for (const item of entries) {
        if (!item.isIntersecting) continue;
        item.target.classList.remove("waiting");
        observer.unobserve(item.target);
      }
    }, {rootMargin:"0px 0px -3% 0px"});
    all(".portfolio-title,.studio,.features article,.block > div,.migration .section-title,.steps li").forEach(node => {
      node.classList.add("rise","waiting");
      node.style.setProperty("--delay", Math.min(3, Array.from(node.parentNode.children).indexOf(node)) * 70 + "ms");
      observer.observe(node);
    });
  }
})();
