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
  const finishes = all(".finish");
  const [oppo, xiaomi, strip] = finishes;
  const printBack = el(".rear img");
  const portraitMode = matchMedia("(max-aspect-ratio: 9/10)");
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
  let setName = "";

  function loadPrints(preload = false) {
    if (reduced.matches) return;
    const scene = portraitMode.matches ? "tower" : "dusk";
    if (setName === scene) return;
    setName = scene;
    for (const img of finishes) {
      img.fetchPriority = preload ? "low" : "auto";
      img.src = "prints/" + scene + "-" + img.dataset.style + ".webp";
    }
    printBack.fetchPriority = "low";
    if (!printBack.getAttribute("src")) printBack.src = printBack.dataset.src;
  }
  function loaded(img) {
    return img.complete && img.naturalWidth > 0;
  }

  // Layout is measured on resize. The scroll handler only updates the scene.
  function measure() {
    story.classList.toggle("live", !reduced.matches);
    tour.hidden = reduced.matches;
    const w = stage.clientWidth, h = stage.clientHeight;
    const portrait = portraitMode.matches;
    const printW = front.offsetWidth;
    const heightAt = img => loaded(img) ? printW * img.naturalHeight / img.naturalWidth : printW * (portrait ? 1.5 : .74);
    view = {
      w, h, width: printW, portrait, paper: finishes.map(heightAt),
      imageW: negative.offsetWidth, imageH: negative.offsetHeight,
      backW: rear.offsetWidth,
      extent: Math.max(0, story.offsetHeight - h),
      short: short.matches
    };
    lastStep = -1;
    paint();
  }

  function draw(p) {
    const { w, h, imageH, imageW, width, portrait, short, paper, backW } = view;
    const framed = ease(.03, .318, p);
    const changed = ease(.415, .619, p);
    const spread = ease(.718, .972, p);
    const paired = Math.min(.83, w / width * (portrait ? .495 : .416), short ? .65 : 1);
    const scale = mix(1 + .032 * Math.sin(Math.PI * changed), paired, spread);
    const center = short ? w * .224 * framed : 0;
    const dx = Math.min(w * (short ? .064 : .214), paired * width * .48) * (portrait ? .68 : 1);
    const dy = h * (portrait ? .067 : short ? .056 : .019);
    const y = h * (short ? 0 : portrait ? .016 : .045);
    const openingAlpha = 1 - ease(.008, .132, p);
    const controls = ease(.113, .216, p);
    cover.style.opacity = openingAlpha;
    cover.inert = p > .11;
    title.style.transform = "translate3d(0," + (-60 * (1 - openingAlpha)) + "px,0) scale(" + (1 + .05 * (1 - openingAlpha)) + ")";
    intro.style.transform = "translate3d(0," + 44 * (1 - openingAlpha) + "px,0)";
    player.hidden = skip.hidden = !(controls > 0);
    player.style.opacity = skip.style.opacity = controls;
    player.style.transform = "translateY(" + (1 - controls) * 18 + "px)";

    // The negative stays at its native display size, then shrinks into the
    // photo area of the real print. No low-resolution backing layer is enlarged.
    const rawH = imageH * width / imageW;
    const sourceY = (y - (paper[0] - rawH) / 2) * framed;
    const panX = portrait ? -Math.min((imageW - w) / 2, imageW * .047) : 0;
    negative.style.transform = "translate(-50%,-50%) translate(" + (center + panX * (1 - framed)) +
      "px," + sourceY + "px) scale(" + mix(1.001, width / imageW, framed) + ")";
    const reveal = loaded(oppo) ? ease(.277, .323, p) : 0;
    const toXiaomi = loaded(xiaomi) ? changed : 0;
    const toFilm = loaded(strip) ? ease(.716, .85, p) : 0;
    const ready = Math.max(reveal,toXiaomi,toFilm);
    negative.style.opacity = 1 - ready;
    front.style.opacity = ready;
    const top = -mix(mix(paper[0], paper[1], toXiaomi), paper[2], toFilm) / 2;
    front.style.transform = "translateX(-50%) translate(" + (center - dx * spread) +
      "px," + (y + dy * spread) + "px) rotate(" + (-5.5 * spread) + "deg) scale(" + scale + ")";
    for (const img of finishes) img.style.transform = "translateY(" + top + "px)";
    oppo.style.opacity = toXiaomi === 1 || toFilm === 1 ? 0 : 1;
    xiaomi.style.opacity = toFilm === 1 ? 0 : 1;
    xiaomi.style.clipPath = "inset(0 " + (100 - 100 * toXiaomi) + "% 0 0)";
    strip.style.opacity = toFilm;
    const rearScale = Math.min(.89, w / backW * (portrait ? .55 : short ? .26 : .414), h / backW * .58);
    rear.style.transform = "translate(-50%,-50%) translate(" + (center + dx * spread) +
      "px," + (y + mix(40, -dy, spread)) + "px) rotate(" + mix(-9, 6.2, spread) +
      "deg) scale(" + mix(rearScale * .7, rearScale, spread) + ")";
    rear.style.opacity = loaded(printBack) ? ease(.735, .874, p) : 0;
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
    if (p > 0 && scrollY <= view.extent + view.h) loadPrints();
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
    loadPrints();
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
      [cover, title, intro, front, rear, negative, stage, ...finishes].forEach(e => e.removeAttribute("style"));
      cover.inert = false;
      player.hidden = skip.hidden = true;
      captions.forEach(e => {e.removeAttribute("style"); e.setAttribute("aria-hidden", "true");});
    }
    measure();
  }

  [...finishes,printBack].forEach(img => img.addEventListener("load", measure));
  portraitMode.addEventListener("change", () => { if (setName) loadPrints(); configure(); });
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
  addEventListener("load", () => {
    measure();
    const network = navigator.connection;
    if (scrollY <= view.extent && !network?.saveData && !(network?.downlink < 1.6)) {
      const prefetch = () => { if (scrollY <= view.extent && !setName) loadPrints(true); };
      if ("requestIdleCallback" in window) requestIdleCallback(prefetch,{timeout:1500});
      else setTimeout(prefetch,450);
    }
  });
  if (document.fonts) document.fonts.ready.then(measure);
  if ("IntersectionObserver" in window && !reduced.matches) {
    const observer = new IntersectionObserver(entries => {
      for (const item of entries) {
        if (!item.isIntersecting) continue;
        item.target.classList.remove("waiting");
        observer.unobserve(item.target);
      }
    }, {rootMargin:"0px 0px -3% 0px"});
    all(".portfolio-title,.studio,.brand-copy,.brand-play,.features article,.block > div,.migration .section-title,.steps li").forEach(node => {
      node.classList.add("rise","waiting");
      node.style.setProperty("--delay", Math.min(3, Array.from(node.parentNode.children).indexOf(node)) * 70 + "ms");
      observer.observe(node);
    });
  }
})();
