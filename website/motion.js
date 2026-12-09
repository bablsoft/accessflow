// AccessFlow public site — the motion layer, built on the vendored Motion library
// (vendor/motion-<version>.min.js, which exposes window.Motion).
//
// Everything here is progressive enhancement: the page is fully laid out and
// readable before this file runs, with the library missing, or with it blocked.
// Nothing is hidden in CSS waiting for a script. Under prefers-reduced-motion
// this file does nothing at all.

(function () {
  'use strict';

  var M = window.Motion;
  if (!M || !M.animate || !M.inView) return;

  var reduced = window.matchMedia('(prefers-reduced-motion: reduce)');
  if (reduced.matches) return;

  var SPRING = { type: 'spring', stiffness: 120, damping: 20, mass: 0.9 };

  // Blocks that rise into place as they scroll into view. Chosen by the classes
  // the pages already use, so no page needs motion-specific markup.
  var REVEAL = [
    '.section-head',
    '.feat',
    '.middle-card',
    '.conn-card',
    '.doc-card',
    '.qa-item',
    '.rm-cell',
    '.flow-grid',
    '.install-grid',
    '.hero-facts',
    '.big-cta',
    '.provenance-grid > div',
    '.docs-figure',
    '.uc-row',
    '.engine-facts',
    '.arch-canvas'
  ].join(',');

  function initReveal() {
    var fold = window.innerHeight * 0.92;
    var seen = new Map(); // parent -> how many of its children are already queued

    document.querySelectorAll(REVEAL).forEach(function (el) {
      // Anything already on screen at load stays put — only content the reader
      // scrolls to is animated, so there is never a flash of hidden content.
      if (el.getBoundingClientRect().top < fold) return;

      var parent = el.parentElement;
      var index = seen.get(parent) || 0;
      seen.set(parent, index + 1);

      el.style.opacity = '0';
      el.style.transform = 'translateY(16px)';

      M.inView(
        el,
        function () {
          M.animate(
            el,
            { opacity: 1, y: [16, 0] },
            Object.assign({ delay: Math.min(index % 6, 5) * 0.06 }, SPRING)
          ).finished.then(function () {
            // hand the element back to the stylesheet (hover transforms etc.)
            el.style.opacity = '';
            el.style.transform = '';
          });
        },
        { amount: 0.15 }
      );
    });
  }

  // The hero screenshot starts tilted back and settles flat as the page scrolls.
  function initHeroShot() {
    var hero = document.querySelector('.hero');
    var frame = document.querySelector('.hero-shot-frame');
    if (!hero || !frame || !M.scroll) return;

    M.scroll(
      function (progress) {
        var p = Math.min(progress / 0.45, 1);
        var tilt = 10 * (1 - p);
        var scale = 0.965 + 0.035 * p;
        frame.style.transform = 'rotateX(' + tilt.toFixed(2) + 'deg) scale(' + scale.toFixed(4) + ')';
      },
      { target: hero, offset: ['start start', 'end start'] }
    );
  }

  // A thin reading-progress bar on long-form (docs layout) pages.
  function initReadProgress() {
    if (!document.querySelector('.docs-main') || !M.scroll) return;
    var bar = document.createElement('div');
    bar.className = 'read-progress';
    bar.setAttribute('aria-hidden', 'true');
    document.body.appendChild(bar);
    M.scroll(M.animate(bar, { scaleX: [0, 1] }, { ease: 'linear' }));
  }

  // Cards light up under the cursor: styles.css reads --mx / --my.
  function initCardGlow() {
    var cards = document.querySelectorAll('.feat, .conn-card, .doc-card, .qa-item, .rm-cell, .middle-card');
    cards.forEach(function (card) {
      card.addEventListener('pointermove', function (e) {
        var r = card.getBoundingClientRect();
        card.style.setProperty('--mx', (e.clientX - r.left).toFixed(0) + 'px');
        card.style.setProperty('--my', (e.clientY - r.top).toFixed(0) + 'px');
      });
    });
  }

  // Count the provenance figures up once, when they first come into view.
  function initCountUp() {
    document.querySelectorAll('[data-count]').forEach(function (el) {
      var target = parseInt(el.getAttribute('data-count'), 10);
      if (!target || el.getBoundingClientRect().top < window.innerHeight) return;
      M.inView(el, function () {
        M.animate(0, target, {
          duration: 1.4,
          ease: [0.16, 1, 0.3, 1],
          onUpdate: function (v) { el.textContent = String(Math.round(v)); }
        });
      });
    });
  }

  // app.js owns the stepper and the install tabs; it announces each switch so the
  // newly shown pane can ease in instead of snapping.
  function initPaneSwap() {
    document.addEventListener('accessflow:pane', function (e) {
      var pane = e.detail && e.detail.pane;
      if (!pane) return;
      M.animate(pane, { opacity: [0, 1], y: [10, 0] }, { duration: 0.45, ease: [0.16, 1, 0.3, 1] });
    });
  }

  function init() {
    initReveal();
    initHeroShot();
    initReadProgress();
    initCardGlow();
    initCountUp();
    initPaneSwap();
  }

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', init);
  } else {
    init();
  }
})();
